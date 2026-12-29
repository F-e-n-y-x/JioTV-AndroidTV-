package com.fenyx.jtv.player

import org.junit.Assert.assertEquals
import org.junit.Test

class LiveOffsetTest {
    @Test
    fun `slow partner channels play further behind live`() {
        assertEquals(PARTNER_LIVE_OFFSET_MS, liveOffsetMs("https://jiotvbpkmob.cdn.jio.com/bpk-tv/9XJalwa/HLSPartner/index.m3u8?__hdnea__=x"))
        assertEquals(PARTNER_LIVE_OFFSET_MS, liveOffsetMs("https://jiotvbpkmob.cdn.jio.com/bpk-tv/b4u_movies/hlspartner/index.m3u8"))
    }

    @Test
    fun `every other channel keeps its distance`() {
        assertEquals(LIVE_OFFSET_MS, liveOffsetMs("https://jiotvbpkmob.cdn.jio.com/bpk-tv/ColorsHD_MOB/Fallback/index.m3u8"))
        assertEquals(LIVE_OFFSET_MS, liveOffsetMs("https://example.com/live.m3u8?from=/HLSPartner/"))
        assertEquals(LIVE_OFFSET_MS, liveOffsetMs(""))
    }
}
