package com.fenyx.jtv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.kxml2.io.KXmlParser
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** #82: the guide of the user's own playlists. */
class PlaylistGuideTest {
    private val now = OffsetDateTime.of(2026, 12, 28, 12, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli()
    private val h = 3_600_000L

    private fun t(ms: Long) = DateTimeFormatter.ofPattern("yyyyMMddHHmmss Z")
        .format(OffsetDateTime.ofInstant(java.time.Instant.ofEpochMilli(ms), ZoneOffset.ofHoursMinutes(5, 30)))

    private fun prog(ch: String, from: Long, to: Long, title: String) =
        "<programme start=\"${t(from)}\" stop=\"${t(to)}\" channel=\"$ch\"><title>$title</title><desc>d</desc></programme>"

    private fun parse(xml: String, vararg e: PlaylistGuide.Entry) =
        PlaylistGuide.parse(KXmlParser().apply { setInput(xml.reader()) }, e.toSet(), now)

    private fun e(id: String, name: String) = PlaylistGuide.Entry(id, name)

    @Test fun matchesByTvgIdThenByName() {
        val xml = "<tv><channel id=\"Star.in\"><display-name>Star</display-name></channel>" +
            "<channel id=\"x9\"><display-name>9</display-name><display-name lang=\"en\">SAB-TV hd</display-name></channel>" +
            prog("Star.in", now, now + h, "A &amp; B") + prog("x9", now, now + h, "S") + prog("other", now, now + h, "no") + "</tv>"
        val star = e("star.IN", "Anything"); val sab = e("wrong", "SAB TV HD"); val none = e("", "Nope")
        val g = parse(xml, star, sab, none)
        assertEquals(listOf("A & B"), g.of(star).map { it.title })
        assertEquals("d", g.of(star).single().description)
        assertEquals(listOf("S"), g.of(sab).map { it.title })
        assertTrue(g.of(none).isEmpty())
        assertEquals(setOf("star.in", "x9"), g.byId.keys)
    }

    @Test fun keepsOnlyTheHoursThatAreShown() {
        val c = e("a", "A")
        val g = parse("<tv>" + prog("a", now - 9 * h, now - 8 * h, "old") + prog("a", now + h, now + 2 * h, "next") +
            prog("a", now - h, now + h, "on") + prog("a", now + 50 * h, now + 51 * h, "far") + "</tv>", c)
        assertEquals(listOf("on", "next"), g.of(c).map { it.title })
    }

    @Test fun missingAndOverlappingEndsAreClosed() {
        val c = e("a", "A")
        val g = parse("<tv><programme start=\"${t(now)}\" channel=\"a\"><title>open</title></programme>" +
            prog("a", now + h, now + 3 * h, "long") + prog("a", now + 2 * h, now + 4 * h, "last") + "</tv>", c)
        assertEquals(listOf(now + h, now + 2 * h, now + 4 * h), g.of(c).map { it.stopMs })
    }

    @Test fun aFileThatBreaksOffKeepsWhatWasRead() {
        val c = e("a", "A")
        assertEquals(1, parse("<tv>" + prog("a", now, now + h, "one") + "<programme start=\"2026", c).of(c).size)
    }

    @Test fun times() {
        val want = OffsetDateTime.of(2026, 7, 11, 18, 30, 15, 0, ZoneOffset.ofHoursMinutes(5, 30)).toInstant().toEpochMilli()
        assertEquals(want, PlaylistGuide.millis("20260711183015 +0530"))
        assertEquals(want, PlaylistGuide.millis("20260711130015"))
        assertEquals(want, PlaylistGuide.millis("20260711080015 -05:00"))
        assertEquals(want - 15_000, PlaylistGuide.millis("202607111830 +0530"))
        assertEquals(OffsetDateTime.of(2028, 2, 29, 0, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli(), PlaylistGuide.millis("20280229000000 +0000"))
        for (bad in listOf(null, "", "tomorrow", "20261328000000")) assertEquals(0L, PlaylistGuide.millis(bad))
    }

    @Test fun indianScriptNamesKeepTheirVowelSigns() {
        assertTrue(PlaylistGuide.nameKey("ज़ी टीवी") != PlaylistGuide.nameKey("ज़ी टीवा"))
        assertEquals(PlaylistGuide.nameKey("Star Plus HD"), PlaylistGuide.nameKey("STAR-PLUS (HD)"))
    }

    @Test fun guideLinkSurvivesTheSavedCopy() {
        assertEquals(listOf("https://a.example/g.xml.gz"), PlaylistGuide.linksOf("#EXTM3U url-tvg=\"https://a.example/g.xml.gz\" tvg-shift=0"))
        val saved = CustomPlaylist.keepLive(sequenceOf("\uFEFF#EXTM3U x-tvg-url=\"https://a.example/1.xml?a=1,2,https://b.example/2.xml\"",
            "#EXTINF:-1 tvg-id=\"a\",A", "https://cdn.example/a.m3u8"))!!
        assertEquals(listOf("https://a.example/1.xml?a=1,2", "https://b.example/2.xml"), PlaylistGuide.linksOf(saved.substringBefore('\n')))
        assertEquals("a", CustomPlaylist.numbered(Playlist("p", "P"), ZeeRepository.parseM3u(saved, raw = true)).single().tvgId)
        assertTrue(PlaylistGuide.linksOf("#EXTM3U").isEmpty())
    }

    @Test fun xtreamHasItsOwnGuide() {
        val p = Playlist("x", "X", kind = Playlist.XTREAM, server = "iptv.example:80", user = "me", pass = "p&s")
        assertEquals("http://iptv.example:80/xmltv.php?username=me&password=p%26s", p.xtreamGuideUrl())
        assertEquals("", p.copy(pass = "").xtreamGuideUrl())
    }
}
