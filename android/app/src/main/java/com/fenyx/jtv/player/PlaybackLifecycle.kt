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
import java.util.concurrent.atomic.AtomicLong

/**
 * Logical playback target identity decoupled from ExoPlayer instance, UI wrappers, and prefs state.
 * Changing any field here represents a genuine navigation/target change; recomposition alone does not.
 */
sealed interface PlaybackTargetKey {
    data class Ott(
        val providerId: String,
        val itemId: String,
        val streamType: String,
    ) : PlaybackTargetKey

    data class LiveOrCatchup(
        val channelId: String,
        val catchupSrno: String? = null,
    ) : PlaybackTargetKey
}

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

enum class BufferingKind {
    INITIAL,
    USER_SEEK,
    NETWORK_REBUFFER,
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
 * Classifies a buffering spell as initial startup, user-initiated seek, or genuine network rebuffer.
 */
fun classifyBuffering(hasRenderedFirstFrame: Boolean, seekPending: Boolean): BufferingKind = when {
    !hasRenderedFirstFrame -> BufferingKind.INITIAL
    seekPending -> BufferingKind.USER_SEEK
    else -> BufferingKind.NETWORK_REBUFFER
}

/**
 * Lightweight debug-only monotonic timing recorder for playback startup, seeking, and rebuffering.
 * Never logs URLs, tokens, cookies, headers, or DRM payloads.
 */
@UnstableApi
class TvPlayerPerf(
    private val enabled: Boolean = true,
    private val clockMs: () -> Long = { SystemClock.elapsedRealtime() },
) {
    private val sessionSeq = AtomicLong(0L)
    private var currentSessionId: String = "s-0"
    private var clickOriginMs: Long = 0L
    private var entryStartMs: Long = 0L
    private var resolveStartMs: Long = 0L
    private var resolveEndMs: Long = 0L
    private var prepareStartMs: Long = 0L
    private var drmStartMs: Long = 0L
    private var drmEndMs: Long = 0L
    private var manifestDoneMs: Long = 0L
    private var decoderInitMs: Long = 0L
    private var firstFrameMs: Long = 0L
    private var bufferingStartMs: Long = 0L
    private var activeBufferingKind: BufferingKind? = null
    private var seekPending: Boolean = false
    private var rebufferCount: Int = 0
    private var rebufferTotalMs: Long = 0L
    private var seekBufferCount: Int = 0
    private var watchdogCount: Int = 0
    private var streamKind: String = "live"
    private var hasRenderedFirstFrame: Boolean = false

    fun startSession(kind: String, clickElapsedMs: Long = 0L) {
        val now = clockMs()
        currentSessionId = "s-${sessionSeq.incrementAndGet()}"
        entryStartMs = now
        clickOriginMs = if (clickElapsedMs in 1..now) clickElapsedMs else now
        resolveStartMs = 0L
        resolveEndMs = 0L
        prepareStartMs = 0L
        drmStartMs = 0L
        drmEndMs = 0L
        manifestDoneMs = 0L
        decoderInitMs = 0L
        firstFrameMs = 0L
        bufferingStartMs = 0L
        activeBufferingKind = null
        seekPending = false
        rebufferCount = 0
        rebufferTotalMs = 0L
        seekBufferCount = 0
        watchdogCount = 0
        streamKind = kind
        hasRenderedFirstFrame = false
        log("session_start sid=$currentSessionId kind=$kind clickToEntryMs=${now - clickOriginMs}")
    }

    fun markResolveStarted() {
        resolveStartMs = clockMs()
    }

    fun markResolveFinished(success: Boolean) {
        resolveEndMs = clockMs()
        val resolveMs = if (resolveStartMs > 0L) resolveEndMs - resolveStartMs else -1L
        val entryToResolveMs = if (entryStartMs > 0L) resolveEndMs - entryStartMs else -1L
        log("resolve_done sid=$currentSessionId kind=$streamKind ok=$success resolveMs=$resolveMs entryToResolveMs=$entryToResolveMs")
    }

    fun markPrepareCalled() {
        prepareStartMs = clockMs()
        val entryToPrepareMs = if (entryStartMs > 0L) prepareStartMs - entryStartMs else -1L
        log("prepare_called sid=$currentSessionId kind=$streamKind entryToPrepareMs=$entryToPrepareMs")
    }

    fun markSeekStarted() {
        seekPending = true
    }

    fun onBufferingChanged(buffering: Boolean) {
        val now = clockMs()
        if (buffering) {
            if (bufferingStartMs == 0L) {
                bufferingStartMs = now
                activeBufferingKind = classifyBuffering(hasRenderedFirstFrame, seekPending)
            }
        } else if (bufferingStartMs > 0L) {
            val dur = (now - bufferingStartMs).coerceAtLeast(0L)
            val kind = activeBufferingKind ?: BufferingKind.INITIAL
            bufferingStartMs = 0L
            activeBufferingKind = null
            when (kind) {
                BufferingKind.INITIAL -> {
                    log("initial_buffering_end sid=$currentSessionId durMs=$dur")
                }
                BufferingKind.USER_SEEK -> {
                    seekPending = false
                    seekBufferCount++
                    log("seek_buffering_end sid=$currentSessionId count=$seekBufferCount durMs=$dur")
                }
                BufferingKind.NETWORK_REBUFFER -> {
                    rebufferCount++
                    rebufferTotalMs += dur
                    log("rebuffer_end sid=$currentSessionId kind=network count=$rebufferCount durMs=$dur totalRebufferMs=$rebufferTotalMs")
                }
            }
        }
    }

    fun markWatchdog(reason: String) {
        watchdogCount++
        val sincePrepare = if (prepareStartMs > 0L) clockMs() - prepareStartMs else -1L
        log("watchdog_trigger sid=$currentSessionId count=$watchdogCount reason=$reason sincePrepareMs=$sincePrepare")
    }

    fun markRetryStart(attempt: Int) {
        val sinceEntry = if (entryStartMs > 0L) clockMs() - entryStartMs else -1L
        log("retry_start sid=$currentSessionId kind=$streamKind attempt=$attempt sinceEntryMs=$sinceEntry")
    }

    fun markFailed(reason: String) {
        val sinceEntry = if (entryStartMs > 0L) clockMs() - entryStartMs else -1L
        log("playback_failed sid=$currentSessionId kind=$streamKind reason=$reason sinceEntryMs=$sinceEntry")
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
                log("manifest_loaded sid=$currentSessionId kind=$streamKind sincePrepareMs=$sincePrepare loadMs=${loadEventInfo.loadDurationMs}")
            }
        }

        @Suppress("OVERRIDE_DEPRECATION")
        override fun onDrmSessionAcquired(eventTime: AnalyticsListener.EventTime, state: Int) {
            if (drmStartMs == 0L) {
                drmStartMs = clockMs()
                log("drm_session_acquired sid=$currentSessionId kind=$streamKind")
            }
        }

        override fun onDrmKeysLoaded(eventTime: AnalyticsListener.EventTime) {
            if (drmEndMs == 0L) {
                drmEndMs = clockMs()
                val drmMs = if (drmStartMs > 0L) drmEndMs - drmStartMs else -1L
                log("drm_keys_loaded sid=$currentSessionId kind=$streamKind drmMs=$drmMs")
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
                log("video_decoder_init sid=$currentSessionId kind=$streamKind decoder=$decoderName initMs=$initializationDurationMs")
            }
        }

        override fun onVideoInputFormatChanged(
            eventTime: AnalyticsListener.EventTime,
            format: Format,
            decoderReuseEvaluation: DecoderReuseEvaluation?,
        ) {
            log("video_format sid=$currentSessionId kind=$streamKind ${format.width}x${format.height} bitrate=${format.bitrate} fps=${format.frameRate}")
        }

        override fun onPositionDiscontinuity(
            eventTime: AnalyticsListener.EventTime,
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                markSeekStarted()
            }
        }

        override fun onRenderedFirstFrame(
            eventTime: AnalyticsListener.EventTime,
            output: Any,
            renderTimeMs: Long,
        ) {
            if (!hasRenderedFirstFrame) {
                hasRenderedFirstFrame = true
                seekPending = false
                firstFrameMs = clockMs()
                val clickToFirstFrameMs = if (clickOriginMs > 0L) firstFrameMs - clickOriginMs else -1L
                val entryToFirstFrameMs = if (entryStartMs > 0L) firstFrameMs - entryStartMs else -1L
                val prepareToFirstFrameMs = if (prepareStartMs > 0L) firstFrameMs - prepareStartMs else -1L
                val resolveMs = if (resolveStartMs > 0L && resolveEndMs > 0L) resolveEndMs - resolveStartMs else -1L
                log(
                    "first_frame sid=$currentSessionId kind=$streamKind " +
                        "clickToFirstFrameMs=$clickToFirstFrameMs entryToFirstFrameMs=$entryToFirstFrameMs " +
                        "prepareToFirstFrameMs=$prepareToFirstFrameMs resolveMs=$resolveMs",
                )
            }
        }

        override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: PlaybackException) {
            log("player_error sid=$currentSessionId kind=$streamKind code=${error.errorCodeName}")
        }
    }

    private fun log(msg: String) {
        if (enabled) {
            runCatching { Log.d("TvPlayerPerf", msg) }
        }
    }
}
