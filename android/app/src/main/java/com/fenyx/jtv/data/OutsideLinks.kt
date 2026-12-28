package com.fenyx.jtv.data

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** What a quick manifest check said about a stream link. */
internal enum class Verdict {
    /** Answered 2xx with an HLS/DASH manifest. */
    ALIVE,
    /** Answered HTTP 4xx/5xx, 2xx with something that isn't a manifest, or the connection failed. */
    DEAD,
    /** Didn't answer in time (or an odd status): proves nothing either way. */
    UNKNOWN,
}

/**
 * One probe's result. [code] is the HTTP status (0 when there was none); [networkError] is set when the
 * host couldn't be reached at all (refused, DNS, TLS), as opposed to merely being slow.
 */
internal data class ProbeOutcome(
    val verdict: Verdict,
    val code: Int = 0,
    val networkError: Boolean = false,
    val latencyMs: Long = -1L,
) {
    /** A relay-wide failure (5xx or unreachable) rather than one missing stream (404). */
    val blamesHost: Boolean get() = verdict == Verdict.DEAD && (networkError || code >= 500)

    /**
     * For Jio's own CDN a connection failure proves nothing about DASH vs HLS (both come from Jio), so
     * it must never be learned as "this format is dead".
     */
    fun forJio(): Verdict = if (networkError) Verdict.UNKNOWN else verdict
}

internal object LinkProbe {
    fun hostOf(url: String): String? =
        runCatching { java.net.URI(url).host?.lowercase()?.takeIf { it.isNotEmpty() } }.getOrNull()

    fun looksLikeManifest(head: String): Boolean {
        val t = head.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        return t.startsWith("#EXTM3U") || t.startsWith("<?xml") || t.startsWith("<MPD")
    }

    fun classify(code: Int, head: String): ProbeOutcome = when {
        code >= 400 -> ProbeOutcome(Verdict.DEAD, code)
        code in 200..299 -> ProbeOutcome(if (looksLikeManifest(head)) Verdict.ALIVE else Verdict.DEAD, code)
        else -> ProbeOutcome(Verdict.UNKNOWN, code)
    }

    /** A timeout is "unknown" (slow is not dead); anything else that kept us from an answer is dead. */
    fun classifyError(e: IOException): ProbeOutcome =
        if (e is InterruptedIOException) ProbeOutcome(Verdict.UNKNOWN)
        else ProbeOutcome(Verdict.DEAD, networkError = true)

    /**
     * Fetches the first bytes of [url] on the shared OkHttp client (the pooled connection is reused by
     * the player's own request right after) and classifies them. Cancelling the coroutine cancels the
     * call, so a racing caller can stop waiting on it. [timeoutMs] bounds the whole call.
     */
    suspend fun probe(url: String, headers: Map<String, String>, timeoutMs: Long): ProbeOutcome {
        val req = try {
            Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()
        } catch (e: IllegalArgumentException) {
            return ProbeOutcome(Verdict.DEAD)
        }
        val startedNs = System.nanoTime()
        val call = Net.client.newBuilder()
            .callTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .build()
            .newCall(req)
        return suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    val ms = (System.nanoTime() - startedNs) / 1_000_000L
                    if (cont.isActive) cont.resume(classifyError(e).copy(latencyMs = ms))
                }

                override fun onResponse(call: Call, response: Response) {
                    val outcome = try {
                        response.use { resp ->
                            val head = if (resp.isSuccessful) {
                                resp.body?.source()?.let { src ->
                                    src.request(256)
                                    val buf = src.buffer
                                    String(buf.readByteArray(minOf(256L, buf.size)), Charsets.UTF_8)
                                }.orEmpty()
                            } else ""
                            classify(resp.code, head)
                        }
                    } catch (e: IOException) {
                        classifyError(e)
                    }
                    val ms = (System.nanoTime() - startedNs) / 1_000_000L
                    if (cont.isActive) cont.resume(outcome.copy(latencyMs = ms))
                }
            })
        }
    }
}

/**
 * Lightweight rolling latency tracker (EWMA) per stream source key ("jio" or relay host).
 * Used to prefer whichever live source is responding faster for a channel.
 */
internal object SourceLatency {
    private val ewmaMs = java.util.concurrent.ConcurrentHashMap<String, Long>()

    fun record(source: String, latencyMs: Long) {
        if (source.isBlank() || latencyMs < 0L) return
        val key = source.lowercase()
        ewmaMs.compute(key) { _, prev ->
            if (prev == null) latencyMs else (prev * 7L + latencyMs * 3L) / 10L
        }
    }

    fun get(source: String): Long? = if (source.isBlank()) null else ewmaMs[source.lowercase()]

    /** Returns true if [a] has a recorded latency meaningfully faster than [b] (by >= 40ms). */
    fun isFaster(a: String, b: String, marginMs: Long = 40L): Boolean {
        val la = get(a) ?: return false
        val lb = get(b) ?: return false
        return la + marginMs < lb
    }

    fun clear() = ewmaMs.clear()
}

/**
 * Outside (third-party) stream links found dead, per relay host and per channel, with when each was
 * marked. Kept on disk (`dead_links.tsv`, lines `host|ch<TAB>key<TAB>markedAtMs`) so a relay that is down
 * is skipped by every channel on it, also after an app restart, until the mark runs out.
 * Not thread-safe by itself: the caller synchronizes.
 */
internal class DeadLinkStore(private val hostTtlMs: Long, private val channelTtlMs: Long) {
    private val hosts = LinkedHashMap<String, Long>()
    private val channels = LinkedHashMap<String, Long>()

    private fun fresh(at: Long?, ttl: Long, now: Long) = at != null && now - at in 0 until ttl

    fun isDead(channelId: String, host: String?, now: Long): Boolean =
        fresh(channels[channelId], channelTtlMs, now) || (host != null && fresh(hosts[host], hostTtlMs, now))

    /** When [host] was marked dead, null when it isn't (or the mark ran out). */
    fun hostMarkedAt(host: String, now: Long): Long? = hosts[host]?.takeIf { fresh(it, hostTtlMs, now) }

    fun markHost(host: String, now: Long) { hosts[host] = now }
    fun markChannel(channelId: String, now: Long) { channels[channelId] = now }

    /** Drops both marks; true when there was one. */
    fun clear(channelId: String, host: String?): Boolean {
        val a = channels.remove(channelId) != null
        val b = host != null && hosts.remove(host) != null
        return a || b
    }

    fun clearChannel(channelId: String): Boolean = channels.remove(channelId) != null

    fun serialize(now: Long): String = buildString {
        hosts.forEach { (k, at) -> if (fresh(at, hostTtlMs, now)) append("host\t").append(k).append('\t').append(at).append('\n') }
        channels.forEach { (k, at) -> if (fresh(at, channelTtlMs, now)) append("ch\t").append(k).append('\t').append(at).append('\n') }
    }

    fun load(text: String, now: Long) {
        text.lineSequence().forEach { line ->
            val p = line.split('\t')
            if (p.size != 3 || p[1].isEmpty()) return@forEach
            val at = p[2].toLongOrNull() ?: return@forEach
            when (p[0]) {
                "host" -> if (fresh(at, hostTtlMs, now)) hosts[p[1]] = at
                "ch" -> if (fresh(at, channelTtlMs, now)) channels[p[1]] = at
            }
        }
    }
}

/** Where a DASH/HLS choice is remembered: on disk (24 h), for this app session only, or not at all. */
internal enum class Remember { DISK, SESSION, NONE }

internal data class LiveModeChoice(val useMpd: Boolean, val remember: Remember)

/**
 * Picks DASH or HLS for a live Jio channel from the two manifest probes ([mpd] / [hls] null = that URL is
 * absent). Only a definite answer is saved to disk: a DASH that merely didn't answer used to be learned
 * as "mpd" for 24 h, and the channel then hung on it every time (slow 9X channels). Null = both dead.
 */
internal fun chooseLiveMode(mpd: Verdict?, hls: Verdict?): LiveModeChoice? = when {
    mpd == Verdict.ALIVE -> LiveModeChoice(true, Remember.DISK)
    hls == Verdict.ALIVE -> LiveModeChoice(false, if (mpd == null || mpd == Verdict.DEAD) Remember.DISK else Remember.SESSION)
    mpd == Verdict.UNKNOWN -> LiveModeChoice(true, Remember.NONE)
    hls == Verdict.UNKNOWN -> LiveModeChoice(false, Remember.SESSION)
    else -> null
}

/** A live Zee-network channel plays DASH only when its HLS is definitely dead ([hls]); a slow answer keeps HLS. */
internal fun zeeUsesDash(hasDash: Boolean, hls: Verdict): Boolean = hasDash && hls == Verdict.DEAD
