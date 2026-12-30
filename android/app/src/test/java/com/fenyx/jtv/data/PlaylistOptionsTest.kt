package com.fenyx.jtv.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** One playlist's own options: guide link, guide time, reload time, hidden groups. */
class PlaylistOptionsTest {
    private val p = Playlist(id = "a", name = "A", url = "http://h.example/x.m3u")

    @Test fun optionsSurviveSaving() {
        val q = p.copy(guide = "http://g.example/1.xml\nhttps://g.example/2.xml.gz", guideShiftMin = -330, reloadMin = Playlist.RELOAD_NEVER, hiddenGroups = setOf("News", "A, B|C"))
        assertEquals(q, Playlist.fromJson(JSONObject(q.toJson().toString())))
    }

    @Test fun olderPlaylistsKeepTheDefaults() {
        assertEquals(p, Playlist.fromJson(JSONObject().put("id", "a").put("name", "A").put("url", p.url).put("ids", 2)))
    }

    @Test fun oddStoredValuesFallBack() {
        val q = Playlist.fromJson(p.toJson().put("shift", 99_999).put("reload", 7))!!
        assertEquals(Playlist.MAX_SHIFT_MIN, q.guideShiftMin)
        assertEquals(0, q.reloadMin)
    }

    @Test fun guideLinksWithALoginStayOutOfTheBackup() {
        val q = p.copy(user = "me77", pass = "secret", guide = listOf("http://s.example/xmltv.php?username=u&password=secret", "http://u:secret@s.example/g.xml",
            "http://s.example/g.xml?key=secret2", "http://s.example/me77/secret/g.xml", "http://secret@s.example/g.xml", "http://g.example/1.xml").joinToString("\n"))
        val saved = q.toJson(withPassword = false).toString()
        assertFalse(saved.contains("secret"))
        assertEquals(listOf("http://g.example/1.xml"), Playlist.fromJson(JSONObject(saved))!!.guideLinks)
    }

    @Test fun severalLinksCanBeTyped() {
        assertEquals(listOf("http://a.example/1", "http://b.example/2?x=1,2", "https://c.example/3"),
            Playlist.splitLinks(" http://a.example/1, http://b.example/2?x=1,2\nhttps://c.example/3 http://a.example/1 "))
        assertEquals(emptyList<String>(), Playlist.splitLinks("  "))
    }

    @Test fun aGuideLinkMustBeALink() {
        assertEquals(Playlist.Problem.GUIDE, Playlist.problem(p.copy(guide = "guide.xml")))
        assertNull(Playlist.problem(p.copy(guide = "https://g.example/1.xml")))
        assertNull(Playlist.problem(p))
    }

    @Test fun noNameTakesTheHost() {
        assertEquals("h.example", p.copy(name = " ").named().name)
        assertEquals("A", p.named().name)
        assertEquals(Playlist.Problem.NAME, Playlist.problem(p.copy(name = "", url = "nonsense").named()))
    }

    @Test fun ownGuideComesFirst() {
        assertEquals(listOf("o", "x", "y"), PlaylistGuide.linksFor(listOf("o"), listOf("x", "o", "y", "z")))
    }

    @Test fun reloadTimeOfItsOwn() {
        assertEquals(5L, p.freshMs(5))
        assertEquals(3_600_000L, p.copy(reloadMin = 60).freshMs(5))
        assertFalse(CustomPlaylist.due(Long.MAX_VALUE / 2, p.copy(reloadMin = Playlist.RELOAD_NEVER).freshMs(5)))
    }

    @Test fun aCopyThatFinishedLateIsStillDueNextRound() {
        val h = 3_600_000L
        assertTrue(CustomPlaylist.due(h - 20_000, h)) // downloaded 20 s after the last round began
        assertFalse(CustomPlaylist.due(h / 2, h))
        assertFalse(CustomPlaylist.due(20 * 60_000L, 30 * 60_000L))
    }

    @Test fun accounts() {
        assertEquals(CustomPlaylist.Account(true, 1_800_000_000_000, 1, 2),
            CustomPlaylist.accountOf("""{"user_info":{"auth":1,"status":"Active","exp_date":"1800000000","active_cons":"1","max_connections":"2"}}"""))
        assertEquals(CustomPlaylist.Account(true, 0, -1, -1), CustomPlaylist.accountOf("""{"user_info":{"auth":"1","exp_date":null}}"""))
        assertFalse(CustomPlaylist.accountOf("""{"user_info":{"auth":0}}""")!!.active)
        assertFalse(CustomPlaylist.accountOf("""{"user_info":{"auth":1,"status":"Expired"}}""")!!.active)
        assertNull(CustomPlaylist.accountOf("<html>"))
        assertNull(CustomPlaylist.accountOf("[]"))
    }

    @Test fun shiftedGuide() {
        val g = PlaylistGuide.Parsed(mapOf("a" to listOf(EpgProgram("T", "", 1000, 2000))), emptyMap()).shifted(-500)
        assertEquals(listOf(500L to 1500L), g.byId["a"]!!.map { it.startMs to it.stopMs })
    }
}
