package com.fenyx.jtv.data

import android.content.Context
import android.util.Log
import com.fenyx.jtv.data.JioApiClient.StreamData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32

/**
 * The user's own playlists ([Playlist]: M3U links, Xtream logins through their m3u_plus link).
 *
 * Kept apart from JioTV so they can never break or replace a Jio channel:
 * - each playlist owns a fixed block of [BLOCK] channel numbers inside [FIRST]..[LAST] (Jio ids are
 *   < 4000, the bundled third-party fallback ids start at 9000). Before beta 38 the blocks were 5,000
 *   numbers inside 50000-99999 ([LEGACY_FIRST]); ids from there are still recognised, and a playlist's
 *   favourites / recents move to the new ids once, on its first load ([legacyIds], [migrateIds]);
 * - its categories are stored as `pl:<playlist id>:<group-title>` ([groupKey]) and only shown without
 *   the prefix, so a playlist's "Sports" never merges with Jio's Sports (or its language families);
 * - streams never go to Jio: no geturl, no Jio token or header is ever sent to these hosts;
 * - never written into Jio's channel cache: [JioApiClient] / MainViewModel add them on every load.
 */
object CustomPlaylist {
    private const val TAG = "CustomPlaylist"
    const val FIRST = 1_000_000
    /** Numbers per playlist: well over [MAX_CHANNELS], so a clash always finds a free number quickly. */
    const val BLOCK = 50_000
    const val LAST = FIRST + Playlist.MAX * BLOCK - 1
    /** Where playlists were numbered before beta 38 (5,000 per playlist), see [legacyIds]. */
    const val LEGACY_FIRST = 50_000
    const val LEGACY_LAST = 99_999
    const val LEGACY_BLOCK = 5_000
    private const val LEGACY_MAX_CHANNELS = 3_000
    /** TiviMate-sized Xtream lists (#40: 14,783 live channels) must load whole. */
    const val MAX_CHANNELS = 20_000
    /** Hard stop on what is read; an Xtream m3u_plus list with its film library can be 100+ MB. */
    private const val MAX_CHARS = 300L * 1024 * 1024
    /**
     * A saved copy is re-downloaded once older than this (a big Xtream list must not download on every
     * start). Settings → Reload playlists; MainViewModel also reloads on this interval while the app is open.
     */
    @Volatile var freshMs = 12 * 60 * 60 * 1000L
    /** A failing channel downloads its playlist again at most this often (links with tokens that expire, #71). */
    private const val RETRY_RELOAD_MS = 10 * 60 * 1000L
    /** Per playlist id: when a failing channel last made it download again. */
    private val retryReloaded = ConcurrentHashMap<String, Long>()
    /** Background loads (they can sit next to Jio's list load) give up after this; Settings waits longer. */
    private const val QUICK_MS = 25_000L
    private const val SAVE_MS = 120_000L
    /** A player retry's download: inside the player's 12 s fetch cap (StreamFetchTimeoutMs). */
    private const val RETRY_MS = 10_000L
    private const val FILE_PREFIX = "playlist_"

    private val byNumber = ConcurrentHashMap<Int, ZeeChannel>()
    /** Sniffed stream type per channel number for links with no extension: 0 = HLS, 1 = DASH, 2 = let the player detect. */
    private val kinds = ConcurrentHashMap<Int, Int>()

    /** Per playlist id: where its guide is ([PlaylistGuide]); only playlists that have one. */
    private val _guides = MutableStateFlow<Map<String, PlaylistGuide.Source>>(emptyMap())
    val guides: StateFlow<Map<String, PlaylistGuide.Source>> = _guides.asStateFlow()

    /** Per playlist id: channels loaded, or -1 when it could not be loaded (for Settings). */
    private val _counts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val counts: StateFlow<Map<String, Int>> = _counts.asStateFlow()

    /** Why a playlist's last download failed. */
    enum class LoadProblem { UNREACHABLE, REFUSED, NOT_FOUND, SERVER_ERROR, NOT_A_PLAYLIST, LOGIN }

    private val _problems = MutableStateFlow<Map<String, LoadProblem>>(emptyMap())
    /** Per playlist id: why its last download failed; its saved copy may still be in use. */
    val problems: StateFlow<Map<String, LoadProblem>> = _problems.asStateFlow()
    private fun setProblem(id: String, p: LoadProblem?) = _problems.update { if (p == null) it - id else it + (id to p) }

    /** What an HTTP status means for the person who added the link. */
    internal fun problemOf(status: Int): LoadProblem = when (status) {
        401, 403 -> LoadProblem.REFUSED
        404, 410 -> LoadProblem.NOT_FOUND
        else -> LoadProblem.SERVER_ERROR
    }

    /** When [p]'s saved copy was downloaded, or null when there is none. */
    fun updatedAt(context: Context, p: Playlist): Long? = File(context.filesDir, fileName(p)).lastModified().takeIf { it > 0 }

    /** Playlist [id]'s group-titles in its own order, each with its number of channels. */
    fun groups(id: String): List<Pair<String, Int>> = byNumber.values.filter { playlistOfGroup(it.group) == id }
        .groupBy { displayGroup(it.group) }.entries.sortedBy { (_, l) -> l.minOf { it.stbNumber } }.map { (g, l) -> g to l.size }

    fun isCustom(number: Int): Boolean = number in FIRST..LAST || number in LEGACY_FIRST..LEGACY_LAST
    fun isCustom(channelId: String): Boolean = channelId.toIntOrNull()?.let(::isCustom) == true

    /** Category key of [groupTitle] in playlist [id]; see [displayGroup]. */
    fun groupKey(id: String, groupTitle: String) = "pl:$id:$groupTitle"
    fun isPlaylistGroup(group: String) = group.startsWith("pl:")
    fun playlistOfGroup(group: String): String? = if (isPlaylistGroup(group)) group.substringAfter(':').substringBefore(':') else null
    /** What the user sees for a category: a playlist's group-title without its `pl:<id>:` prefix. */
    fun displayGroup(group: String): String = if (isPlaylistGroup(group)) group.substringAfter(':').substringAfter(':') else group

    /**
     * Channels of every enabled playlist. [network] = false reads the saved copies only (startup never
     * waits on them); true downloads a copy older than [freshMs] (or every one in [force], by id),
     * falling back to the saved copy. Never throws: a bad playlist must not hide anything else.
     */
    suspend fun load(context: Context, network: Boolean, force: Set<String> = emptySet(), quick: Boolean = false): List<Channel> = withContext(Dispatchers.IO) {
        val all = runCatching { SettingsManager(context).playlistsFlow.first() }.getOrDefault(emptyList())
        // Saved copies of removed playlists (and of the old single-link builds) go.
        val keep = all.mapTo(HashSet()) { fileName(it) }
        context.filesDir.listFiles { f -> (f.name.startsWith(FILE_PREFIX) || f.name.startsWith("custom_playlist")) && f.name !in keep }
            ?.forEach { it.delete() }
        PlaylistGuide.prune(context, all.mapTo(HashSet()) { it.id })
        val loaded = coroutineScope {
            all.filter { it.enabled }.map { p -> async { p to loadOne(context, p, network, p.id in force, quick) } }.awaitAll()
        }
        // Playlists numbered the old way: their favourites / recents / last channel move to the new ids once.
        loaded.forEach { (p, l) ->
            val old = l?.legacy ?: return@forEach
            try {
                SettingsManager(context).migratePlaylistIds(p.id, old)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Playlist ${p.id}: moving saved ids failed: ${e.javaClass.simpleName}")
            }
        }
        val results = loaded.map { (p, l) -> p to l?.channels }
        byNumber.clear()
        // Not on a retry's download: looking again would open a second stream on the login being retried.
        if (!quick) kinds.clear()
        _guides.value = loaded.mapNotNull { (p, l) ->
            l?.guide?.takeIf { it.isNotEmpty() }?.let { p.id to PlaylistGuide.Source(p.id, it, p.userAgent, p.guideShiftMin * 60_000L) }
        }.toMap()
        _counts.value = results.associate { (p, list) -> p.id to (list?.size ?: -1) }
        results.flatMap { (p, list) ->
            list.orEmpty().also { l -> l.forEach { byNumber[it.channelNumber] = it } }
                .filter { p.hiddenGroups.isEmpty() || displayGroup(it.group) !in p.hiddenGroups }.map { toChannel(p, it) }
        }
    }

    /** A loaded playlist; [legacy] = old id -> new id when its saved ids still need moving ([Playlist.ids]). */
    private class Loaded(val channels: List<ZeeChannel>, val legacy: Map<String, String>?, val guide: List<String>)

    /** For [PlaylistGuide]: channel [number]'s tvg-id and name, its playlist's guide, and all of that playlist's entries. */
    internal fun guideEntry(number: Int): PlaylistGuide.Entry? = byNumber[number]?.let { PlaylistGuide.Entry(it.tvgId, it.name) }
    internal fun guideSource(number: Int): PlaylistGuide.Source? = byNumber[number]?.group?.let(::playlistOfGroup)?.let { _guides.value[it] }
    internal fun guideEntries(playlistId: String): Set<PlaylistGuide.Entry> =
        byNumber.values.filter { playlistOfGroup(it.group) == playlistId }.mapTo(HashSet()) { PlaylistGuide.Entry(it.tvgId, it.name) }

    /** Null when the playlist could not be loaded at all. */
    private fun loadOne(context: Context, p: Playlist, network: Boolean, force: Boolean, quick: Boolean = false): Loaded? = try {
        val url = p.sourceUrl()
        val file = File(context.filesDir, fileName(p))
        if (url.isBlank()) null else {
            val stale = !file.exists() || due(System.currentTimeMillis() - file.lastModified(), p.freshMs(freshMs))
            // [quick]: a player retry waits on it, so no 2-minute Settings wait.
            val timeout = if (force && !quick) SAVE_MS else RETRY_MS.takeIf { quick } ?: QUICK_MS
            // Xtream: the panel's API first (what other players use; many panels switch get.php off), get.php as the fallback.
            // An unreachable Xtream host isn't asked twice (get.php would wait out a second timeout).
            val fetched = if (network && (force || stale)) {
                try { (if (p.isXtream) xtreamLive(p, timeout) else null) ?: download(p, url, timeout) } catch (e: java.io.IOException) { setProblem(p.id, LoadProblem.UNREACHABLE); null }
            } else null
            val text = (fetched?.also { file.writeTextAtomically(it); setProblem(p.id, null) })
                ?: file.takeIf { it.exists() }?.readText()
            text?.let { t ->
                val entries = ZeeRepository.parseM3u(t, raw = true, defaultUserAgent = p.userAgent)
                Loaded(numbered(p, entries), if (p.ids < Playlist.IDS_CURRENT) legacyIds(p, entries) else null,
                    PlaylistGuide.linksFor(p.guideLinks, PlaylistGuide.linksOf(t.substringBefore('\n')).ifEmpty { listOfNotNull(p.xtreamGuideUrl().ifEmpty { null }) }))
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "Playlist ${p.id} failed: ${e.javaClass.simpleName}")
        null
    }

    /** The reload timer runs every [freshMs]; a copy that was a little late last time is due with it, not a round later. */
    internal fun due(ageMs: Long, freshMs: Long): Boolean = freshMs != Long.MAX_VALUE && ageMs > freshMs - minOf(freshMs / 4, 5 * 60_000L)

    private fun fileName(p: Playlist) = "$FILE_PREFIX${p.id}.m3u"

    /** [license] prefix for a ClearKey licence server link; [streamData] turns it into keys (never sent to Widevine). */
    internal const val CLEARKEY_URL = "clearkey-url:"

    /**
     * The player's licence for an entry: `jwk:<json>` for ClearKey (`kid:key` pairs, a `{"kid":"key"}`
     * map or a JSON key set; hex, dashed UUID or base64 values), a Widevine licence link (Kodi's
     * `https://…|headers…` keeps only the link; see [licenseHeaders]), [CLEARKEY_URL] + link when
     * `license_type` says the link is a ClearKey server, or "" when none.
     */
    internal fun license(zc: ZeeChannel): String {
        val k = zc.licenseKey.trim()
        return when {
            k.isEmpty() -> ""
            k.startsWith("{") && "\"keys\"" in k -> "jwk:$k"
            // Kodi's {"<kid>":"<key>"} map.
            k.startsWith("{") -> jwkOf(clearKeyPairsOf(k))
            k.startsWith("http://", true) || k.startsWith("https://", true) ->
                k.substringBefore('|').let { if (zc.licenseType.contains("clearkey", ignoreCase = true)) CLEARKEY_URL + it else it }
            else -> jwkOf(k)
        }
    }

    private fun jwkOf(pairs: String) = ZeeRepository.clearKeyToJwkJson(pairs).let { if (it.isEmpty()) "" else "jwk:$it" }

    /** A `{"<kid>":"<key>", …}` map as `kid:key,…` (32-hex each; entries that aren't 16 bytes are left out). */
    internal fun clearKeyPairsOf(json: String): String =
        Regex(""""([^"]+)"\s*:\s*"([^"]+)"""").findAll(json).mapNotNull { m ->
            val kid = ZeeRepository.normalizeKeyId(m.groupValues[1].trim()) ?: return@mapNotNull null
            val key = ZeeRepository.normalizeKeyId(m.groupValues[2].trim()) ?: return@mapNotNull null
            "$kid:$key"
        }.joinToString(",")

    /** The headers of a Kodi licence link (`https://…|User-Agent=…&Referer=…|R{SSM}|`), for the licence request. */
    internal fun licenseHeaders(licenseKey: String): Map<String, String> {
        val k = licenseKey.trim()
        if (!(k.startsWith("http://", true) || k.startsWith("https://", true)) || '|' !in k) return emptyMap()
        return ZeeRepository.pipeHeaders(k.substringAfter('|').substringBefore('|')).associate { (n, v) ->
            when (n) {
                "user-agent" -> "User-Agent"
                "referer", "referrer" -> "Referer"
                "origin" -> "Origin"
                "cookie" -> "Cookie"
                "content-type" -> "Content-Type"
                "authorization" -> "Authorization"
                else -> n
            } to v
        }.filterValues { it.isNotEmpty() }
    }

    /**
     * Keys from a ClearKey licence server link, as `jwk:<json>`, or "" (the stream then fails as any
     * undecryptable one would). Asked once with GET, which is what the simple key servers in IPTV lists
     * answer (a key set, a `{"kid":"key"}` map or `kid:key` text). Neither the link nor keys are logged.
     */
    private fun clearKeyFromServer(url: String, headers: Map<String, String>): String = try {
        val req = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        Net.client.newBuilder().callTimeout(8, TimeUnit.SECONDS).build().newCall(req).execute().use { res ->
            if (!res.isSuccessful) { Log.w(TAG, "ClearKey server: HTTP ${res.code}"); return "" }
            val body = res.body?.source()?.let { src -> src.request(65_536); src.buffer.readUtf8(minOf(65_536L, src.buffer.size)) }?.trim().orEmpty()
            when {
                body.startsWith("{") && "\"keys\"" in body -> "jwk:$body"
                body.startsWith("{") -> jwkOf(clearKeyPairsOf(body))
                else -> jwkOf(body)
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "ClearKey server failed: ${e.javaClass.simpleName}")
        ""
    }

    private fun toChannel(p: Playlist, zc: ZeeChannel): Channel {
        val lic = license(zc)
        return Channel(
            id = zc.channelNumber.toString(),
            name = zc.name,
            logoUrl = zc.logoUrl,
            group = zc.group,
            streamUrl = "",
            isDrm = lic.isNotEmpty(),
            channelNumber = zc.channelNumber,
            licenseUrl = lic.ifEmpty { null },
            language = zc.language,
            source = p.id,
            dialNumber = zc.stbNumber,
        )
    }

    /**
     * Live entries only (an Xtream list also carries its film and series library), at most
     * [MAX_CHANNELS], numbered inside [p]'s block from a stable key so favourites survive a reordered
     * playlist or a changed Xtream password: Xtream's stream id, else name + group + tvg-id. A clash
     * moves to the next free number in the block. Category = `pl:<id>:<group-title>` (the playlist's
     * name when it has none); the shown/dialled number (kept in stbNumber) = tvg-chno when every channel
     * has a distinct one, else the position 1, 2, 3…
     */
    internal fun numbered(p: Playlist, entries: List<ZeeChannel>): List<ZeeChannel> {
        val live = liveOnly(entries).take(MAX_CHANNELS)
        val chnos = live.map { it.stbNumber }
        val useChno = chnos.all { it in 1..9999 } && chnos.toSet().size == chnos.size
        val numbers = assign(p, live, FIRST + p.block * BLOCK, BLOCK)
        return live.mapIndexedNotNull { i, zc ->
            val n = numbers[i].takeIf { it >= 0 } ?: return@mapIndexedNotNull null
            zc.copy(
                id = n.toString(), channelNumber = n, tvgId = zc.id,
                group = groupKey(p.id, zc.group.ifBlank { p.name }),
                stbNumber = if (useChno) zc.stbNumber else i + 1,
            )
        }
    }

    /**
     * Old id -> new id for the channels of [entries], with the numbering used before beta 38 (first
     * 3,000 live entries, 5,000 numbers from 50000 + block * 5000), so saved favourites follow the move.
     */
    internal fun legacyIds(p: Playlist, entries: List<ZeeChannel>): Map<String, String> {
        val live = liveOnly(entries)
        val now = assign(p, live.take(MAX_CHANNELS), FIRST + p.block * BLOCK, BLOCK)
        val old = assign(p, live.take(LEGACY_MAX_CHANNELS), LEGACY_FIRST + p.block * LEGACY_BLOCK, LEGACY_BLOCK)
        return buildMap { old.forEachIndexed { i, o -> if (o >= 0 && now[i] >= 0) put(o.toString(), now[i].toString()) } }
    }

    private fun liveOnly(entries: List<ZeeChannel>) =
        entries.filter { val path = it.streamUrl.substringBefore('?'); "/movie/" !in path && "/series/" !in path }

    /**
     * A number in base until base + size for each of [live] (-1 when the block is full), from a stable
     * key: Xtream's stream id, else name + group + tvg-id; a clash takes the next free number (wrapping).
     */
    private fun assign(p: Playlist, live: List<ZeeChannel>, base: Int, size: Int): IntArray {
        val used = HashSet<Int>()
        return IntArray(live.size) { i ->
            val zc = live[i]
            val key = if (p.isXtream) zc.streamUrl.substringBefore('?').substringAfterLast('/').substringBefore('.')
                      else "${zc.name}|${zc.group}|${zc.id}"
            val crc = CRC32().apply { update(key.toByteArray()) }.value
            var slot = (crc % size).toInt()
            var tries = 0
            while (!used.add(base + slot) && ++tries < size) slot = (slot + 1) % size
            if (tries >= size) -1 else base + slot
        }
    }

    /**
     * How to play own-playlist channel [channelId]; null when it isn't in a playlist (any more).
     * [failed] = the player is retrying it: its playlist is downloaded again first (see [reloadAfterFailure]).
     */
    suspend fun streamData(context: Context, channelId: String, failed: Boolean = false): StreamData? {
        val n = channelId.toIntOrNull() ?: return null
        if (byNumber[n] == null) load(context, network = false)
        if (failed) reloadAfterFailure(context, n)
        val zc = byNumber[n] ?: return null
        val headers = streamHeaders(zc)
        val path = zc.streamUrl.substringBefore('?').lowercase()
        if (failed && wrongType.remove(n)) withContext(Dispatchers.IO) { sniff(zc.streamUrl, headers) }?.let { corrected[n] = it }
        val kind = corrected[n] ?: linkKind(zc) ?: run {
            // No extension (common in IPTV lists): look at the first bytes once.
            // Not for a provider login's link: it may allow one viewer, and the look would be that viewer.
            // Its first try lets the player detect; only if nothing played is it looked at.
            kinds[n] ?: (if (failed || !isLoginLink(path)) withContext(Dispatchers.IO) { sniff(zc.streamUrl, headers) } else null)
                ?.also { kinds[n] = it } ?: 2
        }
        val licHeaders = headers + licenseHeaders(zc.licenseKey)
        val lic = license(zc).let { l ->
            if (l.startsWith(CLEARKEY_URL)) withContext(Dispatchers.IO) { clearKeyFromServer(l.removePrefix(CLEARKEY_URL), licHeaders) } else l
        }
        return StreamData(
            // RTSP over TCP first (`rtspt`): the usual UDP rarely gets through a home router, and waiting for it takes 8 s.
            streamUrl = if (!failed && zc.streamUrl.startsWith("rtsp://", true)) "rtspt" + zc.streamUrl.drop(4) else zc.streamUrl,
            licenseUrl = lic,
            isMpd = kind == 1,
            headers = headers,
            licenseHeaders = licHeaders,
            detectType = kind == 2,
            mimeType = when {
                kind == 3 -> "application/vnd.ms-sstr+xml"
                corrected[n] == 2 -> "video/mp2t" // plain video behind a link named .m3u8 or .mpd: without this the name wins again
                else -> null
            },
        )
    }

    /**
     * The headers of entry [zc], for its manifest and segments. A cookie the playlist gives goes out whole;
     * when the link also carries an Akamai token the cookie doesn't have, the token is added to it.
     */
    internal fun streamHeaders(zc: ZeeChannel): Map<String, String> = buildMap {
        put("User-Agent", zc.userAgent)
        put("Referer", zc.referer)
        put("Origin", zc.origin)
        val token = JioApiClient.extractHdneaToken(zc.streamUrl).substringBefore('&')
        val own = zc.cookie.trim().trimEnd(';')
        put("Cookie", if (own.isNotEmpty() && token.isNotEmpty() && "__hdnea__=" !in own) "$own; __hdnea__=$token" else own)
    }.mapValues { (_, v) -> v.filter { it in ' '..'~' }.trim() }.filterValues { it.isNotEmpty() }

    /**
     * Channel [n] failed to play: many playlists (JioTV+ style, #71) carry links with a token that expires
     * after a few hours, so its playlist is downloaded again, unless its copy is under [RETRY_RELOAD_MS] old
     * or a failure already did so that recently. Numbers come from a stable key, so [n] stays the same channel.
     */
    private suspend fun reloadAfterFailure(context: Context, n: Int) {
        val id = byNumber[n]?.group?.let(::playlistOfGroup) ?: return
        val now = System.currentTimeMillis()
        val file = File(context.filesDir, "$FILE_PREFIX$id.m3u")
        if (file.exists() && now - file.lastModified() < RETRY_RELOAD_MS) return
        if (retryReloaded[id]?.let { now - it < RETRY_RELOAD_MS } == true) return
        retryReloaded[id] = now
        Log.d(TAG, "Playlist $id: a channel failed, downloading it again")
        load(context, network = true, force = setOf(id), quick = true)
    }

    /** [channelId]'s stream if it may be loaded before it is opened ([isPublicLink]), else null. Asks no server. */
    suspend fun preloadData(context: Context, channelId: String): StreamData? {
        val zc = channelId.toIntOrNull()?.let { byNumber[it] } ?: return null
        if (!isPublicLink(zc.streamUrl) || license(zc).startsWith(CLEARKEY_URL)) return null
        return streamData(context, channelId)
    }

    /**
     * A plain HLS or DASH link, or one signed for everybody (Akamai), so opening it early costs nobody anything.
     * Links with any sign of a login are left alone: many providers allow one viewer and cut the channel playing (#97).
     */
    internal fun isPublicLink(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('|')
        if (!path.startsWith("http", true) || '@' in path || LOGIN_FILE.matches(path)) return false
        if (!path.endsWith(".mpd", true) && !path.endsWith(".m3u8", true)) return false
        return url.substringAfter('?', "").substringBefore('|').split('&').all { it.isEmpty() || it.substringBefore('=').lowercase() in SIGNATURES }
    }
    private val LOGIN_FILE = Regex("https?://[^/]+/(?:live/)?[^/]+/[^/]+/\\d+\\.\\w+", RegexOption.IGNORE_CASE)
    private val SIGNATURES = setOf("__hdnea__", "hdnea", "hdnts", "hdntl")

    /** Channel [n] plays: its type is right, so a later retry doesn't open its link an extra time to look. */
    fun played(n: Int) { kinds.putIfAbsent(n, 2) }

    /** Channel [n]'s link isn't the type it looks like: the next try looks at the stream itself and keeps to what it finds. */
    fun wrongFormat(n: Int) {
        // Not for a login's own .ts/.m3u8 link: it is what it says, and a look could be the one viewer it allows.
        if (byNumber[n]?.let { !it.streamUrl.startsWith("http", true) || LOGIN_FILE.matches(it.streamUrl.substringBefore('?')) } != false) return
        kinds.remove(n); corrected.remove(n); wrongType.add(n)
    }
    private val wrongType: MutableSet<Int> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())
    private val corrected = java.util.concurrent.ConcurrentHashMap<Int, Int>()

    /** The stream type [zc]'s entry or link gives away (numbers as in [kindOf]); null = look at the stream. */
    internal fun linkKind(zc: ZeeChannel): Int? {
        val path = zc.streamUrl.substringBefore('?').lowercase()
        return when {
            zc.isMpd -> 1
            path.endsWith(".m3u8") || zc.statedType == "hls" -> 0
            zc.statedType == "ism" -> 3
            isRtsp(path) || SMOOTH_LINK.matches(path) || path.endsWith(".ts") || path.endsWith(".mp4") -> 2 // the player detects these
            else -> null
        }
    }

    internal fun isRtsp(url: String): Boolean = url.startsWith("rtsp://", true) || url.startsWith("rtspt://", true)
    private val SMOOTH_LINK = Regex(".*\\.isml?(/manifest)?", RegexOption.IGNORE_CASE)

    /** An Xtream-style link, `…/user/password/123` or `…/live/user/password/123`. [url] without its query. */
    internal fun isLoginLink(url: String): Boolean = LOGIN_LINK.matches(url)
    private val LOGIN_LINK = Regex("https?://[^/]+/(?:live/)?[^/]+/[^/]+/\\d+", RegexOption.IGNORE_CASE)

    /** What a stream's first characters say: 0 = HLS, 1 = DASH, 3 = SmoothStreaming, 2 = something else (e.g. MPEG-TS); null = no stream (nothing, or a web page). */
    internal fun kindOf(start: String): Int? {
        val head = start.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        return when {
            head.isEmpty() || head.startsWith("<!doctype", true) || head.startsWith("<html", true) -> null
            head.startsWith("#EXTM3U") -> 0
            "SmoothStreamingMedia" in head.replace("\u0000", "") -> 3 // often UTF-16
            head.startsWith("<MPD") || head.startsWith("<?xml") -> 1
            else -> 2
        }
    }

    /** [kindOf] the stream at [url], or null when it didn't answer: never remembered, or every later try would use the wrong type. */
    private fun sniff(url: String, headers: Map<String, String>): Int? = try {
        val req = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        Net.client.newBuilder().callTimeout(5, TimeUnit.SECONDS).build().newCall(req).execute().use { res ->
            if (!res.isSuccessful) return null
            val src = res.body?.source() ?: return null
            src.request(256)
            kindOf(src.buffer.readUtf8(minOf(256L, src.buffer.size)))
        }
    } catch (e: Exception) {
        null
    }

    /**
     * The playlist's live entries as M3U text, or null (failed, timed out, or no entries). Read line by
     * line so a huge Xtream list never sits in memory: film/series entries are dropped as they arrive
     * and reading stops after [MAX_CHANNELS] live entries. The link is never logged (Xtream links hold
     * a password).
     */
    private fun download(p: Playlist, url: String, timeoutMs: Long): String? = try {
        val client = Net.client.newBuilder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build()
        client.newCall(Request.Builder().url(url).header("User-Agent", p.userAgent.ifEmpty { "Mozilla/5.0" }).build()).execute().use { res ->
            // A refused Xtream login already said so: get.php only repeats it in its own way.
            fun failed(why: LoadProblem) { if (_problems.value[p.id] != LoadProblem.LOGIN) setProblem(p.id, why) }
            if (!res.isSuccessful) { Log.w(TAG, "Playlist download failed: HTTP ${res.code}"); failed(problemOf(res.code)); return null }
            val reader = res.body?.charStream()?.buffered() ?: return null
            keepLive(reader.lineSequence()) ?: run { failed(LoadProblem.NOT_A_PLAYLIST); null }
        }
    } catch (e: Exception) {
        Log.w(TAG, "Playlist download failed: ${e.javaClass.simpleName}")
        setProblem(p.id, LoadProblem.UNREACHABLE)
        null
    }

    /** An Xtream login's own details; [expiresAt] in ms, 0 = it doesn't end; a count is -1 when the server doesn't say. */
    data class Account(val active: Boolean, val expiresAt: Long, val connections: Int, val maxConnections: Int)

    /** Asks [p]'s server about the login; null when it isn't an Xtream login or the server doesn't say. */
    suspend fun account(p: Playlist): Account? = withContext(Dispatchers.IO) {
        if (!p.isXtream || p.needsPassword) return@withContext null
        try {
            val url = "${Playlist.normalizeServer(p.server)}/player_api.php?username=${java.net.URLEncoder.encode(p.user, "UTF-8")}&password=${java.net.URLEncoder.encode(p.pass, "UTF-8")}"
            Net.client.newBuilder().callTimeout(10, TimeUnit.SECONDS).build()
                .newCall(Request.Builder().url(url).header("User-Agent", p.userAgent.ifEmpty { "Mozilla/5.0" }).build()).execute().use { res ->
                    val src = res.body?.source()?.takeIf { res.isSuccessful } ?: return@use null
                    src.request(65_536)
                    accountOf(src.buffer.readUtf8(minOf(65_536L, src.buffer.size)))
                }
        } catch (e: Exception) {
            Log.w(TAG, "Xtream account: ${e.javaClass.simpleName}")
            null
        }
    }

    internal fun accountOf(json: String): Account? {
        val u = runCatching { org.json.JSONObject(json).optJSONObject("user_info") }.getOrNull() ?: return null
        // Servers send these as text or as numbers.
        fun num(k: String) = if (u.isNull(k)) null else u.optString(k).trim().toLongOrNull()
        val status = u.optString("status")
        return Account(
            active = num("auth") != 0L && (status.isEmpty() || status.equals("Active", ignoreCase = true) || status.equals("Trial", ignoreCase = true)),
            expiresAt = (num("exp_date") ?: 0L) * 1000, connections = num("active_cons")?.toInt() ?: -1, maxConnections = num("max_connections")?.toInt() ?: -1,
        )
    }

    /**
     * An Xtream login's live channels through `player_api.php` (categories + live streams), as M3U
     * text, or null (wrong login, API off, timeout). Stream links are `/live/user/pass/<id>.<ext>`, so
     * [numbered] keys them by the same stream id as get.php links and favourites survive.
     */
    private fun xtreamLive(p: Playlist, timeoutMs: Long): String? = try {
        val base = Playlist.normalizeServer(p.server)
        val q = "username=${java.net.URLEncoder.encode(p.user, "UTF-8")}&password=${java.net.URLEncoder.encode(p.pass, "UTF-8")}"
        val client = Net.client.newBuilder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build()
        fun <T> api(action: String, read: (android.util.JsonReader) -> T): T? =
            client.newCall(Request.Builder().url("$base/player_api.php?$q&action=$action").header("User-Agent", p.userAgent.ifEmpty { "Mozilla/5.0" }).build()).execute().use { res ->
                if (!res.isSuccessful) { Log.w(TAG, "Xtream $action: HTTP ${res.code}"); return@use null }
                val r = android.util.JsonReader(res.body?.charStream() ?: return@use null)
                // A refused login answers an object ({"user_info":{"auth":0}}), not a list.
                if (r.peek() != android.util.JsonToken.BEGIN_ARRAY) { Log.w(TAG, "Xtream $action: not a list (login refused?)"); setProblem(p.id, LoadProblem.LOGIN); return@use null }
                read(r)
            }
        fun obj(r: android.util.JsonReader): Map<String, String> {
            val m = HashMap<String, String>()
            r.beginObject()
            while (r.hasNext()) {
                val k = r.nextName()
                if (r.peek() == android.util.JsonToken.STRING || r.peek() == android.util.JsonToken.NUMBER) m[k] = r.nextString() else r.skipValue()
            }
            r.endObject()
            return m
        }
        val cats = api("get_live_categories") { r ->
            val m = HashMap<String, String>(); r.beginArray()
            while (r.hasNext()) obj(r).let { o -> o["category_id"]?.let { id -> m[id] = o["category_name"].orEmpty() } }
            m
        }.orEmpty()
        val ext = if (p.format == "m3u8") "m3u8" else "ts"
        api("get_live_streams") { r ->
            val out = StringBuilder("#EXTM3U\n"); var n = 0; r.beginArray()
            while (r.hasNext() && n < MAX_CHANNELS) {
                val o = obj(r)
                val id = o["stream_id"] ?: continue
                out.append(xtreamEntry(base, p.user, p.pass, ext, id, o["name"].orEmpty(), o["stream_icon"].orEmpty(),
                    o["epg_channel_id"].orEmpty(), cats[o["category_id"]].orEmpty(), o["num"]?.toIntOrNull() ?: 0))
                n++
            }
            if (n > 0) out.toString() else null
        }
    } catch (e: java.io.IOException) {
        throw e // network down: the caller skips get.php
    } catch (e: Exception) {
        Log.w(TAG, "Xtream API failed: ${e.javaClass.simpleName}")
        null
    }

    /** One live channel as an M3U entry (quotes dropped from the attributes so the line still parses). */
    internal fun xtreamEntry(base: String, user: String, pass: String, ext: String, id: String, name: String,
                             logo: String, epgId: String, group: String, num: Int): String {
        fun a(s: String) = s.replace("\"", "").replace("\n", " ").trim()
        // A login with ?, #, / or spaces must not break the link (or the stream-id key in [numbered]).
        fun seg(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        val chno = if (num > 0) " tvg-chno=\"$num\"" else ""
        return "#EXTINF:-1 tvg-id=\"${a(epgId)}\" tvg-name=\"${a(name)}\" tvg-logo=\"${a(logo)}\" group-title=\"${a(group)}\"$chno,${a(name)}\n" +
            "$base/live/${seg(user)}/${seg(pass)}/$id.$ext\n"
    }

    /** The live entries of an M3U, as M3U text (null when none); see [download]. */
    internal fun keepLive(lines: Sequence<String>): String? {
        val out = StringBuilder()
        var guide = emptyList<String>()
        val pending = ArrayList<String>()
        var kept = 0
        var read = 0L
        for (raw in lines) {
            read += raw.length + 1
            if (read > MAX_CHARS) break
            val line = raw.trim()
            when {
                line.startsWith("http://") || line.startsWith("https://") || isRtsp(line) -> {
                    val path = line.substringBefore('?')
                    if (pending.any { it.startsWith("#EXTINF") } && "/movie/" !in path && "/series/" !in path) {
                        pending.forEach { out.append(it).append('\n') }
                        out.append(line).append('\n')
                        if (++kept >= MAX_CHANNELS) break
                    }
                    pending.clear()
                }
                // Tags may come before #EXTINF (#KODIPROP / #EXTVLCOPT first is common): they belong to
                // this entry. Only an earlier #EXTINF that never got a link goes, with its tags.
                line.startsWith("#EXTINF") -> { if (pending.any { it.startsWith("#EXTINF") }) pending.clear(); pending.add(line) }
                // The first line names the playlist's guide (some lists put it on a line of its own below); the rest isn't needed.
                line.trimStart('\uFEFF').startsWith("#EXTM3U", ignoreCase = true) -> if (guide.isEmpty()) guide = PlaylistGuide.linksOf(line)
                line.startsWith("#") -> {
                    if (kept == 0 && guide.isEmpty()) guide = PlaylistGuide.linksOf(line)
                    pending.add(line)
                }
            }
        }
        if (kept == 0) return null
        val header = if (guide.isEmpty()) "#EXTM3U\n" else "#EXTM3U x-tvg-url=\"${guide.joinToString(",")}\"\n"
        return out.insert(0, header).toString()
    }
}
