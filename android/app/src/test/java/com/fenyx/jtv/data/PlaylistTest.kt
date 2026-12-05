package com.fenyx.jtv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistTest {
    @Test fun xtreamBecomesItsM3uLink() {
        val p = Playlist(id = "x", name = "X", kind = Playlist.XTREAM, server = "iptv.example:8080/", user = "me", pass = "p&ss word")
        assertEquals("http://iptv.example:8080/get.php?username=me&password=p%26ss+word&type=m3u_plus&output=ts", p.sourceUrl())
        assertEquals("iptv.example", p.hostLabel())
        assertEquals("", p.copy(pass = "").sourceUrl())
        assertTrue(p.copy(pass = "").needsPassword)
    }

    @Test fun xtreamLinkPastedAsM3uBecomesAnXtreamLogin() {
        val p = Playlist(id = "m", name = "M", url = "http://iptv.example:8080/get.php?username=me&password=p%26ss&type=m3u_plus&output=m3u8").normalized()
        assertEquals(Playlist.XTREAM, p.kind)
        assertEquals("http://iptv.example:8080", p.server)
        assertEquals("me", p.user)
        assertEquals("p&ss", p.pass)
        assertEquals("m3u8", p.format)
        assertEquals("", p.url) // so a backup (no passwords) can't carry it
        val plain = Playlist(id = "n", name = "N", url = "https://example.com/list.m3u")
        assertEquals(plain, plain.normalized())
        assertEquals("http://h.example/xc", Playlist(id = "o", name = "O", url = "http://h.example/xc/get.php?username=a&password=b").normalized().server)
    }

    @Test fun removingAPlaylistDropsOnlyItsIds() {
        val p = Playlist(id = "a", name = "A", block = 1) // 55000..59999
        assertEquals(listOf("144", "50001", "60000"), withoutPlaylist(listOf("144", "55000", "50001", "59999", "60000"), p))
    }

    @Test fun problemsAreFound() {
        val ok = Playlist(id = "m", name = "M", url = "https://example.com/list.m3u")
        assertNull(Playlist.problem(ok))
        assertEquals(Playlist.Problem.NAME, Playlist.problem(ok.copy(name = " ")))
        assertEquals(Playlist.Problem.LINK, Playlist.problem(ok.copy(url = "example.com/list.m3u")))
        val x = Playlist(id = "x", name = "X", kind = Playlist.XTREAM, server = "http://s.example:80", user = "u", pass = "p")
        assertNull(Playlist.problem(x))
        assertEquals(Playlist.Problem.LOGIN, Playlist.problem(x.copy(pass = "")))
        assertEquals(Playlist.Problem.SERVER, Playlist.problem(x.copy(server = "")))
    }

    @Test fun blocksAreReusedAndRestoreKeepsLocalCopies() {
        val a = Playlist(id = "a", name = "A", block = 0)
        val c = Playlist(id = "c", name = "C", block = 2)
        assertEquals(1, Playlist.freeBlock(listOf(a, c)))
        assertNull(Playlist.freeBlock(List(Playlist.MAX) { Playlist(id = "$it", name = "$it", block = it) }))

        val local = a.copy(kind = Playlist.XTREAM, server = "http://s", user = "u", pass = "secret")
        val restored = listOf(local.copy(pass = ""), Playlist(id = "b", name = "B", block = 0))
        val merged = mergeRestoredPlaylists(listOf(local), restored)
        assertEquals("secret", merged.first { it.id == "a" }.pass) // this device's copy wins
        assertEquals(1, merged.first { it.id == "b" }.block)       // block 0 taken: next free one
    }
}
