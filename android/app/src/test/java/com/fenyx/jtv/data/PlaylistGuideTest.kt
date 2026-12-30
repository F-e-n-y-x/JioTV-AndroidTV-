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

    @Test fun findsTheGuideHoweverTheListWritesIt() {
        val g = "https://a.example/g.xml"
        for (head in listOf("url-tvg='$g'", "x-tvg-url=$g", "epg-url=\"$g\"", "x-tvg-urls=\"$g\"", "tvg-url = \"$g\" cache=500", "url-tvg=\"\" x-tvg-url=\"$g\""))
            assertEquals(head, listOf(g), PlaylistGuide.linksOf("#EXTM3U $head"))
        for (none in listOf("url-tvg=\"\"", "tvg-shift=2", "my-epg-urlx=\"$g\"")) assertTrue(none, PlaylistGuide.linksOf("#EXTM3U $none").isEmpty())
        // On a line of its own, below the first.
        val saved = CustomPlaylist.keepLive(sequenceOf("#EXTM3U", "#EXTM3U url-tvg=\"$g\"", "#EXTINF:-1,A", "https://cdn.example/a.m3u8"))!!
        assertEquals(listOf(g), PlaylistGuide.linksOf(saved.substringBefore('\n')))
        val below = CustomPlaylist.keepLive(sequenceOf("#EXTM3U", "# epg: $g", "#EXTINF:-1,A", "https://cdn.example/a.m3u8"))!!
        assertEquals(listOf(g), PlaylistGuide.linksOf(below.substringBefore('\n')))
    }

    @Test fun matchesNamesWithCountryAndQuality() {
        val xml = "<tv><channel id=\"SP.in\"><display-name>Star Plus</display-name></channel><channel id=\"s1\"><display-name>Star Sports 1</display-name></channel>" +
            "<channel id=\"s2\"><display-name>Star Sports 2 HD</display-name></channel>" +
            prog("SP.in", now, now + h, "P") + prog("s1", now, now + h, "One") + prog("s2", now, now + h, "Two") + "</tv>"
        val plus = e("", "IN: Star Plus FHD (1080p)"); val feed = e("sp.in@SD", "Whatever"); val one = e("", "Star Sports 1 HD"); val two = e("", "Star Sports 2"); val no = e("", "Star Sports 3 HD")
        val g = parse(xml, plus, feed, one, two, no)
        assertEquals(listOf("P", "P", "One", "Two"), listOf(plus, feed, one, two).map { g.of(it).single().title })
        assertTrue(g.of(no).isEmpty())
        assertEquals("", PlaylistGuide.looseKey("HD"))
    }

    @Test fun showPicturesComeFromTheGuide() {
        val c = e("a", "A")
        val g = parse("<tv><programme start=\"${t(now)}\" stop=\"${t(now + h)}\" channel=\"a\"><title>x</title><icon src=\"https://p.example/x.jpg\"/></programme>" +
            "<programme start=\"${t(now + h)}\" stop=\"${t(now + 2 * h)}\" channel=\"a\"><title>y</title><icon src=\"file:///x\"/></programme></tv>", c)
        assertEquals(listOf("https://p.example/x.jpg", null), g.of(c).map { it.posterUrl })
    }

    @Test fun xtreamHasItsOwnGuide() {
        val p = Playlist("x", "X", kind = Playlist.XTREAM, server = "iptv.example:80", user = "me", pass = "p&s")
        assertEquals("http://iptv.example:80/xmltv.php?username=me&password=p%26s", p.xtreamGuideUrl())
        assertEquals("", p.copy(pass = "").xtreamGuideUrl())
    }

    // ── Hostile and huge files (gzipped on disk, as JTV keeps them) ──

    private class Saved(val file: java.io.File, val tag: java.io.File)

    private fun saved(write: (java.io.Writer) -> Unit): Saved {
        val dir = java.nio.file.Files.createTempDirectory("guide").toFile().apply { deleteOnExit() }
        val f = java.io.File(dir, "g.xml.gz")
        java.util.zip.GZIPOutputStream(f.outputStream()).bufferedWriter().use(write)
        return Saved(f, java.io.File(dir, "g.xml.gz.src").apply { writeText("1") })
    }

    private fun Saved.read(vararg e: PlaylistGuide.Entry) =
        try { PlaylistGuide.read(file, e.toSet(), now) { KXmlParser() } } finally { file.parentFile.walk().forEach { it.deleteOnExit() } }

    private fun assertThrownAway(write: (java.io.Writer) -> Unit) {
        val s = saved { w -> w.write("<tv>" + prog("a", now, now + h, "one")); write(w); w.write("</tv>") }
        org.junit.Assert.assertNull(s.read(e("a", "A")))
        org.junit.Assert.assertFalse(s.file.exists())
        org.junit.Assert.assertFalse(s.tag.exists())
    }

    private val open = "<programme start=\"20261228120000\" stop=\"20261228130000\" channel=\"a\">"
    /** 400 MB, more than the test JVM's heap can hold as text. */
    private fun java.io.Writer.flood(chunk: String = "x".repeat(4096)) = repeat(400 * 1024 * 1024 / chunk.length) { write(chunk) }

    @Test fun hugeDescriptionIsThrownAway() = assertThrownAway { it.write("$open<title>t</title><desc>"); it.flood(); it.write("</desc></programme>") }

    @Test fun hugeTitleIsThrownAway() = assertThrownAway { it.write("$open<title>"); it.flood(); it.write("</title></programme>") }

    @Test fun hugeCdataWithTagsInsideIsThrownAway() =
        assertThrownAway { it.write("$open<desc><![CDATA["); it.flood("<b>x</b>".repeat(512)); it.write("]]></desc></programme>") }

    @Test fun endlessNestingIsThrownAway() = assertThrownAway { w -> repeat(100_000) { w.write("<a>") } }

    @Test fun longTextsAreCutNotRefused() {
        val s = saved { it.write("<tv>$open<title> ${"t".repeat(5_000)}</title><desc>${"d".repeat(20_000)}</desc></programme></tv>") }
        val p = s.read(e("a", "A"))!!.byId.getValue("a").single()
        assertEquals(200, p.title.length)
        assertEquals(240, p.description.length)
        assertTrue(s.file.exists())
    }

    @Test fun aCountrySizedGuideStillLoads() {
        val times = (-4..330).map { t(now + it * h / 2) }
        val s = saved { w ->
            w.write("<tv>")
            for (c in 0 until 800) for (i in 0 until times.size - 1)
                w.write("<programme start=\"${times[i]}\" stop=\"${times[i + 1]}\" channel=\"c$c\"><title>Show $i</title><desc>${"About this show. ".repeat(6)}</desc></programme>\n")
            w.write("</tv>")
        }
        val g = s.read(e("c0", "First"), e("c799", "Last"))!!
        assertEquals(setOf("c0", "c799"), g.byId.keys)
        assertEquals(g.byId["c0"]!!.size, g.byId["c799"]!!.size)
        assertTrue(g.byId["c0"]!!.size in 48..56)
        assertTrue(s.file.exists())
    }
}
