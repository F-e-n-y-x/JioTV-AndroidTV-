package com.fenyx.jtv.ui.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OttTimeshiftTest {

    @Test
    fun ottMode_disablesLiveIndicatorsAndScheduleState() {
        val ts = Timeshift().apply {
            ott = true
            replay = true // even if replay were toggled, ott must suppress live/Go-Live indicators
            positionMs = 3_599_000L
        }

        assertFalse(ts.hasLiveButton)
        assertFalse(ts.atLive)
        assertFalse(ts.barQuiet)
        assertEquals("59:59", formatClock(ts.positionMs))
        assertEquals("1:00:00", formatClock(3_600_000L))
    }

    @Test
    fun liveMode_defaultAtLiveAndBarQuietWhenPlaying() {
        val ts = Timeshift().apply {
            ott = false
            replay = false
            paused = false
        }

        assertFalse(ts.hasLiveButton)
        assertTrue(ts.atLive)
        assertTrue(ts.barQuiet)
    }
}
