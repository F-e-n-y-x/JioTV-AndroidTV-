package com.fenyx.jtv.ui.player

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.ui.input.key.KeyEvent
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy

class OttTimeshiftTest {

    private fun fakePlayer(
        durationMs: Long,
        positionMs: Long,
        bufferedMs: Long = positionMs,
        isLive: Boolean = false,
        isSeekable: Boolean = true,
        liveOffsetMs: Long = C.TIME_UNSET,
        targetOffsetMs: Long = C.TIME_UNSET,
        defaultPositionMs: Long = 0L,
    ): Player {
        val timeline = object : Timeline() {
            override fun getWindowCount(): Int = 1

            override fun getWindow(
                windowIndex: Int,
                window: Window,
                defaultPositionProjectionUs: Long,
            ): Window {
                val liveCfg = if (isLive) {
                    MediaItem.LiveConfiguration.Builder()
                        .setTargetOffsetMs(targetOffsetMs)
                        .build()
                } else null
                return window.set(
                    Window.SINGLE_WINDOW_UID,
                    MediaItem.EMPTY,
                    null,
                    0L,
                    0L,
                    0L,
                    isSeekable,
                    false,
                    liveCfg,
                    defaultPositionMs * 1_000L,
                    if (durationMs == C.TIME_UNSET) C.TIME_UNSET else durationMs * 1_000L,
                    0,
                    0,
                    0L,
                )
            }

            override fun getPeriodCount(): Int = 1

            override fun getPeriod(periodIndex: Int, period: Period, setIds: Boolean): Period =
                period.set(null, null, 0, C.TIME_UNSET, 0L)

            override fun getIndexOfPeriod(uid: Any): Int = 0

            override fun getUidOfPeriod(periodIndex: Int): Any = 0
        }

        return Proxy.newProxyInstance(
            Player::class.java.classLoader,
            arrayOf(Player::class.java),
        ) { _, method, _ ->
            when (method.name) {
                "getCurrentTimeline" -> timeline
                "getCurrentMediaItemIndex" -> 0
                "getCurrentPosition" -> positionMs
                "getBufferedPosition" -> bufferedMs
                "getCurrentLiveOffset" -> liveOffsetMs
                else -> defaultReturn(method.returnType)
            }
        } as Player
    }

    private fun defaultReturn(type: Class<*>): Any? = when (type) {
        Boolean::class.javaPrimitiveType -> false
        Int::class.javaPrimitiveType -> 0
        Long::class.javaPrimitiveType -> 0L
        Float::class.javaPrimitiveType -> 0f
        Double::class.javaPrimitiveType -> 0.0
        else -> null
    }

    @Test
    fun ottMode_disablesLiveIndicatorsAndScheduleState() {
        val ts = Timeshift().apply {
            ott = true
            replay = true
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

        ts.paused = true
        assertFalse(ts.barQuiet)
        ts.paused = false
        ts.scrubMs = 1_000L
        assertFalse(ts.barQuiet)
    }

    @Test
    fun update_populatesDurationSeekableAndSuppressesVodScheduleInOttMode() {
        val ts = Timeshift().apply {
            ott = true
            scheduleStartMs = System.currentTimeMillis() - 60_000L
        }
        ts.update(
            fakePlayer(
                durationMs = 600_000L,
                positionMs = 120_000L,
                bufferedMs = 180_000L,
                isLive = false,
                isSeekable = true,
            )
        )

        assertFalse(ts.vod)
        assertFalse(ts.live)
        assertTrue(ts.seekable)
        assertEquals(600_000L, ts.spanMs)
        assertEquals(120_000L, ts.positionMs)
        assertEquals(180_000L, ts.bufferedMs)
        assertEquals(480_000L, ts.behindMs)
        assertEquals(-1L, ts.scheduleMs)
        assertFalse(ts.atLive)
        assertFalse(ts.hasLiveButton)
        assertFalse(ts.barQuiet)

        // Unknown duration keeps position as span and disables seekable
        ts.update(
            fakePlayer(
                durationMs = C.TIME_UNSET,
                positionMs = 45_000L,
                isLive = true,
                isSeekable = true,
            )
        )
        assertFalse(ts.seekable)
        assertEquals(45_000L, ts.spanMs)
        assertFalse(ts.live)
        assertFalse(ts.hasLiveButton)
    }

    @Test
    fun update_tracksLiveEdgeAndBehindStateInLiveMode() {
        val ts = Timeshift().apply {
            ott = false
            replay = false
            paused = false
        }
        ts.update(
            fakePlayer(
                durationMs = 300_000L,
                positionMs = 295_000L,
                bufferedMs = 298_000L,
                isLive = true,
                isSeekable = true,
                liveOffsetMs = 2_000L,
                targetOffsetMs = 2_000L,
            )
        )

        assertTrue(ts.live)
        assertFalse(ts.vod)
        assertTrue(ts.seekable)
        assertEquals(295_000L, ts.spanMs)
        assertEquals(0L, ts.behindMs)
        assertTrue(ts.atLive)
        assertTrue(ts.hasLiveButton)
        assertTrue(ts.barQuiet)

        // Behind live edge suppresses barQuiet and marks atLive false
        ts.update(
            fakePlayer(
                durationMs = 300_000L,
                positionMs = 200_000L,
                bufferedMs = 250_000L,
                isLive = true,
                isSeekable = true,
                liveOffsetMs = 62_000L,
                targetOffsetMs = 2_000L,
            )
        )
        assertEquals(60_000L, ts.behindMs)
        assertFalse(ts.atLive)
        assertFalse(ts.barQuiet)
        assertTrue(ts.hasLiveButton)
    }

    @Test
    fun resetAndScrubKey_preserveOttFlagAndIgnoreNonDirectionalKeys() {
        val ts = Timeshift().apply {
            ott = true
            replay = true
        }
        ts.update(
            fakePlayer(
                durationMs = 100_000L,
                positionMs = 50_000L,
                isLive = false,
                isSeekable = true,
            )
        )
        ts.scrubMs = 30_000L
        assertFalse(ts.scrubKey(KeyEvent(AndroidKeyEvent(AndroidKeyEvent.ACTION_DOWN, AndroidKeyEvent.KEYCODE_UNKNOWN)), yieldAtLive = true) {})
        assertEquals(30_000L, ts.scrubMs)

        ts.reset()
        assertTrue(ts.ott)
        assertTrue(ts.replay)
        assertEquals(0L, ts.spanMs)
        assertEquals(0L, ts.positionMs)
        assertNull(ts.scrubMs)
        assertFalse(ts.seekable)
    }

    @Test
    fun isOttEndModalShown_locksModalOnlyWhenOttEndedInActiveFullScreenWithoutError() {
        assertTrue(
            isOttEndModalShown(
                ottEnded = true,
                hasOttItem = true,
                mini = false,
                inPip = false,
                hasPlaybackError = false,
            )
        )
        assertFalse(isOttEndModalShown(ottEnded = false, hasOttItem = true, mini = false, inPip = false, hasPlaybackError = false))
        assertFalse(isOttEndModalShown(ottEnded = true, hasOttItem = false, mini = false, inPip = false, hasPlaybackError = false))
        assertFalse(isOttEndModalShown(ottEnded = true, hasOttItem = true, mini = true, inPip = false, hasPlaybackError = false))
        assertFalse(isOttEndModalShown(ottEnded = true, hasOttItem = true, mini = false, inPip = true, hasPlaybackError = false))
        assertFalse(isOttEndModalShown(ottEnded = true, hasOttItem = true, mini = false, inPip = false, hasPlaybackError = true))
    }
}
