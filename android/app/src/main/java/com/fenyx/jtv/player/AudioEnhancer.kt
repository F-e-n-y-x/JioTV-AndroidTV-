package com.fenyx.jtv.player

import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.util.Log

/**
 * Effects attached to the player's audio session.
 *
 * **Auto volume** (the player option) evens out loudness:
 * - Android 9+: [DynamicsProcessing] — a one-band compressor (loud adverts and shouting come down,
 *   quiet dialogue is lifted by make-up gain) followed by a limiter, so nothing clips.
 * - Older Android, or a device whose audio HAL refuses DynamicsProcessing: [LoudnessEnhancer] lifts
 *   the level by ~5 dB behind its built-in limiter, as before.
 *
 * Voice Boost adds no gain here: [DialogueAudioProcessor] matches its own output loudness to its input.
 * Everything is guarded: effects are device-dependent and must never crash or stop playback.
 */
class AudioEnhancer {

    enum class Mode { OFF, LIFT, COMPRESSOR }

    private val TAG = "AudioEnhancer"
    private var loudness: LoudnessEnhancer? = null
    private var dynamics: DynamicsProcessing? = null

    /** @param voiceBoost 0=off … 4=max (handled by [DialogueAudioProcessor]; kept for the call site) */
    fun apply(sessionId: Int, normalize: Boolean, voiceBoost: Int) {
        release()
        if (sessionId <= 0) return // 0 == C.AUDIO_SESSION_ID_UNSET / global mix — skip

        var mode = mode(normalize, Build.VERSION.SDK_INT)
        if (mode == Mode.COMPRESSOR) {
            dynamics = createCompressor(sessionId)
            if (dynamics == null) mode = Mode.LIFT
        }

        // ALWAYS attach the LoudnessEnhancer (at 0 mB when it isn't the one lifting). Two reasons:
        //  1) 0 mB is inaudible, so there's no downside.
        //  2) On several Amlogic/MediaTek TV boxes the AudioTrack backing our explicit audio session id
        //     doesn't actually start on the first stream — playback sits in STATE_BUFFERING forever —
        //     until an AudioEffect is bound to that session. Attaching a LoudnessEnhancer here kicks it
        //     alive. This is exactly why toggling "Voice Boost" by hand used to "fix" a stuck first
        //     playback right after setup: it was the first thing that ever bound an effect to the
        //     session. Doing it unconditionally at startup means the user never has to.
        val gainMb = if (mode == Mode.LIFT) LIFT_MB else 0
        try {
            loudness = LoudnessEnhancer(sessionId).apply {
                setTargetGain(gainMb)
                enabled = true
            }
            Log.d(TAG, "Session $sessionId: auto volume $mode, LoudnessEnhancer ${gainMb}mB")
        } catch (e: Throwable) {
            Log.w(TAG, "LoudnessEnhancer unavailable", e)
            loudness = null
        }
    }

    /** The compressor + limiter, or null when the device refuses it. */
    private fun createCompressor(sessionId: Int): DynamicsProcessing? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        return try {
            val config = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                CHANNELS,
                /* preEqInUse = */ false, 0,
                /* mbcInUse = */ true, 1,
                /* postEqInUse = */ false, 0,
                /* limiterInUse = */ true,
            ).build()
            DynamicsProcessing(0, sessionId, config).apply {
                // One full-range band. Threshold -24 dBFS at 3:1 with a soft 6 dB knee: speech mostly sits
                // below it and is left alone, adverts and action peaks above it are pulled down. Attack
                // 5 ms catches the start of a loud jump; release 150 ms recovers without "pumping" between
                // words. +6 dB make-up gain brings quiet dialogue up.
                setMbcBandAllChannelsTo(0, DynamicsProcessing.MbcBand(
                    true, 20_000f,
                    /* attackTime = */ 5f, /* releaseTime = */ 150f,
                    /* ratio = */ 3f, /* threshold = */ -24f, /* kneeWidth = */ 6f,
                    /* noiseGateThreshold = */ -90f, /* expanderRatio = */ 1f,
                    /* preGain = */ 0f, /* postGain = */ 6f,
                ))
                // Brick-wall-ish limiter just under full scale so the make-up gain never clips.
                setLimiterAllChannelsTo(DynamicsProcessing.Limiter(
                    true, true, 0,
                    /* attackTime = */ 1f, /* releaseTime = */ 60f,
                    /* ratio = */ 10f, /* threshold = */ -1f, /* postGain = */ 0f,
                ))
                enabled = true
            }
        } catch (e: Throwable) {
            Log.w(TAG, "DynamicsProcessing unavailable, using the loudness lift", e)
            null
        }
    }

    fun release() {
        try { dynamics?.release() } catch (_: Throwable) {}
        dynamics = null
        try { loudness?.release() } catch (_: Throwable) {}
        loudness = null
    }

    companion object {
        /** Older "Auto volume": +5 dB through LoudnessEnhancer. */
        private const val LIFT_MB = 500

        /** Stereo; the AllChannels setters apply the same band and limiter to each. */
        private const val CHANNELS = 2

        fun mode(normalize: Boolean, sdk: Int): Mode = when {
            !normalize -> Mode.OFF
            sdk >= 28 -> Mode.COMPRESSOR
            else -> Mode.LIFT
        }
    }
}
