package com.fenyx.jtv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #40 / #37: DRM entries from users' playlists (Kodi / VLC tags) must reach the player intact. */
class PlaylistDrmTest {
    private val kid = "c2c048e439d65316beeda6ef64d5d0f8"
    private val key = "e2fdc132cbdee65501b845ce414fce39"

    private fun one(text: String) = ZeeRepository.parseM3u("#EXTM3U\n$text\n", raw = true).single()

    @Test fun tagsBeforeExtinfAreKeptForThatEntry() {
        val text = CustomPlaylist.keepLive("""
            #EXTM3U
            #KODIPROP:inputstream.adaptive.license_type=clearkey
            #KODIPROP:inputstream.adaptive.license_key=$kid:$key
            #EXTINF:-1 group-title="Sports",Before
            https://cdn.example/before.mpd
            #EXTINF:-1,After
            #KODIPROP:inputstream.adaptive.license_key=$kid:$key
            https://cdn.example/after.mpd
        """.trimIndent().lineSequence())!!
        val list = ZeeRepository.parseM3u(text, raw = true)
        assertEquals(listOf("Before", "After"), list.map { it.name })
        assertEquals("$kid:$key", list[0].licenseKey)
        assertEquals("clearkey", list[0].licenseType)
        assertEquals("$kid:$key", list[1].licenseKey)
    }

    @Test fun tagsOfAnEntryWithoutALinkDoNotLeakIntoTheNextOne() {
        val text = CustomPlaylist.keepLive("""
            #EXTM3U
            #EXTINF:-1,Broken
            #KODIPROP:inputstream.adaptive.license_key=$kid:$key
            #EXTINF:-1,Clear
            https://cdn.example/clear.m3u8
        """.trimIndent().lineSequence())!!
        assertFalse("license_key" in text)
        val list = ZeeRepository.parseM3u(text, raw = true)
        assertEquals(listOf("Clear"), list.map { it.name })
        assertEquals("", list[0].licenseKey)
    }

    @Test fun kodiHeaderSuffixIsCaseInsensitiveAndDecoded() {
        val zc = one("#EXTINF:-1,A\nhttps://cdn.example/a.m3u8|User-Agent=My%20Player%2F1.0&Referer=https%3A%2F%2Fsite.example%2F&ORIGIN=https://site.example&Cookie=a%3Db")
        assertEquals("https://cdn.example/a.m3u8", zc.streamUrl)
        assertEquals("My Player/1.0", zc.userAgent)
        assertEquals("https://site.example/", zc.referer)
        assertEquals("https://site.example", zc.origin)
        assertEquals("a=b", zc.cookie)
    }

    @Test fun vlcRefererWithOneROrAnOriginOptionIsRead() {
        val zc = one("#EXTINF:-1,A\n#EXTVLCOPT:http-referer=https://r.example/\n#EXTVLCOPT:http-origin=https://o.example\nhttps://cdn.example/a.m3u8")
        assertEquals("https://r.example/", zc.referer)
        assertEquals("https://o.example", zc.origin)
    }

    @Test fun clearKeyIdsAndKeysAreNormalised() {
        val dashed = "c2c048e4-39d6-5316-beed-a6ef64d5d0f8"
        val b64 = "4v3BMsve5lUBuEXOQU/OOQ=="   // the same 16 bytes as [key]
        val b64url = "4v3BMsve5lUBuEXOQU_OOQ"
        val want = listOf(kid to key)
        assertEquals(want, ZeeRepository.validClearKeyPairs("$dashed:$key"))
        assertEquals(want, ZeeRepository.validClearKeyPairs("$kid:$b64"))
        assertEquals(want, ZeeRepository.validClearKeyPairs("${kid.uppercase()}:$b64url"))
        // Still refuses what isn't 16 bytes.
        assertEquals(emptyList<Pair<String, String>>(), ZeeRepository.validClearKeyPairs("abc:def,$kid:4v3BMsve5lUB"))
    }

    @Test fun clearKeyLicenseServerIsNotSentToWidevine() {
        val zc = one("#EXTINF:-1,A\n#KODIPROP:inputstream.adaptive.license_type=org.w3.clearkey\n" +
            "#KODIPROP:inputstream.adaptive.license_key=https://keys.example/ck?id=1|User-Agent=X\nhttps://cdn.example/a.mpd")
        val lic = CustomPlaylist.license(zc)
        assertTrue(lic, lic.startsWith(CustomPlaylist.CLEARKEY_URL))
        assertEquals("https://keys.example/ck?id=1", lic.removePrefix(CustomPlaylist.CLEARKEY_URL))
        // Widevine (or no type) keeps the link for the player's Widevine path.
        val wv = one("#EXTINF:-1,B\n#KODIPROP:inputstream.adaptive.license_type=com.widevine.alpha\n" +
            "#KODIPROP:inputstream.adaptive.license_key=https://lic.example/wv|User-Agent=X\nhttps://cdn.example/b.mpd")
        assertEquals("https://lic.example/wv", CustomPlaylist.license(wv))
    }

    @Test fun licenseLinkHeadersAreKept() {
        assertEquals(
            mapOf("User-Agent" to "Kodi Player", "Referer" to "https://r.example/"),
            CustomPlaylist.licenseHeaders("https://lic.example/wv|User-Agent=Kodi%20Player&referer=https://r.example/|R{SSM}|"),
        )
        assertEquals(emptyMap<String, String>(), CustomPlaylist.licenseHeaders("https://lic.example/wv"))
        assertEquals(emptyMap<String, String>(), CustomPlaylist.licenseHeaders("$kid:$key"))
    }

    @Test fun clearKeyJsonMapAcceptsOtherKeyForms() {
        val zc = one("#EXTINF:-1,A\n#KODIPROP:inputstream.adaptive.license_type=clearkey\n" +
            "#KODIPROP:inputstream.adaptive.license_key={\"c2c048e4-39d6-5316-beed-a6ef64d5d0f8\":\"4v3BMsve5lUBuEXOQU/OOQ==\"}\nhttps://cdn.example/a.mpd")
        // clearKeyToJwkJson needs android.util.Base64 (a stub here), so check the pairs it is given.
        assertEquals("$kid:$key", CustomPlaylist.clearKeyPairsOf(zc.licenseKey))
    }
}
