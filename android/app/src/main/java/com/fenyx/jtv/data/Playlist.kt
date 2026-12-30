package com.fenyx.jtv.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * One of the user's own playlists: an M3U link, or an Xtream login (turned into its m3u_plus link).
 * [block] is the playlist's fixed slice of channel numbers (see [CustomPlaylist]); it never changes, so
 * adding or removing another playlist can't move this one's numbers (favourites stay put).
 */
data class Playlist(
    val id: String,
    val name: String,
    val kind: String = M3U,
    /** M3U: the playlist link. */
    val url: String = "",
    /** Xtream: server ("http://host:port"), username, password, stream format ("ts" or "m3u8"). */
    val server: String = "",
    val user: String = "",
    val pass: String = "",
    val format: String = "ts",
    val enabled: Boolean = true,
    val block: Int = 0,
    /** How its channel ids are numbered: 1 = the old 50000-99999 blocks (saved ids not moved yet), [IDS_CURRENT] = now. */
    val ids: Int = IDS_CURRENT,
    /**
     * Sent when the playlist is downloaded, and with its channels that don't name their own (#87);
     * "" = JTV's usual ones. Some providers answer only certain players.
     */
    val userAgent: String = "",
    /** The user's own guide (XMLTV) links for it, one per line; used before the guide the playlist names itself. */
    val guide: String = "",
    /** Minutes added to its guide's times, for a guide made for another time zone. */
    val guideShiftMin: Int = 0,
    /** Minutes between downloads: 0 = Settings → Reload playlists, [RELOAD_NEVER] = only when asked. */
    val reloadMin: Int = 0,
    /** group-titles whose channels are left out of every list. */
    val hiddenGroups: Set<String> = emptySet(),
) {
    val isXtream get() = kind == XTREAM

    val guideLinks: List<String> get() = splitLinks(guide)

    /** How old its saved copy may get, when Settings → Reload playlists says [defaultMs]. */
    fun freshMs(defaultMs: Long): Long = when {
        reloadMin == RELOAD_NEVER -> Long.MAX_VALUE
        reloadMin > 0 -> reloadMin * 60_000L
        else -> defaultMs
    }

    /** The M3U link to download, or "" when something is missing (e.g. a password not re-entered after a restore). */
    fun sourceUrl(): String = if (isXtream) {
        if (server.isBlank() || user.isBlank() || pass.isBlank()) ""
        else "${normalizeServer(server)}/get.php?username=${enc(user)}&password=${enc(pass)}&type=m3u_plus&output=${if (format == "m3u8") "m3u8" else "ts"}"
    } else url.trim()

    /** An Xtream login's own guide (XMLTV), or "" for an M3U link (its first line names one). */
    fun xtreamGuideUrl(): String = if (!isXtream || sourceUrl().isEmpty()) ""
        else "${normalizeServer(server)}/xmltv.php?username=${enc(user)}&password=${enc(pass)}"

    /** First channel number of this playlist's block (see [CustomPlaylist]). */
    val firstNumber get() = CustomPlaylist.FIRST + block * CustomPlaylist.BLOCK

    /** True for a stored channel id from this playlist's number block (or its block in the old 50000-99999 range). */
    fun ownsChannelId(id: String): Boolean = id.toIntOrNull()?.let {
        it in firstNumber until firstNumber + CustomPlaylist.BLOCK ||
            it in CustomPlaylist.LEGACY_FIRST + block * CustomPlaylist.LEGACY_BLOCK until CustomPlaylist.LEGACY_FIRST + (block + 1) * CustomPlaylist.LEGACY_BLOCK
    } == true

    /**
     * An M3U link that is really an Xtream one (`…/get.php?username=…&password=…`) as an Xtream login,
     * so its password is kept as a password (left out of backups, never shown). Else unchanged.
     */
    fun normalized(): Playlist {
        if (isXtream) return this
        val m = XTREAM_LINK.find(url.trim()) ?: return this
        val q = m.groupValues[3].split('&').associate {
            it.substringBefore('=').lowercase() to runCatching { java.net.URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") }.getOrDefault("")
        }
        val u = q["username"].orEmpty()
        val pw = q["password"].orEmpty()
        if (u.isBlank() || pw.isBlank()) return this
        return copy(kind = XTREAM, url = "", server = m.groupValues[1] + m.groupValues[2], user = u, pass = pw,
            format = if (q["output"] == "m3u8" || q["output"] == "hls") "m3u8" else "ts")
    }

    /** Without a name it is called after its host, so nobody has to type one with a remote. */
    fun named(): Playlist = if (name.isNotBlank()) this else copy(name = hostLabel().removePrefix("www.").take(40))

    /** Xtream with no password (after a restore, which leaves passwords out). */
    val needsPassword get() = isXtream && pass.isBlank()

    /** The host shown in Settings: never the link itself (an Xtream link holds the password). */
    fun hostLabel(): String = runCatching {
        java.net.URI(if (isXtream) normalizeServer(server) else url.trim()).host
    }.getOrNull().orEmpty()

    fun toJson(withPassword: Boolean = true): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("kind", kind).put("url", url)
        .put("server", server).put("user", user).put("pass", if (withPassword) pass else "")
        .put("format", format).put("enabled", enabled).put("block", block).put("ids", ids)
        .apply {
            if (userAgent.isNotEmpty()) put("ua", userAgent)
            // A provider's guide link can hold the login too: only a plain link goes into a backup.
            val links = guideLinks.filter { withPassword || isPlain(it) }
            if (links.isNotEmpty()) put("guide", links.joinToString("\n"))
            if (guideShiftMin != 0) put("shift", guideShiftMin)
            if (reloadMin != 0) put("reload", reloadMin)
            if (hiddenGroups.isNotEmpty()) put("hide", JSONArray(hiddenGroups.toList()))
        }

    /** No query, no "user:password@" and nothing of this playlist's login in [link]. A key inside the path can't be told apart. */
    private fun isPlain(link: String): Boolean =
        link.none { it == '?' || it == '@' || it == '#' || it == '%' } && listOf(user, pass).none { it.isNotEmpty() && link.contains(it, ignoreCase = true) }

    companion object {
        const val M3U = "m3u"
        const val XTREAM = "xtream"
        /** 10 playlists, each with its own block of numbers (see [CustomPlaylist]). */
        const val MAX = 10
        /** Channel ids numbered in the 1,000,000+ blocks (beta 38); stored playlists without "ids" are older. */
        const val IDS_CURRENT = 2
        const val RELOAD_NEVER = -1
        /** Choices for one playlist, besides 0 (the same as the others). */
        val RELOAD_CHOICES_MIN = listOf(30, 60, 180, 360, 720, 1440, RELOAD_NEVER)
        const val MAX_SHIFT_MIN = 12 * 60

        /** [s] as separate links: one per line, or with spaces or commas between them. */
        fun splitLinks(s: String): List<String> =
            s.split(Regex("\\s+|,(?=\\s*https?://)", RegexOption.IGNORE_CASE)).map { it.trim().trimEnd(',') }.filter { it.isNotEmpty() }.distinct()

        private val XTREAM_LINK = Regex("^(https?://[^/?#]+)(/[^?#]*?)?/get\\.php\\?(.*)$", RegexOption.IGNORE_CASE)

        fun fromJson(o: JSONObject): Playlist? {
            val id = o.optString("id").takeIf { it.isNotBlank() } ?: return null
            return Playlist(
                id = id,
                name = o.optString("name").ifBlank { "Playlist" },
                kind = if (o.optString("kind") == XTREAM) XTREAM else M3U,
                url = o.optString("url"),
                server = o.optString("server"),
                user = o.optString("user"),
                pass = o.optString("pass"),
                format = if (o.optString("format") == "m3u8") "m3u8" else "ts",
                enabled = o.optBoolean("enabled", true),
                block = o.optInt("block", 0).coerceIn(0, MAX - 1),
                ids = o.optInt("ids", 1),
                userAgent = cleanHeader(o.optString("ua")),
                guide = o.optString("guide"),
                guideShiftMin = o.optInt("shift", 0).coerceIn(-MAX_SHIFT_MIN, MAX_SHIFT_MIN),
                reloadMin = o.optInt("reload", 0).takeIf { it in RELOAD_CHOICES_MIN } ?: 0,
                hiddenGroups = o.optJSONArray("hide")?.let { a -> (0 until a.length()).mapTo(LinkedHashSet()) { a.optString(it) } }.orEmpty(),
            )
        }

        fun listFromJson(s: String?): List<Playlist> = runCatching {
            val a = JSONArray(s ?: return emptyList())
            (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::fromJson) }
        }.getOrDefault(emptyList())

        fun listToJson(list: List<Playlist>, withPasswords: Boolean = true): JSONArray =
            JSONArray().apply { list.forEach { put(it.toJson(withPasswords)) } }

        /** The lowest number block no playlist in [list] uses, or null when all [MAX] are taken. */
        fun freeBlock(list: List<Playlist>): Int? = (0 until MAX).firstOrNull { b -> list.none { it.block == b } }

        /** [s] as an HTTP header value: one line of printable ASCII (OkHttp refuses anything else, #87). */
        fun cleanHeader(s: String): String = s.filter { it in ' '..'~' }.trim().take(300)

        fun newId(): String = java.util.UUID.randomUUID().toString().take(8)

        /** "host:port" or "http://host:port/" → "http://host:port" (no trailing slash). */
        fun normalizeServer(s: String): String {
            val t = s.trim().trimEnd('/')
            return if (t.startsWith("http://", true) || t.startsWith("https://", true)) t else "http://$t"
        }

        /** Null when [p] can be saved, else what is wrong (for the TV dialog and the phone page). */
        fun problem(p: Playlist): Problem? = when {
            p.name.isBlank() -> Problem.NAME
            p.isXtream && (p.server.isBlank() || !validUrl(normalizeServer(p.server))) -> Problem.SERVER
            p.isXtream && (p.user.isBlank() || p.pass.isBlank()) -> Problem.LOGIN
            !p.isXtream && !validUrl(p.url.trim()) -> Problem.LINK
            badGuide(p) -> Problem.GUIDE
            else -> null
        }

        fun badGuide(p: Playlist): Boolean = !p.guideLinks.all(::validUrl)

        private fun validUrl(u: String): Boolean =
            (u.startsWith("http://", true) || u.startsWith("https://", true)) &&
                runCatching { java.net.URI(u).host }.getOrNull().isNullOrBlank().not()

        private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
    }

    enum class Problem { NAME, LINK, SERVER, LOGIN, GUIDE }
}

/**
 * A restored backup's playlists merged into [current]: one already here (same id) keeps this device's
 * copy (and its password); a new one is added in a free number block (its Xtream password is asked again).
 */
fun mergeRestoredPlaylists(current: List<Playlist>, restored: List<Playlist>): List<Playlist> {
    val out = current.toMutableList()
    for (r in restored) {
        if (out.any { it.id == r.id }) continue
        val block = r.block.takeIf { b -> out.none { it.block == b } } ?: Playlist.freeBlock(out) ?: break
        out += r.copy(block = block)
    }
    return out
}

/** [ids] without the ones from playlist [p]'s number block (favourites / recents after removing it). */
fun withoutPlaylist(ids: List<String>, p: Playlist): List<String> = ids.filterNot { p.ownsChannelId(it) }

/** [ids] with every id found in [moved] (old id -> new id) replaced, order kept, duplicates dropped. */
fun migrateIds(ids: List<String>, moved: Map<String, String>): List<String> = ids.map { moved[it] ?: it }.distinct()
