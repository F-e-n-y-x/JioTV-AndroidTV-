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
) {
    val isXtream get() = kind == XTREAM

    /** The M3U link to download, or "" when something is missing (e.g. a password not re-entered after a restore). */
    fun sourceUrl(): String = if (isXtream) {
        if (server.isBlank() || user.isBlank() || pass.isBlank()) ""
        else "${normalizeServer(server)}/get.php?username=${enc(user)}&password=${enc(pass)}&type=m3u_plus&output=${if (format == "m3u8") "m3u8" else "ts"}"
    } else url.trim()

    /** Xtream with no password (after a restore, which leaves passwords out). */
    val needsPassword get() = isXtream && pass.isBlank()

    /** The host shown in Settings: never the link itself (an Xtream link holds the password). */
    fun hostLabel(): String = runCatching {
        java.net.URI(if (isXtream) normalizeServer(server) else url.trim()).host
    }.getOrNull().orEmpty()

    fun toJson(withPassword: Boolean = true): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("kind", kind).put("url", url)
        .put("server", server).put("user", user).put("pass", if (withPassword) pass else "")
        .put("format", format).put("enabled", enabled).put("block", block)

    companion object {
        const val M3U = "m3u"
        const val XTREAM = "xtream"
        /** 10 playlists x 5,000 numbers fill 50000-99999 (see [CustomPlaylist]). */
        const val MAX = 10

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
            else -> null
        }

        private fun validUrl(u: String): Boolean =
            (u.startsWith("http://", true) || u.startsWith("https://", true)) &&
                runCatching { java.net.URI(u).host }.getOrNull().isNullOrBlank().not()

        private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8")
    }

    enum class Problem { NAME, LINK, SERVER, LOGIN }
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
