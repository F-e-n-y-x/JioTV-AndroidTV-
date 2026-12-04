package com.fenyx.jtv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomPlaylistTest {
    private val m3u = """
        #EXTM3U
        #EXTINF:-1 tvg-id="144" tvg-name="Zee TV HD" group-title="Entertainment",Zee TV HD
        http://iptv.example:8080/user/pass/101
        #EXTINF:-1 tvg-name="Local News" group-title="News",Local News
        http://iptv.example:8080/user/pass/102.m3u8
        #EXTINF:-1 tvg-name="A Film" group-title="Movies",A Film
        http://iptv.example:8080/movie/user/pass/9.mp4
        #EXTINF:-1 tvg-name="An Episode" group-title="Series",An Episode
        http://iptv.example:8080/series/user/pass/7.mkv
    """.trimIndent()

    private fun channels() = CustomPlaylist.toChannels(ZeeRepository.parseM3u(m3u, raw = true))

    @Test fun ownNumbersNeverTakeAJioChannel() {
        val list = channels()
        assertEquals(listOf("Zee TV HD", "Local News"), list.map { it.name }) // films/series dropped
        list.forEach {
            assertTrue(CustomPlaylist.isCustom(it.channelNumber))
            assertEquals(CustomPlaylist.GROUP, it.group)
            assertEquals("Other", it.language)
        }
        assertFalse(CustomPlaylist.isCustom(144))
        assertFalse(CustomPlaylist.isCustom(3632))
        assertFalse(CustomPlaylist.isCustom(9001)) // bundled third-party fallback ids
    }

    @Test fun numbersAreStableAcrossReorder() {
        val a = channels().associate { it.name to it.channelNumber }
        val b = CustomPlaylist.toChannels(ZeeRepository.parseM3u(m3u, raw = true).reversed()).associate { it.name to it.channelNumber }
        assertEquals(a, b)
    }

    @Test fun downloadKeepsOnlyLiveEntriesWithTheirTags() {
        val text = CustomPlaylist.keepLive(
            (m3u + "\n#EXTINF:-1,Keyed\n#KODIPROP:inputstream.adaptive.license_key=aa:bb\nhttps://cdn.example/k.mpd\nhttp://orphan.example/no-extinf").lineSequence()
        )!!
        val names = ZeeRepository.parseM3u(text, raw = true).map { it.name }
        assertEquals(listOf("Zee TV HD", "Local News", "Keyed"), names)
        assertTrue("license_key=aa:bb" in text)
        assertFalse("/movie/" in text || "/series/" in text || "orphan" in text)
        assertEquals(null, CustomPlaylist.keepLive("#EXTM3U\nnot a playlist".lineSequence()))
    }

    @Test fun clashesGetDistinctNumbers() {
        val one = ZeeRepository.parseM3u(m3u, raw = true).first()
        val list = CustomPlaylist.toChannels(List(50) { one })
        assertEquals(50, list.map { it.channelNumber }.toSet().size)
        assertTrue(list.all { CustomPlaylist.isCustom(it.channelNumber) })
    }
}
