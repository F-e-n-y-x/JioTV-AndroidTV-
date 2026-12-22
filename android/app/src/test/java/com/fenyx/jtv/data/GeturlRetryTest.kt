package com.fenyx.jtv.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeturlRetryTest {
    @Test fun serverErrorsAreRetriedOnce() {
        assertTrue(JioApiClient.retryGeturlNow(502, alreadyRetried = false))
        assertTrue(JioApiClient.retryGeturlNow(503, alreadyRetried = false))
        assertFalse(JioApiClient.retryGeturlNow(502, alreadyRetried = true))
    }

    @Test fun clientErrorsAreNotRetriedHere() {
        // 401/419 have their own token refresh, 403 means refused, 404 means gone.
        for (c in listOf(400, 401, 403, 404, 419)) assertFalse(JioApiClient.retryGeturlNow(c, alreadyRetried = false))
    }
}
