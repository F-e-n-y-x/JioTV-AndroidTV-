package com.fenyx.jtv.ui.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import com.fenyx.jtv.ui.main.MainViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicBoolean

class ZapRecoveryTest {

    // ── fetchWithin ──

    @Test
    fun fastFetchPassesThrough() = runBlocking {
        val r = fetchWithin(1_000) { Result.success(7) }
        assertEquals(7, r.getOrNull())
    }

    @Test
    fun failedFetchPassesThrough() = runBlocking {
        val boom = IllegalStateException("403")
        val r = fetchWithin(1_000) { Result.failure<Int>(boom) }
        assertTrue(r.exceptionOrNull() === boom)
    }

    @Test
    fun slowSuspendingFetchTimesOutAsAFailure() = runBlocking {
        val t0 = System.nanoTime()
        val r = fetchWithin(100) { delay(10_000); Result.success(1) }
        assertTrue(r.exceptionOrNull() is StreamFetchTimeoutException)
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 2_000)
    }

    @Test
    fun blockingFetchStillTimesOutOnTime() = runBlocking {
        // HttpURLConnection reads block their thread and ignore cancellation: the caller must not wait.
        val t0 = System.nanoTime()
        val r = fetchWithin(100) { Thread.sleep(3_000); Result.success(1) }
        assertTrue(r.exceptionOrNull() is StreamFetchTimeoutException)
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 2_000)
    }

    @Test
    fun thrownExceptionBecomesAFailure() = runBlocking {
        val r = fetchWithin<Int>(1_000) { throw java.io.IOException("reset") }
        assertTrue(r.exceptionOrNull() is java.io.IOException)
    }

    @Test
    fun cancellingTheCallerCancelsTheFetch() = runBlocking {
        val cancelled = AtomicBoolean(false)
        val job = launch {
            fetchWithin(10_000) {
                try { delay(10_000); Result.success(1) } catch (e: CancellationException) { cancelled.set(true); throw e }
            }
        }
        delay(100)
        job.cancel()
        withTimeout(2_000) { while (!cancelled.get()) delay(20) }
        assertTrue(cancelled.get())
    }

    // ── outside (third-party) link, #60 ──

    @Test
    fun outsideLinkThatNeverPlayedFailsOnRetry() {
        assertTrue(outsideLinkFailed(retrying = true, via = "third-party", reachedReady = false))
        assertTrue(outsideLinkFailed(retrying = true, via = "prefetch/third-party", reachedReady = false))
    }

    @Test
    fun outsideLinkIsNotBlamedWhenItPlayedOrWasNotInUse() {
        assertFalse(outsideLinkFailed(retrying = false, via = "third-party", reachedReady = false))
        assertFalse(outsideLinkFailed(retrying = true, via = "third-party", reachedReady = true))
        assertFalse(outsideLinkFailed(retrying = true, via = "geturl", reachedReady = false))
        assertFalse(outsideLinkFailed(retrying = true, via = "", reachedReady = false))
    }

    @Test
    fun jioRefusalGoesBackToTheOutsideLinkOnlyWhileItIsNotKnownDead() {
        var forgot = 0
        val forget = { forgot++; true }
        // Retry asked Jio, Jio refused, the outside link never failed: back to it (old behaviour).
        assertTrue(retryOutsideLink(thirdPartyChannel = true, outsideFailed = false, ownOnly = true, forgetOwnMemory = forget))
        // The outside link already failed this zap: stay on Jio's answer (no loop).
        assertFalse(retryOutsideLink(thirdPartyChannel = true, outsideFailed = true, ownOnly = true, forgetOwnMemory = forget))
        // Not a third-party channel: nothing to go back to.
        assertFalse(retryOutsideLink(thirdPartyChannel = false, outsideFailed = false, ownOnly = true, forgetOwnMemory = forget))
        assertEquals(0, forgot)
        // First try went to Jio only because of the 15-minute memory: forget it and ask the third party.
        assertTrue(retryOutsideLink(thirdPartyChannel = true, outsideFailed = false, ownOnly = false, forgetOwnMemory = forget))
        assertEquals(1, forgot)
        assertFalse(retryOutsideLink(thirdPartyChannel = true, outsideFailed = false, ownOnly = false, forgetOwnMemory = { false }))
    }

    // ── Jio's server down for a channel (#92) ──

    @Test
    fun jioDownIsCalledAfterRepeatedServerErrorsOnly() {
        assertFalse(downAtJio(502, 1))
        assertFalse(downAtJio(502, JioDownTries - 1))
        assertTrue(downAtJio(502, JioDownTries))
        // An expired token (403) or a missing file (404) has its own recovery.
        assertFalse(downAtJio(403, 9))
        assertFalse(downAtJio(404, 9))
    }

    // ── A playlist's server goes quiet (#97) ──

    @Test
    fun playlistChannelOutOfVideoIsOpenedAgain() {
        assertTrue(stallNeedsReload(playlistChannel = true, bufferedMs = 0))
        // Video is waiting, so the sound output is stuck: the audio kick comes first, as before.
        assertFalse(stallNeedsReload(playlistChannel = true, bufferedMs = 8_000))
        // Jio's channels keep their own recovery.
        assertFalse(stallNeedsReload(playlistChannel = false, bufferedMs = 0))
    }

    @Test
    fun allChannelsIsListedOnce() {
        val groups = listOf("Business", MainViewModel.GROUP_FAVORITES)
        assertEquals(listOf(MainViewModel.GROUP_FAVORITES, MainViewModel.GROUP_ALL, "Business"), playerGroups(groups, null))
        assertEquals(listOf(MainViewModel.GROUP_FAVORITES, MainViewModel.GROUP_ALL, "Business"), playerGroups(groups, "Business"))
        // Opened from Search: that list has the same name, so it stands in for "All channels".
        assertEquals(
            listOf(MainViewModel.GROUP_FAVORITES, MainViewModel.GROUP_ALL_GLOBAL, "Business"),
            playerGroups(groups, MainViewModel.GROUP_ALL_GLOBAL),
        )
        assertEquals(listOf("Recent", MainViewModel.GROUP_ALL, "Business"), playerGroups(listOf("Business"), "Recent"))
    }

    @Test
    fun endedPlaylistStreamIsOpenedAgainButNotForever() {
        assertTrue(reopenEnded(0))
        assertTrue(reopenEnded(4))
        assertFalse(reopenEnded(5))
        // A source that drops every 30 s keeps being recovered; Jio's channels keep their minute.
        assertTrue(steadyMs(playlistChannel = true) < 30_000)
        assertEquals(60_000L, steadyMs(playlistChannel = false))
    }
}
