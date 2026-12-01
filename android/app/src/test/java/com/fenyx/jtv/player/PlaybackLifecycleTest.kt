package com.fenyx.jtv.player

import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackLifecycleTest {

    @Test
    fun `watchdog is blocked during URL resolution and pre-prepare states`() {
        val blockedStates = listOf(
            PlaybackLifecycleState.IDLE,
            PlaybackLifecycleState.RESOLVING_URL,
            PlaybackLifecycleState.PREPARING_MEDIA_SOURCE,
            PlaybackLifecycleState.ACQUIRING_DRM,
            PlaybackLifecycleState.PLAYING,
            PlaybackLifecycleState.FAILED,
        )
        for (state in blockedStates) {
            assertFalse(
                "Watchdog must not run in $state",
                shouldWatchdogRun(
                    state = state,
                    isBuffering = true,
                    hasChannel = true,
                    hasError = false,
                    userPaused = false,
                ),
            )
        }
    }

    @Test
    fun `watchdog runs only during initial buffering or rebuffering when active`() {
        for (state in listOf(PlaybackLifecycleState.INITIAL_BUFFERING, PlaybackLifecycleState.REBUFFERING)) {
            assertTrue(
                shouldWatchdogRun(state, isBuffering = true, hasChannel = true, hasError = false, userPaused = false),
            )
            assertFalse(
                shouldWatchdogRun(state, isBuffering = false, hasChannel = true, hasError = false, userPaused = false),
            )
            assertFalse(
                shouldWatchdogRun(state, isBuffering = true, hasChannel = true, hasError = true, userPaused = false),
            )
            assertFalse(
                shouldWatchdogRun(state, isBuffering = true, hasChannel = true, hasError = false, userPaused = true),
            )
            assertFalse(
                shouldWatchdogRun(state, isBuffering = true, hasChannel = false, hasError = false, userPaused = false),
            )
        }
    }

    @Test
    fun `hardware capability ceiling caps 4K when decoder or display lacks 4K`() {
        val hw1080 = listOf(
            DecoderCapability(MimeTypes.VIDEO_H264, "OMX.MTK.VIDEO.DECODER.AVC", isHardware = true, 1920, 1080, true),
            DecoderCapability(MimeTypes.VIDEO_H265, "c2.android.hevc.decoder", isHardware = false, 3840, 2160, true),
        )
        val capOn4kPanel = JioExoPlayerFactory.computeVideoCapCeiling(3840, 2160, hw1080)
        assertEquals(1920, capOn4kPanel.maxWidth)
        assertEquals(1080, capOn4kPanel.maxHeight)
        assertFalse(capOn4kPanel.supports4k)
        assertEquals(setOf(MimeTypes.VIDEO_H264), capOn4kPanel.supportedCodecs)

        val capOn720pPanel = JioExoPlayerFactory.computeVideoCapCeiling(1280, 720, hw1080)
        assertEquals(1280, capOn720pPanel.maxWidth)
        assertEquals(720, capOn720pPanel.maxHeight)
        assertFalse(capOn720pPanel.supports4k)
    }

    @Test
    fun `hardware capability ceiling allows 4K only when both hardware decoder and display support it`() {
        val hw4k = listOf(
            DecoderCapability(MimeTypes.VIDEO_H265, "OMX.MTK.VIDEO.DECODER.HEVC", isHardware = true, 3840, 2160, true),
        )
        val cap = JioExoPlayerFactory.computeVideoCapCeiling(3840, 2160, hw4k)
        assertEquals(3840, cap.maxWidth)
        assertEquals(2160, cap.maxHeight)
        assertTrue(cap.supports4k)
    }
}
