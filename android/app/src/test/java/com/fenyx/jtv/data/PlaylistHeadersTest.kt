package com.fenyx.jtv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** #87: a playlist's own User-Agent, and the ways lists write headers for one channel. */
class PlaylistHeadersTest {
    private fun one(text: String, ua: String = "") =
        ZeeRepository.parseM3u("#EXTM3U\n$text\n", raw = true, defaultUserAgent = ua).single()

    @Test fun playlistUserAgentIsUsedUnlessTheChannelNamesItsOwn() {
        assertEquals("My TV/1", one("#EXTINF:-1,A\nhttps://cdn.example/a.m3u8", ua = "My TV/1").userAgent)
        assertEquals("My TV/1", one("#EXTINF:-1,A\nhttps://x.cdn.jio.com/a.m3u8", ua = "My TV/1").userAgent)
        assertEquals("Own/2", one("#EXTINF:-1,A\n#EXTVLCOPT:http-user-agent=Own/2\nhttps://cdn.example/a.m3u8", ua = "My TV/1").userAgent)
        assertEquals("Own/2", one("#EXTINF:-1,A\nhttps://cdn.example/a.m3u8|User-Agent=Own/2", ua = "My TV/1").userAgent)
    }

    @Test fun headersAsExtinfAttributes() {
        val a = one("#EXTINF:-1 tvg-id=\"x\" http-referrer=\"https://r.example/\" http-user-agent=\"UA one\",A\nhttps://cdn.example/a.m3u8")
        assertEquals("UA one", a.userAgent)
        assertEquals("https://r.example/", a.referer)
        assertEquals("UA two", one("#EXTINF:-1 user-agent=\"UA two\",A\nhttps://cdn.example/a.m3u8").userAgent)
    }

    @Test fun exthttpKeysAnyCaseAndEscapes() {
        val zc = one("#EXTINF:-1,A\n#EXTHTTP:{\"cookie\":\"a=1; b=\\\"q\\\"\",\"user-agent\":\"UA\\/3\",\"referer\":\"https:\\/\\/r.example\\/\"}\nhttps://cdn.example/a.m3u8")
        assertEquals("UA/3", zc.userAgent)
        assertEquals("https://r.example/", zc.referer)
        assertEquals("a=1; b=\"q\"", zc.cookie)
    }

    @Test fun kodiStreamHeadersAndDrmLegacy() {
        val zc = one("#EXTINF:-1,A\n#KODIPROP:inputstream.adaptive.stream_headers=User-Agent=Kodi%20UA&Cookie=k%3Dv\n" +
            "#KODIPROP:inputstream.adaptive.drm_legacy=org.w3.clearkey|https://keys.example/ck|User-Agent=K\nhttps://cdn.example/a.mpd")
        assertEquals("Kodi UA", zc.userAgent)
        assertEquals("k=v", zc.cookie)
        assertEquals("org.w3.clearkey", zc.licenseType)
        assertEquals(CustomPlaylist.CLEARKEY_URL + "https://keys.example/ck", CustomPlaylist.license(zc))
        assertEquals(mapOf("User-Agent" to "K"), CustomPlaylist.licenseHeaders(zc.licenseKey))
    }

    @Test fun cookieKeepsEverythingAndTheLinkGetsOnlyTheToken() {
        val zc = one("#EXTINF:-1,A\n#EXTHTTP:{\"cookie\":\"__hdnea__=st=1~exp=2~hmac=ab; other=x\"}\nhttps://cdn.example/a.mpd")
        assertEquals("https://cdn.example/a.mpd?__hdnea__=st=1~exp=2~hmac=ab", zc.streamUrl)
        assertEquals("__hdnea__=st=1~exp=2~hmac=ab; other=x", CustomPlaylist.streamHeaders(zc)["Cookie"])
        // The link has the token, the cookie is something else: both are sent.
        val both = one("#EXTINF:-1,A\nhttps://cdn.example/a.mpd?__hdnea__=T&x=1|Cookie=s=1")
        assertEquals("s=1; __hdnea__=T", CustomPlaylist.streamHeaders(both)["Cookie"])
        // No cookie of its own: the player takes the link's token, as before.
        assertFalse("Cookie" in CustomPlaylist.streamHeaders(one("#EXTINF:-1,A\nhttps://cdn.example/a.mpd?__hdnea__=T")))
    }

    @Test fun headerValuesNeverBreakTheRequest() {
        assertEquals("UA 1", CustomPlaylist.streamHeaders(one("#EXTINF:-1,A\n#EXTVLCOPT:http-user-agent=UA\u200b 1é\nhttps://cdn.example/a.m3u8"))["User-Agent"])
        assertEquals("a b", Playlist.cleanHeader(" a\n b\u00e9 "))
    }

    @Test fun jioLinkInOwnPlaylistGetsNoExtraHeaders() {
        fun m3u(extra: String) = "#EXTM3U\n#EXTINF:-1,History\n${extra}https://jiotvmblive.cdn.jio.com/bpk-tv/History_HD_MOB/WDVLive/index.mpd?__hdnea__=st=1~exp=2~acl=/*~hmac=ab"
        val plain = CustomPlaylist.streamHeaders(ZeeRepository.parseM3u(m3u(""), raw = true).single())
        org.junit.Assert.assertNull(plain["Referer"])
        org.junit.Assert.assertNull(plain["Origin"])
        val asked = CustomPlaylist.streamHeaders(ZeeRepository.parseM3u(m3u("#EXTVLCOPT:http-referrer=https://a.example/\n"), raw = true).single())
        org.junit.Assert.assertEquals("https://a.example/", asked["Referer"])
    }

    @Test fun streamTypeFromTheEntry() {
        fun kind(link: String, type: String = ""): Int? {
            val tag = if (type.isEmpty()) "" else "#KODIPROP:inputstream.adaptive.manifest_type=$type\n"
            return CustomPlaylist.linkKind(ZeeRepository.parseM3u("#EXTM3U\n#EXTINF:-1,A\n$tag$link", raw = true).single())
        }
        org.junit.Assert.assertEquals(0, kind("https://a.example/x.m3u8"))
        org.junit.Assert.assertEquals(0, kind("https://a.example/play", "hls"))
        org.junit.Assert.assertEquals(1, kind("https://a.example/play", "dash"))
        org.junit.Assert.assertEquals(1, kind("https://a.example/a.isml/.mpd"))
        org.junit.Assert.assertEquals(3, kind("https://a.example/play", "ism"))
        for (u in listOf("https://a.example/a.ism/Manifest", "https://a.example/a.isml", "rtsp://a.example/live", "http://a.example/1.ts")) org.junit.Assert.assertEquals(u, 2, kind(u))
        org.junit.Assert.assertNull(kind("https://a.example/play"))
        org.junit.Assert.assertTrue(CustomPlaylist.keepLive(sequenceOf("#EXTM3U", "#EXTINF:-1,A", "rtsp://a.example/live"))!!.contains("rtsp://"))
        org.junit.Assert.assertTrue("only in own playlists", ZeeRepository.parseM3u("#EXTM3U\n#EXTINF:-1,A\nrtsp://a.example/live").isEmpty())
    }
}
