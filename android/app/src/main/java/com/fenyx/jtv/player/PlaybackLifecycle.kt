package com.fenyx.jtv.player

import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData

/**
 * Explicit playback lifecycle states so UI/watchdogs distinguish stream URL resolution
 * from Media3 buffering and active playback.
 */
enum class PlaybackLifecycleState {
    IDLE,
    RESOLVING_URL,
    PREPARING_MEDIA_SOURCE,
    ACQUIRING_DRM,
    INITIAL_BUFFERING,
    PLAYING,
    REBUFFERING,
    FAILED,
}

/**
 * Watchdog audio kicks and stream re-fetches are only valid once Media3 has started
 * buffering a prepared media source, never while URL resolution is still in flight.
 */
fun shouldWatchdogRun(
    state: PlaybackLifecycleState,
    isBuffering: Boolean,
    hasChannel: Boolean,
    hasError: Boolean,
    userPaused: Boolean,
): Boolean =
    hasChannel &&
        !hasError &&
        !userPaused &&
        isBuffering &&
        (state == PlaybackLifecycleState.INITIAL_BUFFERING || state == PlaybackLifecycleState.REBUFFERING)

/**
 * Lightweight debug-only monotonic timing recorder for playback startup and rebuffering.
 * Never logs URLs, tokens, cookies, headers, or DRM payloads.
 */
@UnstableApi
class TvPlayerPerf(
    private val enabled: Boolean = true,
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private var sessionStartMs: Long = 0L
    private var resolveStartMs: Long = 0L
    private var resolveEndMs: Long = 0L
    private var prepareStartMs: Long = 0L
    private var drmStartMs: Long = 0L
    private var drmEndMs: Long = 0L
    private var manifestDoneMs: Long = 0L
    private var decoderInitMs: Long = 0L
    private var firstFrameMs: Long = 0L
    private var rebufferStartMs: Long = 0L
    private var rebufferCount: Int = 0
    private var rebufferTotalMs: Long = 0L
    private var watchdogCount: Int = 0
    private var streamKind: String = "live"
    private var hasRenderedFirstFrame: Boolean = false

    fun startSession(kind: String, clickElapsedMs: Long = 0L) {
        val now = clockMs()
        sessionStartMs = if (clickElapsedMs in 1..now) clickElapsedMs else now
        resolveStartMs = now
        resolveEndMs = 0L
        prepareStartMs = 0L
        drmStartMs = 0L
        drmEndMs = 0L
        manifestDoneMs = 0L
        decoderInitMs = 0L
        firstFrameMs = 0L
        rebufferStartMs = 0L
        rebufferCount = 0
        rebufferTotalMs = 0L
        watchdogCount = 0
        streamKind = kind
        hasRenderedFirstFrame = false
        log("session_start kind=$kind clickToEntryMs=${now - sessionStartMs}")
    }

    fun markResolveFinished(success: Boolean) {
        resolveEndMs = clockMs()
        val resolveMs = if (resolveStartMs > 0L) resolveEndMs - resolveStartMs else -1L
        log("resolve_done kind=$streamKind ok=$success resolveMs=$resolveMs")
    }

    fun markPrepareCalled() {
        prepareStartMs = clockMs()
        val totalMs = if (sessionStartMs > 0L) prepareStartMs - sessionStartMs else -1L
        log("prepare_called kind=$streamKind sinceEntryMs=$totalMs")
    }

    fun onBufferingChanged(buffering: Boolean) {
        val now = clockMs()
        if (buffering && hasRenderedFirstFrame) {
            if (rebufferStartMs == 0L) {
                rebufferStartMs = now
                rebufferCount++
            }
        } else if (!buffering && rebufferStartMs > 0L) {
            val dur = (now - rebufferStartMs).coerceAtLeast(0L)
            rebufferTotalMs += dur
            rebufferStartMs = 0L
            log("rebuffer_end count=$rebufferCount durMs=$dur totalRebufferMs=$rebufferTotalMs")
        }
    }

    fun markWatchdog(reason: String) {
        watchdogCount++
        val sincePrepare = if (prepareStartMs > 0L) clockMs() - prepareStartMs else -1L
        log("watchdog_trigger count=$watchdogCount reason=$reason sincePrepareMs=$sincePrepare")
    }

    fun markRetryStart(attempt: Int) {
        val sinceEntry = if (sessionStartMs > 0L) clockMs() - sessionStartMs else -1L
        log("retry_start kind=$streamKind attempt=$attempt sinceEntryMs=$sinceEntry")
    }

    fun markFailed(reason: String) {
        val sinceEntry = if (sessionStartMs > 0L) clockMs() - sessionStartMs else -1L
        log("playback_failed kind=$streamKind reason=$reason sinceEntryMs=$sinceEntry")
    }

    fun createAnalyticsListener(): AnalyticsListener = object : AnalyticsListener {
        override fun onLoadCompleted(
            eventTime: AnalyticsListener.EventTime,
            loadEventInfo: LoadEventInfo,
            mediaLoadData: MediaLoadData,
        ) {
            if (mediaLoadData.dataType == C.DATA_TYPE_MANIFEST && manifestDoneMs == 0L) {
                manifestDoneMs = clockMs()
                val sincePrepare = if (prepareStartMs > 0L) manifestDoneMs - prepareStartMs else -1L
                log("manifest_loaded kind=$streamKind sincePrepareMs=$sincePrepare loadMs=${loadEventInfo.loadDurationMs}")
            }
        }

        override fun onDrmSessionAcquired(eventTime: AnalyticsListener.EventTime, state: Int) {
            if (drmStartMs == 0L) {
                drmStartMs = clockMs()
                log("drm_session_acquired kind=$streamKind")
            }
        }

        override fun onDrmKeysLoaded(eventTime: AnalyticsListener.EventTime) {
            if (drmEndMs == 0L) {
                drmEndMs = clockMs()
                val drmMs = if (drmStartMs > 0L) drmEndMs - drmStartMs else -1L
                log("drm_keys_loaded kind=$streamKind drmMs=$drmMs")
            }
        }

        override fun onVideoDecoderInitialized(
            eventTime: AnalyticsListener.EventTime,
            decoderName: String,
            initializedTimestampMs: Long,
            initializationDurationMs: Long,
        ) {
            if (decoderInitMs == 0L) {
                decoderInitMs = clockMs()
                log("video_decoder_init kind=$streamKind decoder=$decoderName initMs=$initializationDurationMs")
            }
        }

        override fun onVideoInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) {
            log("video_format kind=$streamKind ${format.width}x${format.height} bitrate=${format.bitrate}")
        }

        override fun onRenderedFirstFrame(
            eventTime: AnalyticsListener.EventTime,
            output: Any,
            renderTimeMs: Long,
        ) {
            if (!hasRenderedFirstFrame) {
                hasRenderedFirstFrame = true
                firstFrameMs = clockMs()
                val ttffEntry = if (sessionStartMs > 0L) firstFrameMs - sessionStartMs else -1L
                val ttffPrepare = if (prepareStartMs > 0L) firstFrameMs - prepareStartMs else -1L
                val resolveMs = if (resolveStartMs > 0L && resolveEndMs > 0L) resolveEndMs - resolveStartMs else -1L
                log("first_frame kind=$streamKind ttffEntryMs=$ttffEntry ttffPrepareMs=$ttffPrepare resolveMs=$resolveMs")
            }
        }

        override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: PlaybackException) {
            log("player_error kind=$streamKind code=${error.errorCodeName}")
        }
    }

    private fun log(msg: String) {
        if (enabled) {
            runCatching { Log.d("TvPlayerPerf", msg) }
        }
    }
}
