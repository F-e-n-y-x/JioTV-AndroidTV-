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

    /** A server that accepts requests and never answers. */
    @Test
    fun `an unanswered partner request is dropped after 7 s, not 15`() {
        java.net.ServerSocket(0, 5, java.net.InetAddress.getLoopbackAddress()).use { server ->
            val request = okhttp3.Request.Builder().url("http://127.0.0.1:${server.localPort}/bpk-tv/9XM/HLSPartner/a.ts").build()
            val start = System.nanoTime()
            val error = runCatching { com.fenyx.jtv.data.Net.client.newCall(request).execute().close() }.exceptionOrNull()
            val tookMs = (System.nanoTime() - start) / 1_000_000
            org.junit.Assert.assertTrue("$error", error is java.net.SocketTimeoutException)
            org.junit.Assert.assertTrue("$tookMs ms", tookMs in 6_500..10_000)
        }
    }

    @Test
    fun aPartnerChannelsSlowStartIsNotARewind() {
        // Seen on 9X Jalwa: 47 s behind just after it opened. Under 8 s behind shows as live.
        assertEquals(5_000L, behindLiveMs(47_000, PARTNER_LIVE_OFFSET_MS))
        // One press of Left (10 s) still shows as behind.
        assertEquals(10_000L, behindLiveMs(52_000, PARTNER_LIVE_OFFSET_MS))
        assertEquals(11_000L, behindLiveMs(31_000, LIVE_OFFSET_MS))
        assertEquals(0L, behindLiveMs(18_000, LIVE_OFFSET_MS))
    }
}
