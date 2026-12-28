package com.fenyx.jtv.player

import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import com.fenyx.jtv.R
import com.fenyx.jtv.data.OttError
import com.fenyx.jtv.ui.player.ErrorAction
import com.fenyx.jtv.ui.player.PlayerError
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
    fun `ott retry budget enforces max one retry, 25s initial deadline, and skips pre-manifest audio kicks`() {
        assertEquals(25_000L, OTT_INITIAL_DEADLINE_MS)
        assertTrue(canAutoRetryOtt(isRecoverable = true, autoRetriesUsed = 0, hasRenderedFirstFrame = false, elapsedMs = 20_000L))
        assertFalse(canAutoRetryOtt(isRecoverable = true, autoRetriesUsed = 1, hasRenderedFirstFrame = false, elapsedMs = 4_000L))
        assertFalse(canAutoRetryOtt(isRecoverable = true, autoRetriesUsed = 0, hasRenderedFirstFrame = false, elapsedMs = OTT_INITIAL_DEADLINE_MS))
        assertTrue(canAutoRetryOtt(isRecoverable = true, autoRetriesUsed = 0, hasRenderedFirstFrame = true, elapsedMs = OTT_INITIAL_DEADLINE_MS + 5_000L))
        assertFalse(canAutoRetryOtt(isRecoverable = false, autoRetriesUsed = 0, hasRenderedFirstFrame = false, elapsedMs = 1_000L))

        assertFalse(shouldRunOttWatchdogKick(manifestLoaded = false, hasRenderedFirstFrame = false, kickCount = 0))
        assertTrue(shouldRunOttWatchdogKick(manifestLoaded = true, hasRenderedFirstFrame = false, kickCount = 0))
        assertFalse(shouldRunOttWatchdogKick(manifestLoaded = true, hasRenderedFirstFrame = false, kickCount = 1))
        assertFalse(shouldRunOttWatchdogKick(manifestLoaded = true, hasRenderedFirstFrame = true, kickCount = 0))

        assertEquals(25_000L, ottDeadlineRemainingMs(startMs = 1_000L, nowMs = 1_000L))
        assertEquals(13_000L, ottDeadlineRemainingMs(startMs = 1_000L, nowMs = 13_000L))
        assertEquals(0L, ottDeadlineRemainingMs(startMs = 1_000L, nowMs = 30_000L))
    }

    @Test
    fun `ott token refresh waits for async token, replaces expiring token, and stops on tokenless stream`() = runBlocking {
        // Empty-then-resolved token + replacement + tokenless termination
        var token = ""
        val resolved = CompletableDeferred<Unit>()
        val delays = mutableListOf<Long>()
        val updated = mutableListOf<String>()
        var refreshCalls = 0

        val job = launch {
            ottTokenRefreshLoop(
                waitForResolvedToken = { resolved.await() },
                currentToken = { token },
                extractExpiryEpochSec = { t ->
                    when (t) {
                        "tok1" -> 1_060L
                        "tok2" -> 1_180L
                        else -> 0L
                    }
                },
                nowMs = { 1_000_000L },
                delayMs = { ms -> delays += ms },
                isPlaybackActive = { true },
                refreshToken = {
                    refreshCalls++
                    when (refreshCalls) {
                        1 -> null // transient failure should retry next cycle
                        2 -> "tok2"
                        else -> "" // tokenless stream stops loop
                    }
                },
                onTokenUpdated = { newToken ->
                    token = newToken
                    updated += newToken
                },
            )
        }

        // Before async resolution completes, no refresh or delay has occurred
        kotlinx.coroutines.yield()
        assertEquals(0, refreshCalls)
        assertTrue(delays.isEmpty())

        token = "tok1"
        resolved.complete(Unit)
        job.join()

        assertEquals(listOf(45_000L, 45_000L, 110_000L), delays)
        assertEquals(listOf("tok2"), updated)
        assertEquals(3, refreshCalls)
    }

    @Test
    fun `ott token refresh exits immediately for tokenless stream and ignores stale refresh on cancel`() = runBlocking {
        var refreshCalls = 0
        ottTokenRefreshLoop(
            waitForResolvedToken = {},
            currentToken = { "" },
            extractExpiryEpochSec = { 0L },
            nowMs = { 1_000_000L },
            delayMs = { error("Should not delay on tokenless stream") },
            isPlaybackActive = { true },
            refreshToken = { refreshCalls++; "unexpected" },
            onTokenUpdated = { error("Should not update on tokenless stream") },
        )
        assertEquals(0, refreshCalls)

        val refreshStarted = CompletableDeferred<Unit>()
        val allowRefreshReturn = CompletableDeferred<Unit>()
        var updatedAfterCancel = false
        val job = launch {
            ottTokenRefreshLoop(
                waitForResolvedToken = {},
                currentToken = { "tok1" },
                extractExpiryEpochSec = { 1_060L },
                nowMs = { 1_000_000L },
                delayMs = {},
                isPlaybackActive = { true },
                refreshToken = {
                    refreshStarted.complete(Unit)
                    allowRefreshReturn.await()
                    "stale-tok"
                },
                onTokenUpdated = { updatedAfterCancel = true },
            )
        }
        refreshStarted.await()
        job.cancel()
        allowRefreshReturn.complete(Unit)
        job.join()
        assertFalse(updatedAfterCancel)
    }

    @Test
    fun `ott resume state preserves valid position for same seekable title and resets on title change or completion`() {
        val resume = OttResumeState()
        assertEquals(C.TIME_UNSET, resume.positionToRestore("title-a", isSeekable = true))

        // Capture valid position for seekable title
        resume.capture("title-a", 42_000L, isSeekable = true, hasEnded = false)
        assertEquals(42_000L, resume.positionToRestore("title-a", isSeekable = true))

        // Intermediate 0 or TIME_UNSET does not overwrite valid position
        resume.capture("title-a", 0L, isSeekable = true, hasEnded = false)
        resume.capture("title-a", C.TIME_UNSET, isSeekable = true, hasEnded = false)
        assertEquals(42_000L, resume.positionToRestore("title-a", isSeekable = true))

        // Non-seekable / live media neither restores nor overwrites
        assertEquals(C.TIME_UNSET, resume.positionToRestore("title-a", isSeekable = false))
        resume.capture("title-b", 15_000L, isSeekable = false, hasEnded = false)
        assertEquals(C.TIME_UNSET, resume.positionToRestore("title-b", isSeekable = true))

        // Different title never receives title-a's position
        assertEquals(C.TIME_UNSET, resume.positionToRestore("title-b", isSeekable = true))
        resume.resetForTitle("title-b")
        assertEquals(C.TIME_UNSET, resume.positionToRestore("title-a", isSeekable = true))

        // Completed playback clears position
        resume.capture("title-b", 90_000L, isSeekable = true, hasEnded = false)
        assertEquals(90_000L, resume.positionToRestore("title-b", isSeekable = true))
        resume.capture("title-b", 90_000L, isSeekable = true, hasEnded = true)
        assertEquals(C.TIME_UNSET, resume.positionToRestore("title-b", isSeekable = true))

        // Identical item IDs across different providers never inherit each other's position
        val p1Key = ottResumeKey("provider-1", "shared-id")
        val p2Key = ottResumeKey("provider-2", "shared-id")
        assertNotEquals(p1Key, p2Key)
        resume.capture(p1Key, 55_000L, isSeekable = true, hasEnded = false)
        assertEquals(55_000L, resume.positionToRestore(p1Key, isSeekable = true))
        assertEquals(C.TIME_UNSET, resume.positionToRestore(p2Key, isSeekable = true))

        // Explicit user seek back to 00:00 clears saved position
        resume.recordUserSeek(p1Key, 0L, isSeekable = true)
        assertEquals(C.TIME_UNSET, resume.positionToRestore(p1Key, isSeekable = true))
    }

    @Test
    fun `sonyLiv network drop recovery preserves 15min position across error, clear, consecutive retries, and backward seek`() {
        val resume = OttResumeState()
        val key = ottResumeKey("sonyliv", "movie-123")

        // 1. Active playback checkpoint at 15:00 (900_000 ms)
        assertTrue(resume.capture(key, 900_000L, isSeekable = true, hasEnded = false))
        assertEquals(900_000L, resume.positionToRestore(key, isSeekable = true))

        // 2. Network drop: player reports 0 / TIME_UNSET, error overlay appears, clearMediaItems runs
        assertFalse(resume.capture(key, 0L, isSeekable = false, hasEnded = false))
        assertFalse(resume.capture(key, C.TIME_UNSET, isSeekable = true, hasEnded = false))
        assertEquals(900_000L, resume.positionToRestore(key, isSeekable = true))

        // 3. Consecutive failed retries still preserve 900_000 ms
        repeat(3) {
            assertFalse(resume.capture(key, 0L, isSeekable = true, hasEnded = false))
            assertEquals(900_000L, resume.positionToRestore(key, isSeekable = true))
        }

        // 4. Successful retry plays further to 18:00, then backward seek to 05:00, then another failure
        assertTrue(resume.capture(key, 1_080_000L, isSeekable = true, hasEnded = false))
        resume.recordUserSeek(key, 300_000L, isSeekable = true)
        assertFalse(resume.capture(key, 0L, isSeekable = false, hasEnded = false))
        assertEquals(300_000L, resume.positionToRestore(key, isSeekable = true))

        // 5. Explicit user seek to 00:00 followed by retry starts from 00:00 (C.TIME_UNSET)
        resume.recordUserSeek(key, 0L, isSeekable = true)
        assertFalse(resume.capture(key, 0L, isSeekable = true, hasEnded = false))
        assertEquals(C.TIME_UNSET, resume.positionToRestore(key, isSeekable = true))
    }

    @Test
    fun `ott recovery preserves position across DASH and HLS for DRM and non-DRM streams`() {
        val scenarios = listOf(
            Triple("provider-dash-drm", "ep-1", "DASH_DRM"),
            Triple("provider-dash-clear", "ep-1", "DASH_CLEAR"),
            Triple("provider-hls-drm", "ep-1", "HLS_DRM"),
            Triple("provider-hls-clear", "ep-1", "HLS_CLEAR"),
        )
        val resume = OttResumeState()
        for ((provider, itemId, label) in scenarios) {
            val key = ottResumeKey(provider, itemId)
            resume.resetForTitle(key)
            assertTrue("$label checkpoint", resume.capture(key, 900_000L, isSeekable = true, hasEnded = false))
            // Simulate player resetting position to 0/TIME_UNSET on error & clearMediaItems()
            assertFalse("$label error 0", resume.capture(key, 0L, isSeekable = false, hasEnded = false))
            assertFalse("$label unset", resume.capture(key, C.TIME_UNSET, isSeekable = true, hasEnded = false))
            assertEquals("$label restore", 900_000L, resume.positionToRestore(key, isSeekable = true))
        }
    }

    @Test
    fun `ott token refresh adapts delay to updated expiry and restarts cleanly after tokenless reload`() = runBlocking {
        // First load is tokenless -> exits without polling or refreshing
        var refreshCalls = 0
        ottTokenRefreshLoop(
            waitForResolvedToken = {},
            currentToken = { "" },
            extractExpiryEpochSec = { 0L },
            nowMs = { 1_000_000L },
            delayMs = {},
            isPlaybackActive = { true },
            refreshToken = { refreshCalls++; "unexpected" },
            onTokenUpdated = {},
        )
        assertEquals(0, refreshCalls)

        // Subsequent reload returns expiring token, and refresh yields a different expiry
        var token = "tok-1"
        val observedDelays = mutableListOf<Long>()
        val job = launch {
            ottTokenRefreshLoop(
                waitForResolvedToken = {},
                currentToken = { token },
                extractExpiryEpochSec = {
                    when (it) {
                        "tok-1" -> 1_060L // 60s ahead -> delay 45_000ms
                        "tok-2" -> 1_120L // 120s ahead -> delay 105_000ms
                        else -> 0L
                    }
                },
                nowMs = { 1_000_000L },
                delayMs = { observedDelays.add(it) },
                isPlaybackActive = { true },
                refreshToken = { if (token == "tok-1") "tok-2" else "" },
                onTokenUpdated = { token = it },
            )
        }
        job.join()
        assertEquals(listOf(45_000L, 105_000L), observedDelays)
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

    @Test
    fun `post-first-frame recovery ignores expired 25s startup deadline after 15 minutes`() {
        val startMs = 1_000L
        val fifteenMinLaterMs = startMs + 15L * 60L * 1000L

        // Pre-first-frame: 25s deadline applies strictly.
        assertEquals(
            null,
            ottResolveTimeoutMs(firstFrameRendered = false, startElapsedMs = startMs, nowElapsedMs = startMs + OTT_INITIAL_DEADLINE_MS),
        )
        assertEquals(
            5_000L,
            ottResolveTimeoutMs(firstFrameRendered = false, startElapsedMs = startMs, nowElapsedMs = startMs + 20_000L),
        )
        assertEquals(
            12_000L,
            ottResolveTimeoutMs(firstFrameRendered = false, startElapsedMs = startMs, nowElapsedMs = startMs + 1_000L),
        )

        // Post-first-frame (e.g., error or watchdog reload at 15 min): fresh 12s resolve timeout.
        assertEquals(
            12_000L,
            ottResolveTimeoutMs(firstFrameRendered = true, startElapsedMs = startMs, nowElapsedMs = fifteenMinLaterMs),
        )
        assertTrue(
            canAutoRetryOtt(
                isRecoverable = true,
                autoRetriesUsed = 0,
                hasRenderedFirstFrame = true,
                elapsedMs = fifteenMinLaterMs - startMs,
            )
        )
    }

    @Test
    fun `state ready before first rendered frame keeps startup deadline active`() {
        val startMs = 1_000L
        var firstFrameRendered = false

        // Simulate STATE_READY arriving without onRenderedFirstFrame(): startup deadline stays active.
        assertFalse(firstFrameRendered)
        assertEquals(
            null,
            ottResolveTimeoutMs(
                firstFrameRendered = firstFrameRendered,
                startElapsedMs = startMs,
                nowElapsedMs = startMs + OTT_INITIAL_DEADLINE_MS,
            ),
        )
        assertFalse(
            canAutoRetryOtt(
                isRecoverable = true,
                autoRetriesUsed = 0,
                hasRenderedFirstFrame = firstFrameRendered,
                elapsedMs = OTT_INITIAL_DEADLINE_MS,
            ),
        )

        // Only actual onRenderedFirstFrame() unlocks post-start recovery.
        firstFrameRendered = true
        assertEquals(
            12_000L,
            ottResolveTimeoutMs(
                firstFrameRendered = firstFrameRendered,
                startElapsedMs = startMs,
                nowElapsedMs = startMs + OTT_INITIAL_DEADLINE_MS + 5_000L,
            ),
        )
    }

    @Test
    fun `ott token refresh validates base url and keeps existing token on mismatch`() = runBlocking {
        val base = "https://cdn-a.example/vod/movie.mpd"
        val sameBase = "$base?__hdnea__=st=1~exp=200~hmac=new"
        val diffHost = "https://cdn-b.example/vod/movie.mpd?__hdnea__=st=1~exp=200~hmac=other"
        val diffPath = "https://cdn-a.example/vod/next.mpd?__hdnea__=st=1~exp=200~hmac=other"
        val extract: (String) -> String = { url -> url.substringAfter("__hdnea__=", "") }

        assertEquals("st=1~exp=200~hmac=new", acceptRefreshedOttToken(base, sameBase, extract))
        assertEquals(null, acceptRefreshedOttToken(base, diffHost, extract))
        assertEquals(null, acceptRefreshedOttToken(base, diffPath, extract))

        var token = "st=1~exp=100~hmac=old"
        val responses = ArrayDeque(listOf(diffHost, diffPath, sameBase))
        val updated = mutableListOf<String>()
        val ready = CompletableDeferred<Unit>().apply { complete(Unit) }

        ottTokenRefreshLoop(
            waitForResolvedToken = { ready.await() },
            currentToken = { token },
            extractExpiryEpochSec = { if (it.contains("exp=100")) 100L else 0L },
            nowMs = { 50_000L },
            delayMs = {},
            isPlaybackActive = { true },
            refreshToken = { acceptRefreshedOttToken(base, responses.removeFirst(), extract) },
            onTokenUpdated = { newToken ->
                token = newToken
                updated += newToken
            },
        )

        assertTrue(responses.isEmpty())
        assertEquals(listOf("st=1~exp=200~hmac=new"), updated)
        assertEquals("st=1~exp=200~hmac=new", token)
    }

    @Test
    fun `post-start http 401 and 403 allow one fresh resolve without affecting pre-start or denials`() {
        val http401 = classifyOttErrorCode(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 401, false)
        val http403 = classifyOttErrorCode(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 403, false)
        val drm403 = classifyOttErrorCode(PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED, 403, false)
        val entitlement = OttErrorClassification(OttFailureCategory.ENTITLEMENT_DENIED, isRecoverable = false, httpCode = 403, host = null, causeSummary = "")

        val recovery = OttAuthRecoveryState()
        val resume = OttResumeState()
        val key = ottResumeKey("p1", "movie-1")!!
        resume.capture(key, 900_000L, isSeekable = true, hasEnded = false)

        // Pre-first-frame 401/403 stay non-recoverable and do not consume the allowance.
        assertFalse(recovery.tryConsume(http401, hasRenderedFirstFrame = false))
        assertFalse(recovery.tryConsume(http403, hasRenderedFirstFrame = false))
        assertFalse(recovery.consumed)

        // Explicit DRM/entitlement denials are never retried even after first frame.
        assertFalse(recovery.tryConsume(drm403, hasRenderedFirstFrame = true))
        assertFalse(recovery.tryConsume(entitlement, hasRenderedFirstFrame = true))
        assertFalse(recovery.consumed)

        // First post-start 401 allows exactly one recovery and preserves playback position.
        assertTrue(recovery.tryConsume(http401, hasRenderedFirstFrame = true))
        assertEquals(900_000L, resume.positionToRestore(key, isSeekable = true))
        // Repeated 401/403 cannot trigger another automatic resolve.
        assertFalse(recovery.tryConsume(http401, hasRenderedFirstFrame = true))
        assertFalse(recovery.tryConsume(http403, hasRenderedFirstFrame = true))

        // Resetting for a genuine new attempt re-enables one post-start 403 recovery.
        recovery.reset()
        assertTrue(recovery.tryConsume(http403, hasRenderedFirstFrame = true))
        assertTrue(recovery.inFlight)
        assertFalse(recovery.tryConsume(http403, hasRenderedFirstFrame = true))
    }

    @Test
    fun `failed auth recovery does not cascade into retries and success preserves normal retries`() {
        val http401 = classifyOttErrorCode(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 401, false)
        val http403 = classifyOttErrorCode(PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS, 403, false)

        // 1. Auth recovery followed by NetworkFailure / UpstreamUnavailable / RateLimited: no further resolve.
        for (label in listOf("NetworkFailure", "UpstreamUnavailable", "RateLimited")) {
            val recovery = OttAuthRecoveryState()
            assertTrue("$label should allow initial 401 recovery", recovery.tryConsume(http401, hasRenderedFirstFrame = true))
            assertTrue("$label should mark attempt inFlight", recovery.inFlight)
            assertFalse("$label must not cascade into ordinary retry", recovery.shouldRetryPostStartFailure(recoverable = true, retriesUsed = 0))
            assertFalse("$label should clear inFlight after failure", recovery.inFlight)
            assertTrue("$label must keep allowance consumed", recovery.consumed)
            assertFalse("$label must reject repeated 401/403", recovery.tryConsume(http403, hasRenderedFirstFrame = true))
        }

        // 2. Successful auth recovery clears inFlight while keeping consumed; ordinary network failures still retry.
        val afterSuccess = OttAuthRecoveryState()
        assertTrue(afterSuccess.tryConsume(http401, hasRenderedFirstFrame = true))
        assertTrue(afterSuccess.finishAttempt())
        assertFalse(afterSuccess.inFlight)
        assertTrue(afterSuccess.consumed)
        assertTrue(afterSuccess.shouldRetryPostStartFailure(recoverable = true, retriesUsed = 0))
        assertTrue(afterSuccess.shouldRetryPostStartFailure(recoverable = true, retriesUsed = 2))
        assertFalse(afterSuccess.shouldRetryPostStartFailure(recoverable = true, retriesUsed = 3))
        assertFalse(afterSuccess.tryConsume(http403, hasRenderedFirstFrame = true))

        // 3. Manual Retry reset clears both consumed and inFlight so a new attempt gets one recovery again.
        afterSuccess.reset()
        assertFalse(afterSuccess.consumed)
        assertFalse(afterSuccess.inFlight)
        assertTrue(afterSuccess.tryConsume(http403, hasRenderedFirstFrame = true))
        assertTrue(afterSuccess.inFlight)
    }

    @Test
    fun `WarmPlayer adopt releases idle warm player blocks prepare and clears cleanly on closed`() {
        var warmReleases = 0
        var ottReleases = 0
        fun fakeExo(onRelease: () -> Unit): androidx.media3.exoplayer.ExoPlayer =
            java.lang.reflect.Proxy.newProxyInstance(
                androidx.media3.exoplayer.ExoPlayer::class.java.classLoader,
                arrayOf(androidx.media3.exoplayer.ExoPlayer::class.java),
            ) { _, method, _ ->
                if (method.name == "release") onRelease()
                when (method.returnType) {
                    Boolean::class.javaPrimitiveType -> false
                    Int::class.javaPrimitiveType -> 0
                    Long::class.javaPrimitiveType -> 0L
                    Float::class.javaPrimitiveType -> 0f
                    else -> null
                }
            } as androidx.media3.exoplayer.ExoPlayer

        val warmBuilt = JioExoPlayerFactory.Built(fakeExo { warmReleases++ }, preloader = null, dialogue = DialogueAudioProcessor())
        val ottBuilt = JioExoPlayerFactory.Built(fakeExo { ottReleases++ }, preloader = null, dialogue = DialogueAudioProcessor())
        val builtField = WarmPlayer::class.java.getDeclaredField("built").apply { isAccessible = true }
        val playingField = WarmPlayer::class.java.getDeclaredField("playing").apply { isAccessible = true }
        val configField = WarmPlayer::class.java.getDeclaredField("config").apply { isAccessible = true }
        try {
            builtField.set(WarmPlayer, warmBuilt)
            playingField.set(WarmPlayer, null)

            // Adopting OTT releases the idle warm player and records OTT as active.
            assertTrue(WarmPlayer.adopt(ottBuilt) === ottBuilt)
            assertEquals(1, warmReleases)
            assertEquals(0, ottReleases)
            assertEquals(null, builtField.get(WarmPlayer))
            assertTrue(playingField.get(WarmPlayer) === ottBuilt)

            // WarmPlayer.prepare must bail out while OTT owns playing (checked before accessing Context).
            val fakeConfig = WarmPlayer.Config(tunneling = false, hardwareOnly = true, bufferSec = 15, fastZapMode = "auto")
            val fakeContext = object : android.content.ContextWrapper(null) {}
            assertFalse(WarmPlayer.prepare(fakeContext, fakeConfig, "auto", "en"))

            // Closing a stale warm player is a no-op; closing OTT clears playing without releasing OTT.
            WarmPlayer.closed(warmBuilt)
            assertTrue(playingField.get(WarmPlayer) === ottBuilt)
            WarmPlayer.closed(ottBuilt)
            assertEquals(null, playingField.get(WarmPlayer))
            assertEquals(0, ottReleases)

            // Subsequent release does not double-release the already freed warm player.
            WarmPlayer.release()
            assertEquals(1, warmReleases)
        } finally {
            builtField.set(WarmPlayer, null)
            playingField.set(WarmPlayer, null)
            configField.set(WarmPlayer, null)
        }
    }
}
