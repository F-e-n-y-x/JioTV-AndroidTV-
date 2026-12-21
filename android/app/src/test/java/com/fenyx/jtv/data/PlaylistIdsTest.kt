package com.fenyx.jtv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.zip.CRC32

/** #40 / #37: big playlists (14,000+ channels) and the move of playlist ids out of 50000-99999. */
class PlaylistIdsTest {
    private val a = Playlist(id = "aaaa", name = "Big", block = 2)

    private fun entry(i: Int) = ZeeChannel(
        id = "t$i", name = "Channel $i", logoUrl = "", group = "G${i % 40}", channelNumber = 0,
        streamUrl = "http://iptv.example/user/pass/$i", language = "Other",
    )

    @Test fun aBigPlaylistKeepsTwentyThousandChannelsWithDistinctNumbersInItsBlock() {
        val list = CustomPlaylist.numbered(a, List(20_500) { entry(it) })
        assertEquals(CustomPlaylist.MAX_CHANNELS, list.size)
        assertEquals(20_000, list.size)
        assertEquals(list.size, list.map { it.channelNumber }.toSet().size)
        val base = CustomPlaylist.FIRST + 2 * CustomPlaylist.BLOCK
        assertTrue(list.all { it.channelNumber in base until base + CustomPlaylist.BLOCK })
        assertTrue(list.all { CustomPlaylist.isCustom(it.channelNumber) && a.ownsChannelId(it.id) })
    }

    @Test fun playlistIdsLiveFarAboveJioAndAboveTheOldRange() {
        assertEquals(1_000_000, CustomPlaylist.FIRST)
        assertTrue(CustomPlaylist.BLOCK >= CustomPlaylist.MAX_CHANNELS * 2)
        assertTrue(CustomPlaylist.FIRST + Playlist.MAX * CustomPlaylist.BLOCK - 1 <= CustomPlaylist.LAST)
        // Old-range ids (stored before the move) still count as playlist ids, never as Jio's.
        assertTrue(CustomPlaylist.isCustom(50_000))
        assertTrue(CustomPlaylist.isCustom("99999"))
        assertTrue(CustomPlaylist.isCustom(1_234_567))
        assertFalse(CustomPlaylist.isCustom(9001))
        assertFalse(CustomPlaylist.isCustom(4_000))
    }

    @Test fun oldIdsMapToTheNewIdOfTheSameChannel() {
        val entries = List(40) { entry(it) }
        val now = CustomPlaylist.numbered(a, entries).associate { it.name to it.id }
        val legacy = CustomPlaylist.legacyIds(a, entries)
        assertEquals(40, legacy.size)
        // The old id was 50000 + block * 5000 + crc % 5000 (first free number on a clash).
        val key = entry(7).name + "|" + entry(7).group + "|" + entry(7).id
        val crc = CRC32().apply { update(key.toByteArray()) }.value
        val oldGuess = (50_000 + 2 * 5_000 + crc % 5_000).toString()
        assertEquals(now["Channel 7"], legacy[oldGuess])
        assertEquals(now.values.toSet(), legacy.values.toSet())
        assertTrue(legacy.keys.all { it.toInt() in 60_000 until 65_000 })
    }

    @Test fun migratingKeepsOrderDropsNothingAndLeavesOtherIdsAlone() {
        val map = mapOf("60001" to "1100001", "60002" to "1100002")
        assertEquals(listOf("144", "1100002", "1100001", "65000"), migrateIds(listOf("144", "60002", "60001", "65000"), map))
        assertEquals(listOf("1100001"), migrateIds(listOf("60001", "1100001"), map)) // no duplicates
    }

    // (org.json is a stub in these JVM tests: fromJson's "ids" default of 1 is checked on a device.)
    @Test fun newPlaylistsNumberTheNewWayAndRemovalCoversBothRanges() {
        assertEquals(Playlist.IDS_CURRENT, a.ids) // a playlist added now numbers the new way
        // Removing a playlist drops its old-range and new-range ids alike.
        assertEquals(listOf("144", "55000"), withoutPlaylist(listOf("144", "60000", "55000", "1100005"), a))
    }
}
