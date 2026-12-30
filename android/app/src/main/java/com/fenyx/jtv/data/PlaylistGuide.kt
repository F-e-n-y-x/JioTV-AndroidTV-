package com.fenyx.jtv.data

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.FilterInputStream
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

/**
 * The programme guide of the user's own playlists (#82): the XMLTV file a playlist names in its first
 * line (`url-tvg` / `x-tvg-url`), or an Xtream login's `xmltv.php`, matched by `tvg-id`, then by name.
 *
 * Lazy: nothing is downloaded or parsed until a screen asks for a playlist channel's programmes. The file
 * is kept gzipped for [FILE_MS]; only this playlist's channels, from 2 hours ago to a day ahead, stay in
 * memory, so a country-wide guide (hundreds of MB of XML) is fine on a 1 GB box.
 */
object PlaylistGuide {
    private const val TAG = "PlaylistGuide"
    private const val FILE_PREFIX = "playlist_guide_"
    private const val HOUR = 60 * 60 * 1000L
    private const val FILE_MS = 12 * HOUR
    /** The parsed window slides: read the file again after this. */
    private const val PARSED_MS = 4 * HOUR
    /** After a failed download, wait this long before the next try. */
    private const val FAILED_MS = 30 * 60 * 1000L
    private const val PAST_MS = 2 * HOUR
    private const val AHEAD_MS = 24 * HOUR
    private const val MAX_XML_BYTES = 600L * 1024 * 1024
    private const val MAX_FILES = 3
    internal const val MAX_PROGRAMS = 40_000
    private const val MAX_DESC = 240
    private const val MAX_TITLE = 200
    private const val MAX_LINK = 500
    /** The parser holds a whole text (or tag, comment, CDATA) before handing it over: at most this many bytes of file. */
    private const val MAX_EVENT_BYTES = 64 * 1024L
    private const val MAX_DEPTH = 64

    /** A guide no real provider makes; it is thrown away, not half used. */
    private class TooBig(what: String) : java.io.IOException(what)

    /** Where playlist [playlistId]'s guide is, and how to ask for it. */
    data class Source(val playlistId: String, val urls: List<String>, val userAgent: String, /** Added to every time in it. */ val shiftMs: Long = 0)

    /** How a playlist's guide fits its channels, for Settings. */
    data class Check(val matched: Int, val total: Int, /** A guide file could not be downloaded or read. */ val failed: Boolean)

    /** One playlist channel as the guide sees it. */
    data class Entry(val tvgId: String, val name: String)

    /** Parsed programmes by guide channel id (lower case), and guide ids by channel name ([nameKey]). */
    internal class Parsed(val byId: Map<String, List<EpgProgram>>, val idByName: Map<String, String>) {
        fun of(e: Entry): List<EpgProgram> =
            byId[idKey(e.tvgId)] ?: byId[plainId(e.tvgId)]
                ?: idByName[nameKey(e.name)]?.let { byId[it] } ?: idByName[looseKey(e.name)]?.let { byId[it] } ?: emptyList()

        fun shifted(ms: Long): Parsed = if (ms == 0L) this else
            Parsed(byId.mapValues { (_, l) -> l.map { it.copy(startMs = it.startMs + ms, stopMs = it.stopMs + ms) } }, idByName)
    }

    private class Held(val source: Source, val entries: Set<Entry>, val parsed: Parsed, val until: Long, val complete: Boolean)

    private val held = ConcurrentHashMap<String, Held>()
    private val locks = ConcurrentHashMap<String, Mutex>()

    /** Programmes of playlist channel [channelId], or empty (no guide, not in it, download failed). */
    suspend fun programs(context: Context, channelId: String): List<EpgProgram> {
        val number = channelId.toIntOrNull() ?: return emptyList()
        val entry = CustomPlaylist.guideEntry(number) ?: return emptyList()
        val source = CustomPlaylist.guideSource(number) ?: return emptyList()
        return parsed(context, source).of(entry)
    }

    /** Downloads (when due) and matches playlist [playlistId]'s guide; null when it has none. */
    suspend fun check(context: Context, playlistId: String): Check? {
        val source = CustomPlaylist.guides.value[playlistId] ?: return null
        val entries = CustomPlaylist.guideEntries(playlistId)
        val parsed = parsed(context, source)
        return withContext(Dispatchers.Default) {
            Check(entries.count { parsed.of(it).isNotEmpty() }, entries.size, held[playlistId]?.complete == false)
        }
    }

    /** The next look at playlist [playlistId]'s guide downloads it again; the saved copy stays until that worked. */
    fun expire(context: Context, playlistId: String) {
        held.remove(playlistId)
        context.cacheDir.listFiles { f -> f.name.startsWith("$FILE_PREFIX${playlistId}_") && f.name.endsWith(".gz") }?.forEach { it.setLastModified(0) }
    }

    private suspend fun parsed(context: Context, source: Source): Parsed =
        locks.getOrPut(source.playlistId) { Mutex() }.withLock {
            val entries = CustomPlaylist.guideEntries(source.playlistId)
            val now = System.currentTimeMillis()
            held[source.playlistId]?.takeIf { it.source == source && it.entries == entries && now < it.until }
                ?.let { return@withLock it.parsed }
            withContext(Dispatchers.IO) {
                var complete = true
                val byId = HashMap<String, List<EpgProgram>>()
                val names = HashMap<String, String>()
                source.urls.forEachIndexed { i, url ->
                    val file = File(context.cacheDir, "$FILE_PREFIX${source.playlistId}_$i.xml.gz")
                    if (!fresh(file, url, now) && !download(url, source.userAgent, file)) complete = false
                    if (!file.exists()) return@forEachIndexed
                    val p = read(file, entries, now - source.shiftMs)?.shifted(source.shiftMs)
                    if (p == null) { complete = false; return@forEachIndexed }
                    p.byId.forEach { (id, l) -> byId.putIfAbsent(id, l) }
                    p.idByName.forEach { (n, id) -> names.putIfAbsent(n, id) }
                }
                Log.d(TAG, "Playlist ${source.playlistId}: guide for ${byId.size} channels")
                Parsed(byId, names).also {
                    held[source.playlistId] = Held(source, entries, it, now + if (complete) PARSED_MS else FAILED_MS, complete)
                }
            }
        }

    /** Removes the guides (memory and files) of playlists not in [keep]. */
    fun prune(context: Context, keep: Set<String>) {
        held.keys.filter { it !in keep }.forEach { held.remove(it) }
        context.cacheDir.listFiles { f -> f.name.startsWith(FILE_PREFIX) }
            ?.filter { it.name.removePrefix(FILE_PREFIX).substringBefore('_') !in keep }?.forEach { it.delete() }
    }

    /** [file] is [url]'s guide (its link is kept as a hash beside it) and not older than [FILE_MS]. */
    private fun fresh(file: File, url: String, now: Long): Boolean =
        file.exists() && now - file.lastModified() in 0..FILE_MS && runCatching { tagOf(file).readText() }.getOrNull() == url.hashCode().toString()

    private fun tagOf(file: File) = File(file.parentFile, file.name + ".src")

    /** Saves [url] to [file], gzipped. False when it failed (an older copy of the same link stays). The link is never logged. */
    private fun download(url: String, userAgent: String, file: File): Boolean = try {
        val client = Net.client.newBuilder().callTimeout(3, TimeUnit.MINUTES).readTimeout(30, TimeUnit.SECONDS).build()
        val req = Request.Builder().url(url).header("User-Agent", userAgent.ifEmpty { "Mozilla/5.0" }).build()
        client.newCall(req).execute().use { res ->
            val body = res.body
            if (!res.isSuccessful || body == null) {
                Log.w(TAG, "Guide download: HTTP ${res.code}")
                dropOther(file, url)
                false
            } else {
                file.writeAtomically { out -> GZIPOutputStream(out).use { gz -> plain(body.byteStream()).copyTo(gz) } }
                tagOf(file).writeTextAtomically(url.hashCode().toString())
                true
            }
        }
    } catch (e: Exception) {
        Log.w(TAG, "Guide download failed: ${e.javaClass.simpleName}")
        dropOther(file, url)
        false
    }

    /** A saved guide from another link must not stand in for [url]'s. */
    private fun dropOther(file: File, url: String) {
        if (runCatching { tagOf(file).readText() }.getOrNull() != url.hashCode().toString()) file.delete()
    }

    /**
     * The saved guide's programmes. One that is too big for the box ([TooBig], out of memory) is deleted with
     * its tag, so it can't fail the same way at every start.
     */
    internal fun read(
        file: File, entries: Set<Entry>, now: Long,
        newParser: () -> XmlPullParser = { org.xmlpull.v1.XmlPullParserFactory.newInstance().newPullParser() },
    ): Parsed? = try {
        plain(file.inputStream(), MAX_EVENT_BYTES).use { input ->
            val xpp = newParser()
            xpp.setInput(input, null)
            parse(xpp, entries, now) { input.eventBytes = 0 }
        }
    } catch (e: TooBig) {
        discard(file, e)
    } catch (e: OutOfMemoryError) {
        discard(file, e)
    } catch (e: Exception) {
        Log.w(TAG, "Guide file unreadable: ${e.javaClass.simpleName}")
        null
    }

    private fun discard(file: File, why: Throwable): Parsed? {
        file.delete()
        tagOf(file).delete()
        Log.w(TAG, "Guide thrown away: ${why.javaClass.simpleName}")
        return null
    }

    /** [raw], unzipped when it is gzip (by its first bytes: names and headers lie), at most [MAX_XML_BYTES]. */
    private fun plain(raw: InputStream, maxEvent: Long = Long.MAX_VALUE): Limited {
        val b = raw.buffered()
        b.mark(2)
        val gzip = b.read() == 0x1f && b.read() == 0x8b
        b.reset()
        return Limited(if (gzip) GZIPInputStream(b, 32 * 1024) else b, MAX_XML_BYTES, maxEvent)
    }

    /**
     * Fails once more than [left] bytes were read, or more than [maxEvent] since [eventBytes] was last set
     * to 0 (a "zip bomb" must not fill the box's storage or memory).
     */
    private class Limited(input: InputStream, private var left: Long, private val maxEvent: Long) : FilterInputStream(input) {
        var eventBytes = 0L
        private fun count(n: Int): Int {
            if (n > 0) { left -= n; eventBytes += n }
            if (left < 0) throw TooBig("guide too big")
            if (eventBytes > maxEvent) throw TooBig("one text too long")
            return n
        }
        override fun read(): Int = super.read().also { if (it >= 0) count(1) }
        override fun read(b: ByteArray, off: Int, len: Int): Int = count(super.read(b, off, len))
    }

    /**
     * The programmes of [entries] around [now]. A guide channel is wanted when its id is one of their
     * tvg-ids or a display name is one of their names. A file that breaks off keeps what was read.
     * [beforeNext] runs before each parser step.
     */
    internal fun parse(xpp: XmlPullParser, entries: Set<Entry>, now: Long, beforeNext: () -> Unit = {}): Parsed {
        fun next(): Int {
            if (xpp.depth > MAX_DEPTH) throw TooBig("nested too deep")
            beforeNext()
            return xpp.next()
        }
        val ids = entries.flatMapTo(HashSet()) { e -> listOf(idKey(e.tvgId), plainId(e.tvgId)) }.apply { remove("") }
        val names = entries.flatMapTo(HashSet()) { e -> listOf(nameKey(e.name), looseKey(e.name)) }.apply { remove("") }
        val out = HashMap<String, MutableList<EpgProgram>>()
        val idByName = HashMap<String, String>()
        // Titles and descriptions repeat all day: keep one copy of each.
        val pool = HashMap<String, String>()
        fun shared(s: String) = pool.getOrPut(s) { s }
        var total = 0
        var channel = "" // guide channel id of the open <channel> or wanted <programme>
        var start = 0L
        var stop = 0L
        var title = ""
        var desc = ""
        var icon: String? = null
        var inProgramme = false
        try {
            var ev = xpp.eventType
            while (ev != XmlPullParser.END_DOCUMENT && total < MAX_PROGRAMS) {
                if (ev == XmlPullParser.START_TAG) when (xpp.name) {
                    "channel" -> channel = idKey(xpp.getAttributeValue(null, "id"))
                    "display-name" -> {
                        val name = textOf(MAX_TITLE, xpp, ::next)
                        if (channel.isNotEmpty()) for (n in listOf(nameKey(name), looseKey(name)))
                            if (n in names && idByName.putIfAbsent(n, channel) == null) ids.add(channel)
                    }
                    "programme" -> {
                        channel = idKey(xpp.getAttributeValue(null, "channel"))
                        inProgramme = false
                        if (channel in ids) {
                            start = millis(xpp.getAttributeValue(null, "start"))
                            stop = millis(xpp.getAttributeValue(null, "stop"))
                            inProgramme = start > 0 && start < now + AHEAD_MS && (stop > now - PAST_MS || stop == 0L && start > now - 2 * PAST_MS)
                        }
                        title = ""
                        desc = ""
                        icon = null
                    }
                    "icon" -> if (inProgramme && icon == null) icon = xpp.getAttributeValue(null, "src")?.trim()
                        ?.takeIf { it.length <= MAX_LINK && (it.startsWith("http://", true) || it.startsWith("https://", true)) }
                    // The first of several languages.
                    "title" -> if (inProgramme && title.isEmpty()) title = textOf(MAX_TITLE, xpp, ::next)
                    "desc" -> if (inProgramme && desc.isEmpty()) desc = textOf(MAX_DESC, xpp, ::next)
                } else if (ev == XmlPullParser.END_TAG && xpp.name == "programme" && inProgramme) {
                    inProgramme = false
                    if (title.isNotEmpty()) {
                        out.getOrPut(channel) { ArrayList() }.add(EpgProgram(shared(title), shared(desc), start, stop, poster = icon?.let(::shared)))
                        total++
                    }
                }
                ev = next()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: TooBig) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Guide file broke off: ${e.javaClass.simpleName}")
        }
        return Parsed(out.mapValues { (_, l) -> tidy(l) }, idByName)
    }

    /** Sorted, one programme per start time, and a missing or overlapping end set to the next start. */
    private fun tidy(list: List<EpgProgram>): List<EpgProgram> {
        val l = list.sortedBy { it.startMs }.distinctBy { it.startMs }
        return l.mapIndexedNotNull { i, p ->
            val next = l.getOrNull(i + 1)?.startMs
            when {
                next != null && (p.stopMs <= p.startMs || p.stopMs > next) -> p.copy(stopMs = next)
                p.stopMs <= p.startMs -> null
                else -> p
            }
        }
    }

    /** The text inside the tag [xpp] is on, up to its end tag; at most [max] characters are kept. */
    private fun textOf(max: Int, xpp: XmlPullParser, next: () -> Int): String {
        val sb = StringBuilder()
        var depth = 1
        while (depth > 0) when (next()) {
            XmlPullParser.TEXT -> {
                val t = xpp.text.orEmpty().let { if (sb.isEmpty()) it.trimStart() else it }
                sb.append(t, 0, minOf(t.length, max - sb.length))
            }
            XmlPullParser.START_TAG -> depth++
            XmlPullParser.END_TAG -> depth--
            XmlPullParser.END_DOCUMENT -> depth = 0
        }
        return sb.toString().trim()
    }

    internal fun idKey(id: String?): String = id.orEmpty().trim().lowercase()

    /** "StarPlus.in@SD" (a picture-quality feed, as iptv-org lists write it) is the guide's "StarPlus.in". */
    internal fun plainId(id: String?): String = idKey(id).substringBefore('@')

    private val BRACKETS = Regex("\\([^)]*\\)|\\[[^]]*]")
    private val COUNTRY = Regex("^\\s*\\p{L}{2,3}\\s*[:|]\\s*")
    private val QUALITY = Regex("(?<![\\p{L}\\p{N}])(?:sd|hd|fhd|uhd|4k|hevc|h\\.?26[45]|1080[pi]|720p|576[pi]|480p)(?![\\p{L}\\p{N}])")

    /**
     * The last try at a name: "IN: Star Plus FHD (1080p)" and "Star Plus" are one channel. Marked with "~" so it
     * never meets a [nameKey]; "" when too little is left to tell channels apart.
     */
    internal fun looseKey(name: String): String =
        nameKey(name.lowercase().replace(BRACKETS, " ").replace(COUNTRY, "").replace(QUALITY, " ")).let { if (it.length < 3) "" else "~$it" }

    /** "Star Plus HD" and "STAR-PLUS HD" are one name; letters of any script count. */
    internal fun nameKey(name: String): String = name.lowercase().filter { it.isLetterOrDigit() || Character.getType(it) in MARKS }

    /** Vowel signs of Indian scripts are marks, not letters. */
    private val MARKS = setOf(Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt())

    /**
     * XMLTV time "yyyyMMddHHmm[ss] [+hhmm]" (no offset = UTC) to epoch ms, 0 when it isn't one. By hand:
     * SimpleDateFormat is many times slower, and a big guide has hundreds of thousands of them.
     */
    internal fun millis(s: String?): Long {
        val t = s?.trim() ?: return 0
        val digits = t.takeWhile { it in '0'..'9' }
        if (digits.length < 12) return 0
        fun n(from: Int, len: Int) = digits.substring(from, from + len).toInt()
        val y = n(0, 4); val mo = n(4, 2); val d = n(6, 2)
        if (mo !in 1..12 || d !in 1..31) return 0
        val sec = if (digits.length >= 14) n(12, 2) else 0
        // Days since 1970-01-01 (proleptic Gregorian, years starting in March).
        val yy = if (mo <= 2) y - 1 else y
        val era = Math.floorDiv(yy, 400)
        val yoe = yy - era * 400
        val doy = (153 * (mo + (if (mo > 2) -3 else 9)) + 2) / 5 + d - 1
        val days = era * 146_097L + (yoe * 365 + yoe / 4 - yoe / 100 + doy) - 719_468L
        val z = t.substring(digits.length).trim().replace(":", "")
        val offMin = if (z.length >= 5 && (z[0] == '+' || z[0] == '-') && z.substring(1, 5).all { it in '0'..'9' })
            (z.substring(1, 3).toInt() * 60 + z.substring(3, 5).toInt()) * (if (z[0] == '-') -1 else 1) else 0
        return ((days * 24 + n(8, 2)) * 60 + n(10, 2) - offMin) * 60_000L + sec * 1000L
    }

    private val GUIDE_ATTR = Regex(
        "(?<![\\w-])(?:x-tvg-urls?|urls?-tvg|tvg-urls?|x-epg-url|epg-url|url-epg|epg|xmltv)\\s*[=:]\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"']+))", RegexOption.IGNORE_CASE)

    /** The guide links in a playlist's head (its `#EXTM3U` line, or another before the first channel); several may be listed with commas. */
    internal fun linksOf(header: String): List<String> =
        GUIDE_ATTR.findAll(header).flatMap { m -> m.groupValues.drop(1).firstOrNull { it.isNotEmpty() }.orEmpty().split(Regex(",\\s*(?=https?://)", RegexOption.IGNORE_CASE)) }
            .map { it.trim().trimEnd(',') }
            .filter { it.startsWith("http://", true) || it.startsWith("https://", true) }
            .distinct().take(MAX_FILES).toList()

    /** The user's own links first (the first guide that knows a channel wins), then the playlist's. */
    internal fun linksFor(own: List<String>, fromPlaylist: List<String>): List<String> = (own + fromPlaylist).distinct().take(MAX_FILES)
}
