package com.fenyx.jtv.player

import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
    fun `target key remains stable across wrapper updates and changes on genuine target switch`() {
        val ottA1 = PlaybackTargetKey.Ott(providerId = "200", itemId = "m1", streamType = "vod")
        val ottA2 = PlaybackTargetKey.Ott(providerId = "200", itemId = "m1", streamType = "vod")
        val ottB = PlaybackTargetKey.Ott(providerId = "200", itemId = "m2", streamType = "vod")
        assertEquals(ottA1, ottA2)
        assertNotEquals(ottA1, ottB)

        val live1 = PlaybackTargetKey.LiveOrCatchup(channelId = "594", catchupSrno = null)
        val live2 = PlaybackTargetKey.LiveOrCatchup(channelId = "594", catchupSrno = null)
        val catchup = PlaybackTargetKey.LiveOrCatchup(channelId = "594", catchupSrno = "999")
        assertEquals(live1, live2)
        assertNotEquals(live1, catchup)
    }

    @Test
    fun `buffering classification distinguishes initial startup, user seek, and network rebuffer`() {
        assertEquals(BufferingKind.INITIAL, classifyBuffering(hasRenderedFirstFrame = false, seekPending = false))
        assertEquals(BufferingKind.INITIAL, classifyBuffering(hasRenderedFirstFrame = false, seekPending = true))
        assertEquals(BufferingKind.USER_SEEK, classifyBuffering(hasRenderedFirstFrame = true, seekPending = true))
        assertEquals(BufferingKind.NETWORK_REBUFFER, classifyBuffering(hasRenderedFirstFrame = true, seekPending = false))
    }

    @Test
    fun `hardware capability separates 720p display from 1080p decoder and caps unsupported 4K`() {
        val hw1080 = listOf(
            DecoderCapability(MimeTypes.VIDEO_H264, "OMX.MTK.VIDEO.DECODER.AVC.secure", isHardware = true, 1920, 1080, true, secure = true),
            DecoderCapability(MimeTypes.VIDEO_H265, "c2.android.hevc.decoder", isHardware = false, 3840, 2160, true, secure = false),
        )
        // 720p panel with 1080p hardware decoder still allows 1080p decode, while capping 4K
        val capOn720pPanel = JioExoPlayerFactory.computeVideoCapCeiling(1280, 720, hw1080, isLowRamDevice = true)
        assertEquals(1920, capOn720pPanel.maxDecodeWidth)
        assertEquals(1080, capOn720pPanel.maxDecodeHeight)
        assertEquals(1280, capOn720pPanel.displayWidth)
        assertEquals(720, capOn720pPanel.displayHeight)
        assertFalse(capOn720pPanel.supports4kDecode)
        assertTrue(capOn720pPanel.supportsSecureDecode)
        assertTrue(capOn720pPanel.isLowRamDevice)
        assertEquals(setOf(MimeTypes.VIDEO_H264), capOn720pPanel.supportedCodecs)

        // 4K panel with 1080p-only hardware decoder caps at 1080p
        val capOn4kPanel = JioExoPlayerFactory.computeVideoCapCeiling(3840, 2160, hw1080, isLowRamDevice = false)
        assertEquals(1920, capOn4kPanel.maxDecodeWidth)
        assertEquals(1080, capOn4kPanel.maxDecodeHeight)
        assertFalse(capOn4kPanel.supports4kDecode)
    }

    @Test
    fun `hardware capability allows 4K on capable devices and falls back safely when codecs are empty`() {
        val hw4k = listOf(
            DecoderCapability(MimeTypes.VIDEO_H265, "c2.qti.hevc.decoder", isHardware = true, 3840, 2160, true, secure = true),
        )
        val cap4k = JioExoPlayerFactory.computeVideoCapCeiling(3840, 2160, hw4k, isLowRamDevice = false)
        assertEquals(3840, cap4k.maxDecodeWidth)
        assertEquals(2160, cap4k.maxDecodeHeight)
        assertTrue(cap4k.supports4kDecode)
        assertFalse(cap4k.isLowRamDevice)

        val fallback = JioExoPlayerFactory.computeVideoCapCeiling(0, 0, emptyList(), isLowRamDevice = true)
        assertEquals(1920, fallback.maxDecodeWidth)
        assertEquals(1080, fallback.maxDecodeHeight)
        assertFalse(fallback.supports4kDecode)
    }
}
