package com.fenyx.jtv.ui.player

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
}
