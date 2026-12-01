package com.fenyx.jtv.player

import android.app.ActivityManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.hardware.display.DisplayManager
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.os.Build
import android.util.Log
import android.view.Display
import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultLivePlaybackSpeedControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter

data class DecoderCapability(
    val mimeType: String,
    val name: String,
    val isHardware: Boolean,
    val maxWidth: Int,
    val maxHeight: Int,
    val adaptive: Boolean,
    val secure: Boolean = false,
)

data class VideoCapCeiling(
    val maxDecodeWidth: Int,
    val maxDecodeHeight: Int,
    val displayWidth: Int,
    val displayHeight: Int,
    val supports4kDecode: Boolean,
    val supportsSecureDecode: Boolean,
    val isLowRamDevice: Boolean,
    val supportedCodecs: Set<String>,
)

@UnstableApi
object JioExoPlayerFactory {

    /**
     * Mid-tier initial bandwidth estimate (1.5 Mbps): starts playback quickly at ~480p/720p
     * without saturating weak MediaTek TV decoders or slow connections on the top rung,
     * then adapts upward smoothly as measured throughput and buffer allow.
     */
    private const val INITIAL_VIDEO_BITRATE_ESTIMATE = 1_500_000L
    private const val LOW_RAM_BYTES_THRESHOLD = 2_147_483_648L // 2 GiB

    @Volatile
    private var cachedCeiling: VideoCapCeiling? = null

    internal fun computeVideoCapCeiling(
        displayWidth: Int,
        displayHeight: Int,
        codecCaps: List<DecoderCapability>,
        isLowRamDevice: Boolean = false,
    ): VideoCapCeiling {
        val hwCodecs = codecCaps.filter { it.isHardware && it.maxWidth > 0 && it.maxHeight > 0 }
        // Keep decoding capability independent from display output resolution: a 720p panel
        // with a 1080p hardware decoder should still be allowed to decode 1080p streams.
        val hwMaxW = (hwCodecs.maxOfOrNull { it.maxWidth } ?: 1920).coerceAtLeast(854)
        val hwMaxH = (hwCodecs.maxOfOrNull { it.maxHeight } ?: 1080).coerceAtLeast(480)
        val supports4kDecode = hwMaxW >= 3840 && hwMaxH >= 2160
        val cappedDecodeW = if (supports4kDecode) minOf(hwMaxW, 3840) else minOf(hwMaxW, 1920)
        val cappedDecodeH = if (supports4kDecode) minOf(hwMaxH, 2160) else minOf(hwMaxH, 1080)
        val supportsSecureDecode = hwCodecs.any { it.secure || it.name.contains("secure", ignoreCase = true) }
        return VideoCapCeiling(
            maxDecodeWidth = cappedDecodeW,
            maxDecodeHeight = cappedDecodeH,
            displayWidth = displayWidth,
            displayHeight = displayHeight,
            supports4kDecode = supports4kDecode,
            supportsSecureDecode = supportsSecureDecode,
            isLowRamDevice = isLowRamDevice,
            supportedCodecs = hwCodecs.map { it.mimeType }.toSet(),
        )
    }

    fun detectVideoCapCeiling(context: Context): VideoCapCeiling {
        cachedCeiling?.let { return it }
        val (dispW, dispH) = readDisplayResolution(context)
        val isLowRam = detectLowRamDevice(context)
        val targetMimes = setOf(
            MimeTypes.VIDEO_H264,
            MimeTypes.VIDEO_H265,
            MimeTypes.VIDEO_VP9,
            MimeTypes.VIDEO_AV1,
        )
        val caps = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { !it.isEncoder }
                .flatMap { info ->
                    val isHw = isHardwareDecoder(info)
                    info.supportedTypes
                        .filter { it in targetMimes }
                        .mapNotNull { mime ->
                            val caps = runCatching { info.getCapabilitiesForType(mime) }.getOrNull()
                                ?: return@mapNotNull null
                            val vc = caps.videoCapabilities ?: return@mapNotNull null
                            DecoderCapability(
                                mimeType = mime,
                                name = info.name,
                                isHardware = isHw,
                                maxWidth = vc.supportedWidths.upper,
                                maxHeight = vc.supportedHeights.upper,
                                adaptive = caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_AdaptivePlayback),
                                secure = caps.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_SecurePlayback),
                            )
                        }
                }
        }.getOrDefault(emptyList())
        return computeVideoCapCeiling(dispW, dispH, caps, isLowRam).also { ceiling ->
            cachedCeiling = ceiling
            val isDebuggable = (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
            if (isDebuggable) {
                runCatching {
                    Log.d(
                        "TvPlayerPerf",
                        "hw_ceiling display=${dispW}x${dispH} decodeMax=${ceiling.maxDecodeWidth}x${ceiling.maxDecodeHeight} " +
                            "4k=${ceiling.supports4kDecode} secure=${ceiling.supportsSecureDecode} lowRam=${ceiling.isLowRamDevice} " +
                            "codecs=${ceiling.supportedCodecs.joinToString(",")}",
                    )
                }
            }
        }
    }

    private fun detectLowRamDevice(context: Context): Boolean = runCatching {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return@runCatching false
        if (am.isLowRamDevice) return@runCatching true
        val memInfo = ActivityManager.MemoryInfo()
        am.getMemoryInfo(memInfo)
        memInfo.totalMem in 1L..LOW_RAM_BYTES_THRESHOLD
    }.getOrDefault(false)

    private fun isHardwareDecoder(info: MediaCodecInfo): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            if (info.isSoftwareOnly) return false
        }
        val name = info.name.lowercase()
        return !name.startsWith("omx.google.") && !name.startsWith("c2.android.")
    }

    private fun readDisplayResolution(context: Context): Pair<Int, Int> = runCatching {
        val dm = context.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        val display = dm?.getDisplay(Display.DEFAULT_DISPLAY) ?: return@runCatching 0 to 0
        val mode = display.mode
        val w = maxOf(mode.physicalWidth, mode.physicalHeight)
        val h = minOf(mode.physicalWidth, mode.physicalHeight)
        w to h
    }.getOrDefault(0 to 0)

    /**
     * @param tunneling  Tunneled playback. Off by default: on many Amlogic/MediaTek TVs (incl. MiTV)
     *                   tunneling is the main cause of random black screens / video freezing while
     *                   audio keeps playing. Only enable if a specific device needs it for A/V sync.
     * @param hardwareOnly  When true (default), software extension renderers are disabled so the app
     *                      never falls back to ffmpeg/software decode that would max out a weak CPU.
     *                      When false, software decoding is allowed as a fallback.
     */
    fun create(
        context: Context,
        preferredAudioLang: String,
        tunneling: Boolean = false,
        hardwareOnly: Boolean = true,
        maxBufferSec: Int = 60,
        dialogueProcessor: androidx.media3.common.audio.AudioProcessor? = null
    ): ExoPlayer {
        // Amlogic Audio Sync Fix + optional dialogue (center-channel) processor. We insert the
        // processor via DefaultAudioProcessorChain so the built-in Sonic processor (used by the live
        // speed control) is preserved.
        val sinkBuilder = DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(false)
            .setEnableAudioOutputPlaybackParameters(false)
        if (dialogueProcessor != null) {
            sinkBuilder.setAudioProcessorChain(
                DefaultAudioSink.DefaultAudioProcessorChain(dialogueProcessor)
            )
        }
        val audioSink = sinkBuilder.build()

        val renderersFactory = object : DefaultRenderersFactory(context) {
            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean
            ): AudioSink {
                return audioSink
            }
        }

        // HW+ Fix: Prefer MediaCodec Hardware decoders
        renderersFactory.setMediaCodecSelector(MediaCodecSelector.DEFAULT)
        // On low-end TVs, disabling software extension renderers prevents an ffmpeg fallback that
        // would max out the CPU. Controlled by the "Hardware Decoder" setting.
        renderersFactory.setExtensionRendererMode(
            if (hardwareOnly) DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF
            else DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
        )
        renderersFactory.setEnableDecoderFallback(true)

        // ── Start at HIGH quality, not the bottom rung ──────────────────────────────────────────────
        // Jio's manifest advertises renditions all the way down to ~80 kbps (see `minrate=80000` in the
        // stream URL). ExoPlayer's ABR picks its first rendition from the bandwidth *estimate*, and the
        // built-in default estimate is deliberately pessimistic — so playback began at ~480p and only
        // crawled up over ~30s. These TVs are on wired/strong Wi-Fi, so seed an optimistic estimate and
        // let ABR correct downward if it's wrong (fast) rather than upward from the floor (slow).
        val bandwidthMeter = DefaultBandwidthMeter.Builder(context)
            .setInitialBitrateEstimate(C.TRACK_TYPE_VIDEO, INITIAL_VIDEO_BITRATE_ESTIMATE)
            .build()

        // Climb quality quickly and drop reluctantly: default requires 10s of buffer before stepping
        // up, which is why the picture stayed soft for so long after a zap.
        val adaptiveFactory = AdaptiveTrackSelection.Factory(
            /* minDurationForQualityIncreaseMs = */ 3_000,
            /* maxDurationForQualityDecreaseMs = */ 20_000,
            /* minDurationToRetainAfterDiscardMs = */ 15_000,
            /* bandwidthFraction = */ 0.9f
        )

        val trackSelector = DefaultTrackSelector(context, adaptiveFactory)
        trackSelector.parameters = trackSelector.buildUponParameters()
            .setPreferredAudioLanguage(preferredAudioLang)
            .setTunnelingEnabled(tunneling)
            // ─── The "picture glitches for a second mid-programme" fix ───
            // On these boxes every ABR resolution change tears down and re-initialises the SECURE AVC
            // decoder and renegotiates the Widevine session. Logcat during a 720p->1080p switch showed
            // repeated CryptoHal re-init, "WIDEVINE_FLOW_CONTROL Command 16505: 43993 us" (a 44ms
            // block), OMX "MS.AVC.Decoder.secure ... ParamPortDefinition ERROR", and the AudioTrack
            // being recreated. That is the visible hitch.
            //
            // Secure decoders on MediaTek/Amlogic TV SoCs don't support seamless adaptation, so we
            // refuse switches that would not be seamless: ABR holds its rendition instead of glitching.
            // For a LIVE TV app a rock-steady picture beats chasing the last rung of bitrate.
            .setAllowVideoNonSeamlessAdaptiveness(false)
            // Quality bounds (min AND max) are applied per-selection in TvPlayerScreen so an explicit
            // user choice is a FLOOR as well as a ceiling.
            .build()

        // Buffering tuned for smooth LIVE playback on a wired connection. Large buffers ride out CDN
        // stalls at the live edge (the main cause of mid-view "loading" + black flashes). largeHeap is
        // set in the manifest so this is comfortably within RAM. After a rebuffer we wait for a solid
        // cushion (12s) before resuming so playback doesn't stutter-loop.
        val isLowRam = detectLowRamDevice(context)
        val effectiveMaxSec = if (isLowRam) maxBufferSec.coerceIn(15, 60) else maxBufferSec.coerceIn(15, 180)
        val maxBufferMs = effectiveMaxSec * 1000
        val minBufferMs = if (isLowRam) (maxBufferMs / 2).coerceIn(12_000, 24_000) else (maxBufferMs / 2).coerceIn(15_000, 30_000)
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                minBufferMs,
                maxBufferMs,
                600,    // Buffer required to START — low so channels and OTT start fast
                2500    // Buffer required to resume after a rebuffer — balanced for quick recovery
            )
            .setPrioritizeTimeOverSizeThresholds(true)
            // Lean back-buffer on low-RAM TVs; slightly larger on high-RAM devices.
            .setBackBuffer(if (isLowRam) 6000 else 8000, true)
            .build()

        // ─── The "picture blinks/judders every few seconds" fix ───
        // Hold a stable distance from the live edge — but do it RARELY and GENTLY.
        //
        // The defaults are far too twitchy for a TV: DefaultLivePlaybackSpeedControl re-evaluates every
        // 1s and corrects as soon as the live offset drifts by just 20ms, over a wide 0.97x–1.03x range.
        // On 25fps broadcast content that meant playback speed was being modulated continuously — the
        // MediaTek decoder log showed the decode rate oscillating 25 -> 24 -> 25 fps forever, with
        // E:0,D:0,S:0 (no dropped or skipped frames, so the decoder was fine). A constantly shifting
        // frame cadence against a fixed-Hz panel is seen as a periodic judder/blink.
        //
        // So: tolerate a full second of drift before touching speed, re-evaluate at most every 5s, keep
        // the correction sub-perceptual (±0.5%), and apply it gently. Live-edge tracking still works
        // (over minutes, which is all it needs to do) without ever visibly changing cadence.
        val liveSpeedControl = DefaultLivePlaybackSpeedControl.Builder()
            .setFallbackMinPlaybackSpeed(0.995f)
            .setFallbackMaxPlaybackSpeed(1.005f)
            .setMaxLiveOffsetErrorMsForUnitSpeed(1_000)
            .setMinUpdateIntervalMs(5_000)
            .setProportionalControlFactor(0.1f)
            .build()

        return ExoPlayer.Builder(context, renderersFactory)
            .setTrackSelector(trackSelector)
            .setLoadControl(loadControl)
            .setBandwidthMeter(bandwidthMeter)
            .setLivePlaybackSpeedControl(liveSpeedControl)
            // Dynamic scheduling is explicitly turned OFF. Since Media3 1.11 ExoPlayer.Builder enables
            // it by default, so leaving the call out silently switched it on. It alters the playback
            // loop's timing and was live on the build where mid-playback stutter was reported; the
            // theoretical CPU saving isn't worth risking a steady picture on a live TV app. Revisit
            // only with an on-device A/B on the weakest TV box.
            .experimentalSetDynamicSchedulingEnabled(false)
            .build()
    }
}
