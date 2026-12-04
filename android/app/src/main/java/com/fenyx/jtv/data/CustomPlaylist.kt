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
    private const val MAX_BYTES = 10L * 1024 * 1024
    private const val CACHE_FILE = "custom_playlist.m3u"

    private val byNumber = ConcurrentHashMap<Int, ZeeChannel>()

    fun isCustom(number: Int): Boolean = number in FIRST..LAST
    fun isCustom(channelId: String): Boolean = channelId.toIntOrNull()?.let(::isCustom) == true

    /**
     * The playlist's channels. [network] = false reads the saved copy only (startup never waits on it);
     * true downloads it first and falls back to the saved copy. No link set: none, and the copy is removed.
     */
    suspend fun load(context: Context, network: Boolean): List<Channel> = withContext(Dispatchers.IO) {
        val url = SettingsManager(context).customPlaylistUrlFlow.first()
        val file = File(context.filesDir, CACHE_FILE)
        if (url.isBlank()) {
            byNumber.clear()
            file.delete()
            return@withContext emptyList()
        }
        val text = (if (network) download(url)?.also { runCatching { file.writeTextAtomically(it) } } else null)
            ?: runCatching { file.readText() }.getOrNull()
            ?: return@withContext emptyList()
        val parsed = toChannels(ZeeRepository.parseM3u(text, raw = true))
        byNumber.clear()
        parsed.forEach { byNumber[it.channelNumber] = it }
        parsed.map { zc ->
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
        return StreamData(
            streamUrl = zc.streamUrl,
            licenseUrl = if (jwk.isNotEmpty()) "jwk:$jwk" else "",
            isMpd = zc.isMpd,
            headers = headers,
            licenseHeaders = headers,
            // Xtream / IPTV links are often plain MPEG-TS with no extension: let the player detect it.
            detectType = !zc.isMpd && !zc.streamUrl.substringBefore('?').endsWith(".m3u8", ignoreCase = true),
        )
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

    /** The playlist text, or null (failed, too big, or not an M3U). The link is never logged: Xtream links hold a password. */
    private fun download(url: String): String? = try {
        Net.client.newCall(Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build()).execute().use { res ->
            if (!res.isSuccessful) { Log.w(TAG, "Playlist download failed: HTTP ${res.code}"); return null }
            val src = res.body?.source() ?: return null
            val buf = okio.Buffer()
            while (buf.size <= MAX_BYTES && src.read(buf, 64 * 1024) != -1L) { /* read on */ }
            if (buf.size > MAX_BYTES) { Log.w(TAG, "Playlist larger than ${MAX_BYTES / 1024 / 1024} MB, ignored"); return null }
            buf.readUtf8().takeIf { "#EXTINF" in it }
        }
    } catch (e: Exception) {
        Log.w(TAG, "Playlist download failed: ${e.javaClass.simpleName}")
        null
    }
}
