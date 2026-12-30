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
        assertTrue(stallNeedsReload(quietServer = true, bufferedMs = 0))
        // Video is waiting, so the sound output is stuck: the audio kick comes first, as before.
        assertFalse(stallNeedsReload(quietServer = true, bufferedMs = 8_000))
        // Jio's channels keep their own recovery.
        assertFalse(stallNeedsReload(quietServer = false, bufferedMs = 0))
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
        assertEquals(0L, reopenWaitMs(tries = 0, troubleMs = 0, played = true))
        // A source that drops every 30 s keeps being recovered; Jio's channels keep their minute.
        assertTrue(steadyMs(playlistChannel = true) < 30_000)
        assertEquals(60_000L, steadyMs(playlistChannel = false))
    }

    /** When each new try is made, if opening the link takes [openMs] and never works. */
    private fun tryTimes(openMs: Long, played: Boolean = true): List<Long> {
        val at = mutableListOf<Long>()
        var t = 0L
        while (at.size < 100) {
            t += reopenWaitMs(at.size, t, played) ?: break
            at += t
            t += openMs
        }
        return at
    }

    @Test
    fun aPlaylistServerThatRefusesForAWhileIsTriedLongEnough() {
        val at = tryTimes(openMs = 100)
        assertEquals(0L, at.first())
        // The old five tries were over after about 5 s; the server needed 6 to 8 s (#97).
        assertTrue(at.any { it in 8_000..15_000 })
        assertTrue(at.last() >= 75_000)
        assertTrue("hammers the server: ${at.size} tries", at.size <= 15)
        // The waits only grow.
        val waits = (0..20).map { reopenWaitMs(it, 0, true)!! }
        assertEquals(waits.sorted(), waits)
    }

    @Test
    fun slowTriesStillEndInTheError() {
        val at = tryTimes(openMs = 12_000)
        assertTrue(at.last() < ReopenForMs + 10_000)
        assertEquals(null, reopenWaitMs(tries = 1, troubleMs = ReopenForMs, played = true))
    }

    @Test
    fun aPlaylistChannelThatNeverPlayedGetsFiveTries() {
        assertEquals(5, tryTimes(openMs = 100, played = false).size)
    }

    @Test
    fun openingAgainGetsAsLongAsAFirstStart() {
        assertEquals(6_000L, stuckAfterMs(started = true, opening = false))
        assertEquals(12_000L, stuckAfterMs(started = true, opening = true))
        assertEquals(12_000L, stuckAfterMs(started = false, opening = false))
    }

    @Test
    fun neighboursOfTheSamePlaylistAreNotOpenedAhead() {
        assertFalse(mayOpenNeighbour("aaaa", "aaaa"))
        assertTrue(mayOpenNeighbour("aaaa", "bbbb"))
        assertTrue(mayOpenNeighbour("aaaa", ""))
        assertTrue(mayOpenNeighbour("", ""))
        assertTrue(mayOpenNeighbour("", "aaaa"))
    }

    @Test fun blackScreenSaysWhy() {
        assertEquals(com.fenyx.jtv.R.string.player_sound_only, noPictureNote(video = false, playable = false))
        assertEquals(com.fenyx.jtv.R.string.player_no_picture_here, noPictureNote(video = true, playable = false))
        assertEquals(null, noPictureNote(video = true, playable = true))
    }

    @Test fun streamKinds() {
        val c = com.fenyx.jtv.data.CustomPlaylist
        assertEquals(0, c.kindOf("\uFEFF#EXTM3U\n"))
        assertEquals(1, c.kindOf("<?xml version=\"1.0\"?><MPD>"))
        assertEquals(2, c.kindOf("G@\u0000"))
        assertEquals(3, c.kindOf("<?xml version=\"1.0\"?><SmoothStreamingMedia MajorVersion=\"2\">"))
        assertEquals("UTF-16", 3, c.kindOf("\uFFFD\uFFFD" + "<?xml?><SmoothStreamingMedia".map { "$it\u0000" }.joinToString("")))
        assertEquals("a refusal page is no stream type", null, c.kindOf("<!DOCTYPE html><html>"))
        assertEquals(null, c.kindOf(""))
        for (u in listOf("http://a.example:8080/user/pass/202148", "http://a.example/live/user/pass/7")) assertEquals(u, true, c.isLoginLink(u))
        for (u in listOf("https://a.example/abc", "https://a.example/x/y/live", "https://a.example/123")) assertEquals(u, false, c.isLoginLink(u))
    }

    @Test fun deadLinkStopsAfterTwoTries() {
        assertEquals(800L, reopenWaitMs(0, 0, played = false, gone = true))
        assertEquals(null, reopenWaitMs(1, 900, played = false, gone = true))
        assertEquals("a channel that was playing keeps trying", 1_000L, reopenWaitMs(1, 900, played = true, gone = true))
        assertEquals("a refusal may pass", 1_600L, reopenWaitMs(1, 900, played = false))
        assertEquals(false, linkGone(java.io.IOException("x")))
    }

    @Test fun lockedChannelSaysSo() {
        assertEquals(com.fenyx.jtv.R.string.player_locked, noPictureNote(video = true, playable = false, locked = true))
        assertEquals("another quality plays", null, noPictureNote(video = true, playable = true, locked = true))
    }

    @Test fun keyIdsFromTheKeySet() {
        val id = java.util.UUID.fromString("00112233-4455-6677-8899-aabbccddeeff")
        val jwk = """{"keys":[{"kty":"oct","kid":"ABEiM0RVZneImaq7zN3u_w","k":"x"},{"kid":"bad"}]}"""
        assertEquals(listOf(id), com.fenyx.jtv.player.keyIdsOf(jwk))
    }

    @Test fun onlyPublicPlaylistLinksAreOpenedEarly() {
        val c = com.fenyx.jtv.data.CustomPlaylist
        for (u in listOf("https://a.example/live/index.m3u8", "https://a.example/x/i.mpd?__hdnea__=st=1~exp=2~acl=/*~hmac=ab")) assertEquals(u, true, c.isPublicLink(u))
        for (u in listOf("http://a.example/live/user/pass/7.m3u8", "http://a.example:80/user/pass/7.m3u8", "http://u:p@a.example/i.m3u8",
            "https://a.example/i.m3u8?username=x&password=y", "https://a.example/i.m3u8?token=x", "http://a.example/user/pass/7", "https://a.example/7.ts",
        )) assertEquals(u, false, c.isPublicLink(u))
        assertEquals(true, mayOpenNeighbour("aaaa", "aaaa", public = true))
    }
}
