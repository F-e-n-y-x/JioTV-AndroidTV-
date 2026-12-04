package com.fenyx.jtv.data

import android.content.Context
import android.util.Log
import com.fenyx.jtv.data.JioApiClient.StreamData
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32

/**
 * The user's own M3U playlist (an Xtream server works too, through its `get.php?...type=m3u_plus` link).
 *
 * Kept apart from Jio so it can never break or replace a Jio channel:
 * - its channels get numbers in [FIRST]..[LAST] (Jio ids are < 4000, the bundled third-party list's
 *   own fallback ids start at 9000), so they never replace a Jio channel the way the bundled
 *   third-party Zee/Sony list deliberately does;
 * - they all sit in one category, [GROUP], so Jio's categories and language grouping are untouched;
 * - their streams never go to Jio: no geturl, no Jio token or header is ever sent to these hosts;
 * - they are never written into Jio's channel cache: [JioApiClient] adds them on every load.
 */
object CustomPlaylist {
    private const val TAG = "CustomPlaylist"
    const val GROUP = "My channels"
    const val FIRST = 50_000
    const val LAST = 99_999
    private const val MAX_CHANNELS = 3_000
    /** Hard stop on what is read; an Xtream m3u_plus list with its film library can be 100+ MB. */
    private const val MAX_CHARS = 300L * 1024 * 1024
    /** The saved copy is re-downloaded at most this often (a big Xtream list must not download on every start). */
    private const val FRESH_MS = 12 * 60 * 60 * 1000L
    /** Background loads (they can sit next to Jio's list load) give up after this; Settings waits longer. */
    private const val QUICK_MS = 8_000L
    private const val SAVE_MS = 120_000L

    private val byNumber = ConcurrentHashMap<Int, ZeeChannel>()
    /** Sniffed stream type per channel number for links with no extension: 0 = HLS, 1 = DASH, 2 = let the player detect. */
    private val kinds = ConcurrentHashMap<Int, Int>()

    fun isCustom(number: Int): Boolean = number in FIRST..LAST
    fun isCustom(channelId: String): Boolean = channelId.toIntOrNull()?.let(::isCustom) == true

    /**
     * The playlist's channels. [network] = false reads the saved copy only (startup never waits on it);
     * true downloads it when the copy is older than [FRESH_MS] (or [force]), falling back to the copy.
     * No link set: none, and the copy is removed. Never throws: a bad playlist must not hide Jio's list.
     */
    suspend fun load(context: Context, network: Boolean, force: Boolean = false): List<Channel> = withContext(Dispatchers.IO) {
        try {
            loadOrThrow(context, network, force)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "Own playlist failed: ${e.javaClass.simpleName}")
            emptyList()
        }
    }

    private suspend fun loadOrThrow(context: Context, network: Boolean, force: Boolean): List<Channel> {
        val url = SettingsManager(context).customPlaylistUrlFlow.first()
        // One copy per link (the name is a checksum, so the link itself is never on disk twice).
        val name = if (url.isBlank()) "" else "custom_playlist_${CRC32().apply { update(url.toByteArray()) }.value}.m3u"
        context.filesDir.listFiles { f -> f.name.startsWith("custom_playlist") && f.name != name }?.forEach { it.delete() }
        if (url.isBlank()) {
            byNumber.clear()
            return emptyList()
        }
        val file = File(context.filesDir, name)
        val stale = !file.exists() || System.currentTimeMillis() - file.lastModified() > FRESH_MS
        val text = (if (network && (force || stale)) download(url, if (force) SAVE_MS else QUICK_MS)?.also { file.writeTextAtomically(it) } else null)
            ?: runCatching { file.readText() }.getOrNull()
            ?: return emptyList()
        val parsed = toChannels(ZeeRepository.parseM3u(text, raw = true))
        byNumber.clear()
        kinds.clear()
        parsed.forEach { byNumber[it.channelNumber] = it }
        return parsed.map { zc ->
            val jwk = if (zc.licenseKey.isNotEmpty()) ZeeRepository.clearKeyToJwkJson(zc.licenseKey) else ""
            Channel(
                id = zc.channelNumber.toString(),
                name = zc.name,
                logoUrl = zc.logoUrl,
                group = GROUP,
                streamUrl = "",
                isDrm = jwk.isNotEmpty(),
                channelNumber = zc.channelNumber,
                licenseUrl = if (jwk.isNotEmpty()) "jwk:$jwk" else null,
                language = zc.language,
            )
        }
    }

    /** How to play custom channel [channelId]; null when it isn't in the playlist (any more). */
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
            else -> kinds.getOrPut(n) { sniff(zc.streamUrl, headers) }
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
            val head = src.buffer.readUtf8(minOf(256L, src.buffer.size)).trimStart('\uFEFF', ' ', '\n', '\r', '\t')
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
     * Live entries only (an Xtream m3u_plus list also carries its film and series library), at most
     * [MAX_CHANNELS], each with a stable number from its name + link so favourites survive a
     * reordered playlist. A clash moves to the next free number.
     */
    internal fun toChannels(entries: List<ZeeChannel>): List<ZeeChannel> {
        val used = HashSet<Int>()
        val span = LAST - FIRST + 1
        return entries.asSequence()
            .filter { val path = it.streamUrl.substringBefore('?'); "/movie/" !in path && "/series/" !in path }
            .take(MAX_CHANNELS)
            .map { zc ->
                val crc = CRC32().apply { update("${zc.name}|${zc.streamUrl.substringBefore('?')}".toByteArray()) }.value
                var n = FIRST + (crc % span).toInt()
                while (!used.add(n)) n = if (n == LAST) FIRST else n + 1
                zc.copy(id = n.toString(), channelNumber = n, group = GROUP, stbNumber = 0)
            }
            .toList()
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
