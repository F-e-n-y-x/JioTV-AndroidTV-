package com.fenyx.jtv.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FastZapTest {
    private val gb = 1024L * 1024 * 1024

    @Test fun offNeverBuildsThePreloadingPlayer() {
        assertFalse(FastZap.deviceAllows(FastZap.MODE_OFF, lowRam = false, totalMemBytes = 8 * gb))
    }

    @Test fun onBuildsItEvenOnALowRamDevice() {
        assertTrue(FastZap.deviceAllows(FastZap.MODE_ON, lowRam = true, totalMemBytes = 1 * gb))
    }

    @Test fun autoNeedsAboutTwoGigabytesAndNotLowRam() {
        assertTrue(FastZap.deviceAllows(FastZap.MODE_AUTO, lowRam = false, totalMemBytes = 2 * gb))
        assertFalse(FastZap.deviceAllows(FastZap.MODE_AUTO, lowRam = false, totalMemBytes = 1536L * 1024 * 1024))
        assertFalse(FastZap.deviceAllows(FastZap.MODE_AUTO, lowRam = true, totalMemBytes = 4 * gb))
    }

    @Test fun autoSkipsPreloadingOnMeteredNetworksOnDoesNot() {
        assertFalse(FastZap.mayPreloadNow(FastZap.MODE_AUTO, metered = true))
        assertTrue(FastZap.mayPreloadNow(FastZap.MODE_AUTO, metered = false))
        assertTrue(FastZap.mayPreloadNow(FastZap.MODE_ON, metered = true))
        assertFalse(FastZap.mayPreloadNow(FastZap.MODE_OFF, metered = false))
    }

    @Test fun unknownStoredModeIsAuto() {
        assertEquals(FastZap.MODE_AUTO, FastZap.mode(null))
        assertEquals(FastZap.MODE_AUTO, FastZap.mode("bogus"))
        assertEquals(FastZap.MODE_OFF, FastZap.mode("off"))
    }

    @Test fun onlyPlainJioStyleStreamsArePreloaded() {
        fun sd(url: String, lic: String = "", detect: Boolean = false) =
            JioApiClient.StreamData(url, lic, isMpd = url.contains(".mpd"), headers = emptyMap(), licenseHeaders = emptyMap(), detectType = detect)
        assertTrue(FastZap.canPreload(sd("https://jiotvmblive.cdn.jio.com/a/index.mpd?__hdnea__=x", "https://lic")))
        assertTrue(FastZap.canPreload(sd("https://jiotvmblive.cdn.jio.com/a/index.m3u8?__hdnea__=x")))
        assertFalse(FastZap.canPreload(sd("https://x/a.mpd", "jwk:{}")))
        assertFalse(FastZap.canPreload(sd("http://xtream/live/1.ts", detect = true)))
        assertFalse(FastZap.canPreload(sd("https://slivcdn.example/prog.m3u8")))
    }
}
