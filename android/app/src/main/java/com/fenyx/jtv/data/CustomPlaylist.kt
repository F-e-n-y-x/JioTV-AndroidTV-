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
 * - each playlist owns a fixed block of 5,000 channel numbers inside [FIRST]..[LAST] (Jio ids are
 *   < 4000, the bundled third-party fallback ids start at 9000);
 * - its categories are stored as `pl:<playlist id>:<group-title>` ([groupKey]) and only shown without
 *   the prefix, so a playlist's "Sports" never merges with Jio's Sports (or its language families);
 * - streams never go to Jio: no geturl, no Jio token or header is ever sent to these hosts;
 * - never written into Jio's channel cache: [JioApiClient] / MainViewModel add them on every load.
 */
object CustomPlaylist {
    private const val TAG = "CustomPlaylist"
    const val FIRST = 50_000
    const val LAST = 99_999
    const val BLOCK = 5_000
    private const val MAX_CHANNELS = 3_000
    /** Hard stop on what is read; an Xtream m3u_plus list with its film library can be 100+ MB. */
    private const val MAX_CHARS = 300L * 1024 * 1024
    /** A saved copy is re-downloaded at most this often (a big Xtream list must not download on every start). */
    private const val FRESH_MS = 12 * 60 * 60 * 1000L
    /** Background loads (they can sit next to Jio's list load) give up after this; Settings waits longer. */
    private const val QUICK_MS = 8_000L
    private const val SAVE_MS = 120_000L
    private const val FILE_PREFIX = "playlist_"

    private val byNumber = ConcurrentHashMap<Int, ZeeChannel>()
    /** Sniffed stream type per channel number for links with no extension: 0 = HLS, 1 = DASH, 2 = let the player detect. */
    private val kinds = ConcurrentHashMap<Int, Int>()

    /** Per playlist id: channels loaded, or -1 when it could not be loaded (for Settings). */
    private val _counts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val counts: StateFlow<Map<String, Int>> = _counts.asStateFlow()

    fun isCustom(number: Int): Boolean = number in FIRST..LAST
    fun isCustom(channelId: String): Boolean = channelId.toIntOrNull()?.let(::isCustom) == true

    /** Category key of [groupTitle] in playlist [id]; see [displayGroup]. */
    fun groupKey(id: String, groupTitle: String) = "pl:$id:$groupTitle"
    fun isPlaylistGroup(group: String) = group.startsWith("pl:")
    fun playlistOfGroup(group: String): String? = if (isPlaylistGroup(group)) group.substringAfter(':').substringBefore(':') else null
    /** What the user sees for a category: a playlist's group-title without its `pl:<id>:` prefix. */
    fun displayGroup(group: String): String = if (isPlaylistGroup(group)) group.substringAfter(':').substringAfter(':') else group

    /**
     * Channels of every enabled playlist. [network] = false reads the saved copies only (startup never
     * waits on them); true downloads a copy older than [FRESH_MS] (or every one in [force], by id),
     * falling back to the saved copy. Never throws: a bad playlist must not hide anything else.
     */
    suspend fun load(context: Context, network: Boolean, force: Set<String> = emptySet()): List<Channel> = withContext(Dispatchers.IO) {
        val all = runCatching { SettingsManager(context).playlistsFlow.first() }.getOrDefault(emptyList())
        // Saved copies of removed playlists (and of the old single-link builds) go.
        val keep = all.mapTo(HashSet()) { fileName(it) }
        context.filesDir.listFiles { f -> (f.name.startsWith(FILE_PREFIX) || f.name.startsWith("custom_playlist")) && f.name !in keep }
            ?.forEach { it.delete() }
        val results = coroutineScope {
            all.filter { it.enabled }.map { p -> async { p to loadOne(context, p, network, p.id in force) } }.awaitAll()
        }
        byNumber.clear()
        kinds.clear()
        _counts.value = results.associate { (p, list) -> p.id to (list?.size ?: -1) }
        results.flatMap { (p, list) ->
            list.orEmpty().also { l -> l.forEach { byNumber[it.channelNumber] = it } }.map { toChannel(p, it) }
        }
    }

    /** Null when the playlist could not be loaded at all. */
    private fun loadOne(context: Context, p: Playlist, network: Boolean, force: Boolean): List<ZeeChannel>? = try {
        val url = p.sourceUrl()
        val file = File(context.filesDir, fileName(p))
        if (url.isBlank()) null else {
            val stale = !file.exists() || System.currentTimeMillis() - file.lastModified() > FRESH_MS
            val text = (if (network && (force || stale)) download(url, if (force) SAVE_MS else QUICK_MS)?.also { file.writeTextAtomically(it) } else null)
                ?: file.takeIf { it.exists() }?.readText()
            text?.let { numbered(p, ZeeRepository.parseM3u(it, raw = true)) }
        }
    } catch (e: Exception) {
        Log.w(TAG, "Playlist ${p.id} failed: ${e.javaClass.simpleName}")
        null
    }

    private fun fileName(p: Playlist) = "$FILE_PREFIX${p.id}.m3u"

    private fun toChannel(p: Playlist, zc: ZeeChannel): Channel {
        val jwk = if (zc.licenseKey.isNotEmpty()) ZeeRepository.clearKeyToJwkJson(zc.licenseKey) else ""
        return Channel(
            id = zc.channelNumber.toString(),
            name = zc.name,
            logoUrl = zc.logoUrl,
            group = zc.group,
            streamUrl = "",
            isDrm = jwk.isNotEmpty(),
            channelNumber = zc.channelNumber,
            licenseUrl = if (jwk.isNotEmpty()) "jwk:$jwk" else null,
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
        val live = entries.filter { val path = it.streamUrl.substringBefore('?'); "/movie/" !in path && "/series/" !in path }.take(MAX_CHANNELS)
        val chnos = live.map { it.stbNumber }
        val useChno = chnos.all { it in 1..9999 } && chnos.toSet().size == chnos.size
        val base = FIRST + p.block * BLOCK
        val used = HashSet<Int>()
        return live.mapIndexed { i, zc ->
            val key = if (p.isXtream) zc.streamUrl.substringBefore('?').substringAfterLast('/').substringBefore('.')
                      else "${zc.name}|${zc.group}|${zc.id}"
            val crc = CRC32().apply { update(key.toByteArray()) }.value
            var n = base + (crc % BLOCK).toInt()
            while (!used.add(n)) n = if (n == base + BLOCK - 1) base else n + 1
            zc.copy(
                id = n.toString(), channelNumber = n,
                group = groupKey(p.id, zc.group.ifBlank { p.name }),
                stbNumber = if (useChno) zc.stbNumber else i + 1,
            )
        }
    }

    /** How to play own-playlist channel [channelId]; null when it isn't in a playlist (any more). */
    suspend fun streamData(context: Context, channelId: String): StreamData? {
        val n = channelId.toIntOrNull() ?: return null
        if (byNumber[n] == null) load(context, network = false)
        val zc = byNumber[n] ?: return null
        val jwk = if (zc.licenseKey.isNotEmpty()) ZeeRepository.clearKeyToJwkJson(zc.licenseKey) else ""
        val headers = buildMap {
            if (zc.userAgent.isNotEmpty()) put("User-Agent", zc.userAgent)
            if (zc.referer.isNotEmpty()) put("Referer", zc.referer)
            if (zc.origin.isNotEmpty()) put("Origin", zc.origin)
            if (zc.cookie.isNotEmpty()) put("Cookie", zc.cookie)
        }
        val path = zc.streamUrl.substringBefore('?').lowercase()
        val kind = when {
            zc.isMpd -> 1
            path.endsWith(".m3u8") -> 0
            path.endsWith(".ts") || path.endsWith(".mp4") -> 2
            // No extension (common in IPTV lists): look at the first bytes once.
            else -> kinds[n] ?: withContext(Dispatchers.IO) { sniff(zc.streamUrl, headers) }.also { kinds[n] = it }
        }
        return StreamData(
            streamUrl = zc.streamUrl,
            licenseUrl = if (jwk.isNotEmpty()) "jwk:$jwk" else "",
            isMpd = kind == 1,
            headers = headers,
            licenseHeaders = headers,
            detectType = kind == 2,
        )
    }

    /** 0 = HLS, 1 = DASH, 2 = anything else (e.g. MPEG-TS) or unknown: the player detects it. */
    private fun sniff(url: String, headers: Map<String, String>): Int = try {
        val req = Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        Net.client.newBuilder().callTimeout(5, TimeUnit.SECONDS).build().newCall(req).execute().use { res ->
            val src = res.body?.source() ?: return 2
            src.request(256)
            val head = src.buffer.readUtf8(minOf(256L, src.buffer.size)).trimStart('﻿', ' ', '\n', '\r', '\t')
            when {
                head.startsWith("#EXTM3U") -> 0
                head.startsWith("<MPD") || head.startsWith("<?xml") -> 1
                else -> 2
            }
        }
    } catch (e: Exception) {
        2
    }

    /**
     * The playlist's live entries as M3U text, or null (failed, timed out, or no entries). Read line by
     * line so a huge Xtream list never sits in memory: film/series entries are dropped as they arrive
     * and reading stops after [MAX_CHANNELS] live entries. The link is never logged (Xtream links hold
     * a password).
     */
    private fun download(url: String, timeoutMs: Long): String? = try {
        val client = Net.client.newBuilder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build()
        client.newCall(Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build()).execute().use { res ->
            if (!res.isSuccessful) { Log.w(TAG, "Playlist download failed: HTTP ${res.code}"); return null }
            val reader = res.body?.charStream()?.buffered() ?: return null
            keepLive(reader.lineSequence())
        }
    } catch (e: Exception) {
        Log.w(TAG, "Playlist download failed: ${e.javaClass.simpleName}")
        null
    }

    /** The live entries of an M3U, as M3U text (null when none); see [download]. */
    internal fun keepLive(lines: Sequence<String>): String? {
        val out = StringBuilder("#EXTM3U\n")
        val pending = ArrayList<String>()
        var kept = 0
        var read = 0L
        for (raw in lines) {
            read += raw.length + 1
            if (read > MAX_CHARS) break
            val line = raw.trim()
            when {
                line.startsWith("http://") || line.startsWith("https://") -> {
                    val path = line.substringBefore('?')
                    if (pending.any { it.startsWith("#EXTINF") } && "/movie/" !in path && "/series/" !in path) {
                        pending.forEach { out.append(it).append('\n') }
                        out.append(line).append('\n')
                        if (++kept >= MAX_CHANNELS) break
                    }
                    pending.clear()
                }
                line.startsWith("#EXTINF") -> { pending.clear(); pending.add(line) }
                line.startsWith("#") && !line.startsWith("#EXTM3U") -> pending.add(line)
            }
        }
        return if (kept > 0) out.toString() else null
    }
}
