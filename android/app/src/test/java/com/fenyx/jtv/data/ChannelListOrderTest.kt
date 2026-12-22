package com.fenyx.jtv.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** Playlist channels list in the playlist's own order, after Jio's, not scattered by their hashed ids. */
class ChannelListOrderTest {
    private fun ch(no: Int, source: String = "", dial: Int = 0) =
        Channel(id = "$no", name = "c$no", logoUrl = "", group = "g", streamUrl = "", channelNumber = no, source = source, dialNumber = dial)

    @Test fun jioFirstThenEachPlaylistInItsOwnOrder() {
        val list = listOf(
            ch(1_003_893, "p1", dial = 3), ch(144), ch(1_001_425, "p1", dial = 1), ch(1_051_000, "p2", dial = 1),
            ch(1_004_729, "p1", dial = 2), ch(143),
        )
        assertEquals(
            listOf(143, 144, 1_001_425, 1_004_729, 1_003_893, 1_051_000),
            list.sortedWith(ChannelListOrder).map { it.channelNumber },
        )
    }
}
