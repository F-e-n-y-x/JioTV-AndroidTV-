package com.fenyx.jtv.ui.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/** A channel that has shown nothing this long after the zap (or Retry) stops loading and says so. */
internal const val ZapDeadlineMs = 25_000L

/** One stream-address request (outside link + Jio's geturl) may take this long, then it counts as failed. */
internal const val StreamFetchTimeoutMs = 12_000L

class StreamFetchTimeoutException(ms: Long) : Exception("No stream address after ${ms / 1000} s")

/** Where [fetchWithin] runs the request, so a thread stuck in a blocking read can't hold the caller. */
private val fetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/**
 * Runs [block] (a stream-address request) for at most [ms]. A timeout, or an exception, comes back as a
 * failed Result, so the player treats it like any other failed load. The request runs apart from the
 * caller: Jio's requests block their thread (HttpURLConnection) and would otherwise hold the caller
 * past the timeout. Cancelling the caller (a zap) still cancels the request.
 */
internal suspend fun <T> fetchWithin(ms: Long, block: suspend () -> Result<T>): Result<T> {
    val job = fetchScope.async { block() }
    return try {
        withTimeoutOrNull(ms) { job.await() } ?: run {
            job.cancel()
            Result.failure(StreamFetchTimeoutException(ms))
        }
    } catch (e: CancellationException) {
        job.cancel()
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}
