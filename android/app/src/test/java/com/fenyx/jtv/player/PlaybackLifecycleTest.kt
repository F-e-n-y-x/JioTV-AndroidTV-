package com.fenyx.jtv.player

import androidx.media3.common.PlaybackException
import com.fenyx.jtv.R
import com.fenyx.jtv.data.OttError
import com.fenyx.jtv.ui.player.ErrorAction
import com.fenyx.jtv.ui.player.PlayerError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackLifecycleTest {

    @Test
    fun `ott error classification separates permanent DRM, entitlement, and unsupported errors from recoverable transport`() {
        val drmForbidden = classifyOttErrorCode(PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED, 403, false)
        assertEquals(OttFailureCategory.DRM_PERMANENT, drmForbidden.category)
        assertFalse(drmForbidden.isRecoverable)

        val drmTransient = classifyOttErrorCode(PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED, 503, true)
        assertEquals(OttFailureCategory.DRM_RECOVERABLE, drmTransient.category)
        assertTrue(drmTransient.isRecoverable)

        val drmRateLimited = classifyOttErrorCode(PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED, 429, false)
        assertEquals(OttFailureCategory.DRM_RECOVERABLE, drmRateLimited.category)
        assertTrue(drmRateLimited.isRecoverable)

        val drmIo = classifyOttErrorCode(PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED, null, true)
        assertEquals(OttFailureCategory.DRM_RECOVERABLE, drmIo.category)
        assertTrue(drmIo.isRecoverable)

        val drmProvision = classifyOttErrorCode(PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED, null, true)
        assertEquals(OttFailureCategory.DRM_PERMANENT, drmProvision.category)
        assertFalse(drmProvision.isRecoverable)

        val parserUnsupported = classifyOttErrorCode(PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED, null, false)
        assertEquals(OttFailureCategory.UNSUPPORTED_RESPONSE, parserUnsupported.category)
        assertFalse(parserUnsupported.isRecoverable)

        val httpDenied = classifyOttErrorCode(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 403, false)
        assertEquals(OttFailureCategory.HTTP_ACCESS_REFUSED, httpDenied.category)
        assertFalse(httpDenied.isRecoverable)

        val httpUnauth = classifyOttErrorCode(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 401, false)
        assertEquals(OttFailureCategory.HTTP_ACCESS_REFUSED, httpUnauth.category)
        assertFalse(httpUnauth.isRecoverable)

        val httpNotFound = classifyOttErrorCode(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 404, false)
        assertEquals(OttFailureCategory.CONTENT_UNAVAILABLE, httpNotFound.category)
        assertFalse(httpNotFound.isRecoverable)

        val httpServerError = classifyOttErrorCode(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 503, false)
        assertEquals(OttFailureCategory.NETWORK_OR_TIMEOUT, httpServerError.category)
        assertTrue(httpServerError.isRecoverable)

        val timeout = classifyOttErrorCode(PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT, null, true)
        assertEquals(OttFailureCategory.NETWORK_OR_TIMEOUT, timeout.category)
        assertTrue(timeout.isRecoverable)
    }

    @Test
    fun `ott retry budget enforces max one retry, 15s initial deadline, and skips pre-manifest audio kicks`() {
        assertTrue(canAutoRetryOtt(isRecoverable = true, autoRetriesUsed = 0, hasRenderedFirstFrame = false, elapsedMs = 4_000L))
        assertFalse(canAutoRetryOtt(isRecoverable = true, autoRetriesUsed = 1, hasRenderedFirstFrame = false, elapsedMs = 4_000L))
        assertFalse(canAutoRetryOtt(isRecoverable = true, autoRetriesUsed = 0, hasRenderedFirstFrame = false, elapsedMs = OTT_INITIAL_DEADLINE_MS))
        assertTrue(canAutoRetryOtt(isRecoverable = true, autoRetriesUsed = 0, hasRenderedFirstFrame = true, elapsedMs = OTT_INITIAL_DEADLINE_MS + 5_000L))
        assertFalse(canAutoRetryOtt(isRecoverable = false, autoRetriesUsed = 0, hasRenderedFirstFrame = false, elapsedMs = 1_000L))

        assertFalse(shouldRunOttWatchdogKick(manifestLoaded = false, hasRenderedFirstFrame = false, kickCount = 0))
        assertTrue(shouldRunOttWatchdogKick(manifestLoaded = true, hasRenderedFirstFrame = false, kickCount = 0))
        assertFalse(shouldRunOttWatchdogKick(manifestLoaded = true, hasRenderedFirstFrame = false, kickCount = 1))
        assertFalse(shouldRunOttWatchdogKick(manifestLoaded = true, hasRenderedFirstFrame = true, kickCount = 0))

        assertEquals(15_000L, ottDeadlineRemainingMs(startMs = 1_000L, nowMs = 1_000L))
        assertEquals(3_000L, ottDeadlineRemainingMs(startMs = 1_000L, nowMs = 13_000L))
        assertEquals(0L, ottDeadlineRemainingMs(startMs = 1_000L, nowMs = 20_000L))
    }

    @Test
    fun `partner app required outcome is distinct from failed and offers back instead of retry`() {
        assertNotEquals(PlaybackLifecycleState.FAILED, PlaybackLifecycleState.PARTNER_APP_REQUIRED)
        assertNotEquals(PlaybackLifecycleState.IDLE, PlaybackLifecycleState.PARTNER_APP_REQUIRED)
        assertTrue(
            PlaybackLifecycleState.entries.containsAll(
                listOf(
                    PlaybackLifecycleState.IDLE,
                    PlaybackLifecycleState.RESOLVING_URL,
                    PlaybackLifecycleState.PREPARING_MEDIA_SOURCE,
                    PlaybackLifecycleState.ACQUIRING_DRM,
                    PlaybackLifecycleState.INITIAL_BUFFERING,
                    PlaybackLifecycleState.PLAYING,
                    PlaybackLifecycleState.REBUFFERING,
                    PlaybackLifecycleState.PARTNER_APP_REQUIRED,
                    PlaybackLifecycleState.FAILED,
                )
            )
        )

        val partnerError = OttError.PartnerAppRequired(
            scheme = "https",
            host = "www.zee5.com",
            hasNativeDeepLink = true,
            message = "Partner app required",
        )
        assertEquals("www.zee5.com", partnerError.host)
        assertTrue(partnerError.hasNativeDeepLink)

        val err = PlayerError(R.string.player_err_ott_partner_app, ErrorAction.Back)
        assertEquals(ErrorAction.Back, err.primary)
        assertNotEquals(ErrorAction.Retry, err.primary)
        assertEquals(null, err.secondary)
    }
}
