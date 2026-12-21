package com.fenyx.jtv.player

import com.fenyx.jtv.player.JioLoadErrorHandlingPolicy.Companion.retryInsteadOfFallback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

// android.net.Uri is a null stub on the JVM, so a real DataSpec / InvalidResponseCodeException can't be
// built here; this pins the decision getFallbackSelectionFor makes.
class JioLoadErrorHandlingPolicyTest {

    @Test fun tokenErrorsWithinLimitRetryInsteadOfExcludingTheRendition() {
        for (code in listOf(403, 404, 410)) for (n in 1..4) {
            assertTrue("$code #$n", retryInsteadOfFallback(code, n, limit = 4))
        }
    }

    @Test fun pastTheLimitFallsBackToTheDefault() {
        assertFalse(retryInsteadOfFallback(403, 5, limit = 4))
    }

    @Test fun otherErrorsKeepTheDefault() {
        for (code in listOf(400, 416, 500, 503)) assertFalse("$code", retryInsteadOfFallback(code, 1, limit = 4))
    }
}

class JioLoadErrorHandlingPolicyHostTest {
    @Test fun jioHosts() {
        assertTrue(JioLoadErrorHandlingPolicy.isJioHost("jiotvmblive.cdn.jio.com"))
        assertTrue(JioLoadErrorHandlingPolicy.isJioHost("JIO.COM"))
        assertTrue(JioLoadErrorHandlingPolicy.isJioHost(null)) // unknown: keep the old behaviour
        assertFalse(JioLoadErrorHandlingPolicy.isJioHost("sliv.tgaadi.workers.dev"))
        assertFalse(JioLoadErrorHandlingPolicy.isJioHost("notjio.com"))
    }

    @Test fun outsideHostsNeverForceARetryOverTheFallback() {
        assertFalse(retryInsteadOfFallback(404, 1, limit = 4, jioHost = false))
        assertTrue(retryInsteadOfFallback(404, 1, limit = 4, jioHost = true))
    }

    @Test fun outsideManifestErrorsFailAtOnce() {
        for (code in listOf(404, 410, 500, 502, 503)) {
            assertEquals("$code", androidx.media3.common.C.TIME_UNSET,
                JioLoadErrorHandlingPolicy.outsideRetryDelayMs(code, errorCount = 1, isManifest = true))
        }
    }

    @Test fun outsideSegmentErrorsGetOneQuickRetry() {
        assertEquals(500L, JioLoadErrorHandlingPolicy.outsideRetryDelayMs(503, errorCount = 1, isManifest = false))
        assertEquals(androidx.media3.common.C.TIME_UNSET,
            JioLoadErrorHandlingPolicy.outsideRetryDelayMs(503, errorCount = 2, isManifest = false))
    }

    @Test fun otherOutsideCodesKeepTheDefault() {
        assertEquals(null, JioLoadErrorHandlingPolicy.outsideRetryDelayMs(403, 1, isManifest = true))
        assertEquals(null, JioLoadErrorHandlingPolicy.outsideRetryDelayMs(416, 1, isManifest = false))
    }
}
