package com.fenyx.jtv.ui.player

import com.fenyx.jtv.ui.stage.stagePlate
import com.fenyx.jtv.ui.stage.StageShape
import com.fenyx.jtv.data.shownNo
import com.fenyx.jtv.R
import androidx.compose.ui.res.stringResource
import android.annotation.SuppressLint
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clip
import com.fenyx.jtv.theme.JtvDark
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.fenyx.jtv.ui.components.textStyle
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.isSecondaryPressed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import android.view.Gravity
import android.widget.FrameLayout
import androidx.compose.ui.layout.layout
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.fenyx.jtv.data.Channel
import com.fenyx.jtv.data.PictureSizes
import com.fenyx.jtv.data.SettingsManager
import com.fenyx.jtv.theme.FormFactor
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.theme.JtvDarkOnly
import com.fenyx.jtv.theme.LocalJtvColors
import com.fenyx.jtv.ui.main.MainViewModel
import com.fenyx.jtv.ui.main.ofSource
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One audio track of the playing stream, raw (de-duplicated later by [buildLanguageChoices]). */
@androidx.annotation.OptIn(UnstableApi::class)
private data class AudioOption(
    val group: androidx.media3.common.TrackGroup,
    val trackIndex: Int,
    val language: String?,
    val name: String?,
    val selected: Boolean,
    val supported: Boolean,
)

@SuppressLint("SetJavaScriptEnabled")
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun TvPlayerScreen(
    channels: List<Channel>,
    initialIndex: Int,
    allChannelsByGroup: Map<String, List<Channel>>,
    groups: List<String>,
    onBack: () -> Unit,
    onSettings: () -> Unit = {},
    variantsFor: (String) -> List<com.fenyx.jtv.data.ChannelLanguage.Variant> = { emptyList() },
    initialGroup: String? = null,
    /** The only source whose channels are offered here ("" = JioTV, else a playlist's id); null = any. */
    source: String? = null,
    modifier: Modifier = Modifier,
    /** Phone/tablet: drawn as the in-app mini player (bar / card). Overlays, keys and focus are off. */
    mini: Boolean = false,
    /** Phone/tablet: shrink into the mini player (Back / chevron / swipe down). null (TV): Back leaves. */
    onMinimize: (() -> Unit)? = null,
    /** Mini player tapped. */
    onExpand: () -> Unit = {},
    /**
     * Bumped by the host each time a channel is opened while this player is already composed (e.g. from
     * the screen behind the mini player): the SAME player retunes to [initialIndex]/[initialGroup]
     * instead of a second ExoPlayer being built.
     */
    openToken: Int = 0,
    /** Catch-up: replay this programme of the launch channel instead of playing it live (null = live). */
    catchup: com.fenyx.jtv.data.CatchupRequest? = null,
    /** Remote buttons: open the programme guide or search (the host navigates). */
    onRemoteScreen: (com.fenyx.jtv.data.RemoteAction) -> Unit = {},
    /** TV: true when this player is on top of backStack, false when obscured (Settings/Guide opened). */
    isActive: Boolean = true,
    /** Optional OTT/VOD item: resolves via OttRepository, disables Live TV zapping/prefetch. */
    ottItem: com.fenyx.jtv.data.OttCatalogItem? = null,
) {
    val context = LocalContext.current
    // The app theme (the player itself is dark-only); the mini player matches the app.
    val appColors = Jtv.colors
    val scope = rememberCoroutineScope()
    val focusRequester = remember { FocusRequester() }

    // Saveable so the current channel/group survive leaving the player (e.g. opening full Settings and
    // coming back) instead of resetting to the channel the player was originally launched with.
    // Init from the launch group (which may be the "All"/"Favorites" pseudo-category) NOT the first
    // channel's real category — otherwise launching from "All" navigated the wrong list and played a
    // random channel.
    var currentGroup by rememberSaveable { mutableStateOf(initialGroup) }
    var currentIndex by rememberSaveable { mutableIntStateOf(initialIndex.coerceIn(0, (channels.size - 1).coerceAtLeast(0))) }
    // Derived from the saved group so it rebuilds correctly after a state restore. For pseudo-categories
    // ("All"/"Favorites") there's no per-group entry, so fall back to the passed `channels` list.
    // The shared MainViewModel (activity-scoped, same instance Navigation uses) for the guide data and
    // categories the player wasn't handed (e.g. "All" when launched from News).
    val vm = remember(context) {
        context.findActivity()?.let { runCatching { ViewModelProvider(it)[MainViewModel::class.java] }.getOrNull() }
    }
    fun resolveGroup(g: String?): List<Channel> = when {
        g == null -> channels
        g == initialGroup -> allChannelsByGroup[g] ?: channels
        else -> allChannelsByGroup[g] ?: vm?.getChannelsByGroup(g)?.ofSource(source) ?: emptyList()
    }
    val currentChannels = remember(currentGroup, allChannelsByGroup, channels, source) { resolveGroup(currentGroup) }
    // The list can change under the saved index (a favourite removed, a language hidden, a refresh):
    // stay on the channel being watched; the old index is kept only when that channel is gone.
    var playingId by rememberSaveable { mutableStateOf<String?>(null) }
    remember(currentChannels) {
        val id = Snapshot.withoutReadObservation { playingId }
        val i = if (id == null) -1 else currentChannels.indexOfFirst { it.id == id }
        if (i >= 0 && i != Snapshot.withoutReadObservation { currentIndex }) currentIndex = i
    }
    val currentChannel = remember(currentIndex, currentChannels) { currentChannels.getOrNull(currentIndex) }
    SideEffect { currentChannel?.id?.let { if (it != playingId) playingId = it } }

    // Collapsed per-language feeds for the channel on screen (empty when it isn't a language family).
    val currentVariants = remember(currentChannel) { currentChannel?.let { variantsFor(it.id) } ?: emptyList() }
    // When the user picks a different language we play that sibling channel_id without disturbing the
    // visible channel list. Reset whenever the logical channel changes (a zap). `playingChannel` is
    // derived lower down, once `language` (the preferred audio language) is in scope.
    var langOverride by remember { mutableStateOf<Channel?>(null) }
    LaunchedEffect(currentChannel) { langOverride = null }

    // ── Catch-up (replay) state ──
    // The programme being replayed (null = live). Set from the launch request and each re-open; any
    // zap / tune / "Go live" clears it. Only applies to the channel it was made for.
    var replay by rememberSaveable(stateSaver = CatchupRequestSaver) { mutableStateOf(catchup) }
    var replayEnded by remember { mutableStateOf(false) }
    var ottEnded by remember { mutableStateOf(false) }
    val activeReplay = replay?.takeIf { it.channelId == currentChannel?.id }
    val replayRef = rememberUpdatedState(activeReplay)
    // Last replay loaded and where it was, so a re-fetch (expired token, error) resumes in place.
    val replayResume = remember { object { var req: com.fenyx.jtv.data.CatchupRequest? = null } }
    // The same show on the language copy that plays: replays in the chosen language, as live does.
    var replayFeed by remember { mutableStateOf<com.fenyx.jtv.data.CatchupRequest?>(null) }
    // ── end catch-up state ──

    // True when the user paused (quick menu "Pause" or the Play/Pause key).
    var userPaused by remember { mutableStateOf(false) }

    // A channel opened again from outside (mini player host): retune this same player.
    var seenOpenToken by rememberSaveable { mutableIntStateOf(openToken) }
    LaunchedEffect(openToken) {
        if (openToken != seenOpenToken) {
            seenOpenToken = openToken
            currentGroup = initialGroup
            currentIndex = initialIndex.coerceIn(0, (channels.size - 1).coerceAtLeast(0))
            // Set now, not in SideEffect, so the remap on the group's list change keeps this target.
            playingId = resolveGroup(initialGroup).getOrNull(currentIndex)?.id
            userPaused = false
            replay = catchup // catch-up
            replayEnded = false
        }
    }

    // Overlay state (banner / browse / options / menu / number entry) lives apart from playback state.
    val ui = remember { PlayerUi(PlayerOverlay.Banner) }
    // Live timeshift (DVR window) state for the seek bar, the Live button and "Behind live".
    val ts = remember { Timeshift() }
    SideEffect { ts.ott = ottItem != null }
    // Zap timing (logcat tag "ZapTime"): load start -> stream URL -> prepare -> READY -> first frame,
    // plus where the URL came from. One line per live load, to see where a channel change spends time.
    val zapT = remember { object {
        var t0 = 0L; var url = 0L; var prep = 0L; var ready = 0L; var keys = 0L
        var ch = ""; var via = ""; var reload = false; var open = false
        fun ms(t: Long) = if (t == 0L) "-" else "${t - t0}"
        fun log(frame: Long) {
            if (!open) return
            open = false
            android.util.Log.i("ZapTime", "ch=$ch via=$via${if (reload) " reload" else ""} url=${ms(url)} prepare=${ms(prep)} " +
                "drmKeys=${ms(keys)} ready=${ms(ready)} firstFrame=${ms(frame)} ms")
        }
    } }
    // Recorded-schedule channels ("VOD playout", e.g. some Sony Yay feeds): Jio's geturl returns the
    // CURRENT programme's file (SonyLIV, partner=jiotvvod), not a live stream. We start it at the
    // scheduled position and load the next file when it ends. Known from the URL at load, and from
    // the timeline (a non-live, non-placeholder window) once it is prepared.
    var vodItem by remember { mutableStateOf(false) }
    // The loaded stream URL without its query: a refreshed token is only applied to the same file.
    val streamBase = remember { java.util.concurrent.atomic.AtomicReference("") }
    
    val settingsManager = remember { SettingsManager(context) }
    val favoriteChannels by settingsManager.favoriteChannelsFlow.collectAsState(initial = emptySet())
    val playerSetupMode by settingsManager.setupModeFlow.collectAsState(initial = null)
    val upIsNext by settingsManager.upIsNextChannelFlow.collectAsState(initial = true)
    // Typed channel digits wait this long for the next one (Settings → Channel number wait, #48).
    val numberWaitMs by settingsManager.numberWaitMsFlow.collectAsState(initial = SettingsManager.NUMBER_WAIT_DEFAULT_MS)
    // "Refresh Login" (server mode) state shown in the right-side overlay.
    var refreshingCreds by remember { mutableStateOf(false) }

    // Programme guide: the channel being watched always gets its guide; other rows follow the setting.
    val epgModeState = settingsManager.epgModeFlow.collectAsState(initial = false)
    // TV channel browser: two-pane panel (default) or the old tile strip.
    val browserPanel by settingsManager.playerBrowserPanelFlow.collectAsState(initial = true)
    val epg = remember(vm, ottItem) { EpgSource(if (ottItem != null) null else vm, epgModeState) }

    var quality by remember { mutableStateOf("auto") }
    var language by remember(ottItem?.providerId, ottItem?.contentId, ottItem?.id) {
        mutableStateOf(ottItem?.let { com.fenyx.jtv.data.OttHistory.selectedAudioOf(it) } ?: "hi")
    }
    // Picture size: the channel's own, else the usual one. [sizeId] is the channel whose stream is loaded
    // (set when the old picture is cleared), so holding CH+/CH- never resizes the picture still on screen.
    var pictureSizes by remember { mutableStateOf(PictureSizes()) }
    var sizeId by remember { mutableStateOf(if (ottItem != null) null else currentChannel?.id) } // OTT: the usual size
    val resizeMode = pictureSizes.sizeFor(sizeId)

    // Follow the user's Default Audio Language: for a collapsed family, auto-select the matching
    // language feed unless the user has manually overridden it for this channel. The feed actually
    // sent to the player is: manual override, else preferred-language feed, else the logical channel.
    val preferredVariant = remember(currentVariants, language) {
        currentVariants.firstOrNull { it.langCode == language }?.channel
    }
    val playingChannel = langOverride ?: preferredVariant ?: currentChannel
    val playingRef = rememberUpdatedState(playingChannel)
    

    // Real audio tracks exposed by the current stream (for reliable language switching).
    var audioTracks by remember { mutableStateOf<List<AudioOption>>(emptyList()) }

    // Sleep timer: 0 = off. When set, the player exits after the chosen number of minutes.
    var sleepTimerMin by remember { mutableIntStateOf(0) }
    LaunchedEffect(sleepTimerMin) {
        if (sleepTimerMin > 0) {
            delay(sleepTimerMin * 60_000L)
            onBack()
        }
    }

    // Gate the first prepare() on the saved prefs being loaded. `quality` starts at "auto" and the real
    // value arrives from DataStore a beat later; because the media-source effect used to key on
    // `quality`, that late arrival re-fetched the stream and re-prepared the player *while it was
    // already playing* — a visible hitch a second into every channel. Quality doesn't affect the stream
    // URL at all (Jio serves one MPD containing every rendition), so it must not drive a reload.
    var prefsLoaded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        quality = settingsManager.defaultQualityFlow.first()
        val defaultCode = settingsManager.defaultLanguageFlow.first()
        language = ottItem?.let { item ->
            with(com.fenyx.jtv.data.OttHistory) {
                preferredAudio(item, audio.value[audioKey(item)], defaultCode)
            }
        } ?: defaultCode
        pictureSizes = settingsManager.pictureSizesFlow.first()
        prefsLoaded = true
    }
    LaunchedEffect(Unit) {
        settingsManager.pictureSizesFlow.collect { pictureSizes = it }
    }

    // Player state
    var isBuffering by remember { mutableStateOf(true) }
    // A load may finish after Home / Settings: it must not start the sound then (read in the load effect).
    val lifecycleOwner = LocalLifecycleOwner.current
    val isActiveState = rememberUpdatedState(isActive)
    // Held CH+/CH-/Up/Down: the zap came from a key repeat, so the load waits for the hold to end.
    val zapHold = remember { object { var repeat = false } }
    // Non-null only when playback has failed and auto-recovery has been exhausted.
    var playbackError by remember { mutableStateOf<PlayerError?>(null) }

    // Stream auto-recovery: Jio live URLs carry a short-lived Akamai cookie (__hdnea__) that expires
    // after a while, which surfaces as a sudden black screen. On error we re-fetch the stream URL
    // (which regenerates the cookie). The counter resets after a minute of steady playback (STATE_READY),
    // so a long session can recover indefinitely instead of dying after a fixed number of errors.
    val retryCount = remember { mutableIntStateOf(0) }
    // This zap's progress. [ready]: reached READY at least once since the zap / Retry. [gaveUp]: the
    // zap deadline ended it (no more automatic reloads until Retry or another channel).
    val zap = remember { object {
        var ready = false; var gaveUp = false
        /** How the last stream of this zap was fetched (StreamData.via, e.g. "third-party"). */
        var via = ""
        /** The outside (third-party) link played nothing this zap: retries stay on Jio's own (#60). */
        var outsideFailed = false
        /** Times Jio's server failed (5xx) to give this zap's playlist. */
        var serverErrors = 0
        fun reset() { ready = false; gaveUp = false; via = ""; outsideFailed = false; serverErrors = 0 }
    } }
    // Bumped by Retry and by the return from the background: each starts a fresh zap deadline.
    var loadAttempt by remember { mutableIntStateOf(0) }
    val retryReset = remember { object { var job: kotlinx.coroutines.Job? = null } }
    var streamRefreshTrigger by remember { mutableIntStateOf(0) }
    var ottAttemptToken by remember { mutableIntStateOf(0) }
    val ottSession = remember {
        object {
            var startElapsedMs: Long = 0L
            var autoRetriesUsed: Int = 0
            var manifestLoaded: Boolean = false
            var firstFrameRendered: Boolean = false
            val authRecovery = com.fenyx.jtv.player.OttAuthRecoveryState()
            var retryJob: kotlinx.coroutines.Job? = null
        }
    }
    var ottDeadlineExpired by remember { mutableStateOf(false) }
    var zee5NativeDeepLink by remember(ottItem?.providerId, ottItem?.id) { mutableStateOf<String?>(null) }
    var zee5DeepLink by remember(ottItem?.providerId, ottItem?.id) { mutableStateOf<String?>(null) }
    // #97: opening a playlist channel's link again after its server cut it off (reopenPlaylist below).
    val reopen = remember { object {
        var job: kotlinx.coroutines.Job? = null
        /** When this spell of trouble began (elapsedRealtime). */
        var sinceMs = 0L
        /** The link was opened again and hasn't played yet. */
        var opening = false
        val waiting get() = job?.isActive == true
        fun cancel() { job?.cancel(); job = null; opening = false }
    } }
    // The channel being opened again: its last picture stays up meanwhile, instead of a black screen.
    var reopening by remember { mutableStateOf<Channel?>(null) }
    // Why a playing channel has no picture (a radio station, or video this device can't decode); null = it has one.
    var noPicture by remember { mutableStateOf<Int?>(null) }
    // Has the stream now open shown a picture? One that never does is opened again, like a stuck one.
    val picture = remember { object { var shown = false; var job: kotlinx.coroutines.Job? = null } }
    // Manual source override for the currently playing channel ("auto", "jio", "cncverse").
    var serverChoice by remember { mutableStateOf("auto") }
    // Bumping this re-attaches the audio effect (see the buffering watchdog + AudioEnhancer) to kick a
    // stalled AudioTrack alive without touching the stream.
    var audioKick by remember { mutableIntStateOf(0) }
    val kickCount = remember { mutableIntStateOf(0) }

    // Player-affecting prefs. Read reactively (NEVER block the main thread here — doing so caused
    // jank/black-screen on entry). Tunneling is applied live via track-selection params below; the
    // hardware-decoder mode can only be set at construction, so the player is keyed on it.
    // null until DataStore answers: the player is built once, with the saved values (building it with
    // defaults first meant a second ExoPlayer and a second stream load on every open).
    val tunnelingPref by settingsManager.tunnelingFlow.collectAsState(initial = null)
    val hardwareOnlyPref by settingsManager.hardwareDecoderFlow.collectAsState(initial = null)
    val bufferSecPref by settingsManager.playbackBufferSecFlow.collectAsState(initial = null)
    // Settings → Fast channel switching (FastZap); decides at construction whether a preloader is built.
    val fastZapPref by settingsManager.fastZapModeFlow.collectAsState(initial = null)

    // Audio enhancement settings + the effect engine.
    val voiceBoost by settingsManager.voiceBoostFlow.collectAsState(initial = 2)
    val audioNormalize by settingsManager.audioNormalizeFlow.collectAsState(initial = false)
    // LoudnessEnhancer handles makeup loudness; the dialogue processor does center-channel voice
    // isolation. Keyed on player build settings so rebuilt players get their own processor instance.
    val audioEnhancer = remember { com.fenyx.jtv.player.AudioEnhancer() }
    val tunnelingOn = tunnelingPref
    val hardwareOnly = hardwareOnlyPref
    val bufferSec = bufferSecPref
    val fastZapMode = fastZapPref
    if (tunnelingOn == null || hardwareOnly == null || bufferSec == null || fastZapMode == null) {
        Box(modifier.fillMaxSize().background(Color.Black))
        return
    }
    // ExoPlayer is built using our custom factory to ensure Android TV optimizations. Keyed on the
    // settings that can only be applied at construction so changing any of them rebuilds the player;
    // the DisposableEffect below releases the previous instance when that happens.
    val builtPlayer = remember(hardwareOnlyPref, tunnelingPref, bufferSecPref, fastZapPref) {
        if (ottItem != null) {
            com.fenyx.jtv.player.WarmPlayer.adopt(
                com.fenyx.jtv.player.JioExoPlayerFactory.create(
                    context,
                    language,
                    tunneling = tunnelingOn,
                    hardwareOnly = hardwareOnly,
                    maxBufferSec = bufferSec,
                    fastZap = false,
                )
            )
        } else {
            // The one Home already built (with the channel the user rested on preloaded), else a new one.
            com.fenyx.jtv.player.WarmPlayer.open(
                context, com.fenyx.jtv.player.WarmPlayer.Config(tunnelingOn, hardwareOnly, bufferSec, fastZapMode), language)
        }
    }
    val dialogueProcessor = builtPlayer.dialogue
    val exoPlayer = builtPlayer.player
    // Fast channel switching: preloads the zap neighbours (null when off or the device can't afford it).
    val zapPreloader = builtPlayer.preloader

    val ottKey = ottItem?.let { com.fenyx.jtv.player.ottResumeKey(it.providerId, it.id) }
    var savedOttTitleId by rememberSaveable { mutableStateOf(ottKey) }
    // Left halfway earlier: goes on from there.
    var savedOttPositionMs by rememberSaveable { mutableLongStateOf(ottItem?.let { com.fenyx.jtv.data.OttHistory.positionOf(it) } ?: C.TIME_UNSET) }
    if (ottItem != null) DisposableEffect(ottKey) { onDispose { com.fenyx.jtv.data.OttHistory.save() } }
    val ottResume = remember { com.fenyx.jtv.player.OttResumeState(savedOttTitleId, savedOttPositionMs) }
    var ottSeekable by remember { mutableStateOf(false) }
    val ottResolvedTokenState = remember { kotlinx.coroutines.flow.MutableStateFlow(false) }
    fun captureOttPosition(reason: String = "capture") {
        val key = ottKey ?: return
        val curPos = exoPlayer.currentPosition
        val seekable = ottSeekable || exoPlayer.isCurrentMediaItemSeekable
        val captured = ottResume.capture(
            currentTitleId = key,
            currentPositionMs = curPos,
            isSeekable = seekable,
            hasEnded = ottEnded,
        )
        if (captured && ottItem != null && !exoPlayer.isCurrentMediaItemLive) com.fenyx.jtv.data.OttHistory.record(ottItem, curPos, exoPlayer.duration)
        savedOttTitleId = ottResume.titleId
        savedOttPositionMs = ottResume.positionMs
    }
    LaunchedEffect(ottKey) {
        ottResume.resetForTitle(ottKey)
        ottSession.authRecovery.reset()
        savedOttTitleId = ottResume.titleId
        savedOttPositionMs = ottResume.positionMs
        ottSeekable = false
        ottResolvedTokenState.value = false
    }
    // Lightweight in-memory checkpoint during active seekable OTT playback so sudden network drops
    // cannot lose the last valid position before an error or stop resets exoPlayer.currentPosition.
    LaunchedEffect(exoPlayer, ottKey) {
        if (ottKey == null) return@LaunchedEffect
        while (true) {
            delay(2_000L)
            val playing = exoPlayer.isPlaying
            val st = exoPlayer.playbackState
            val live = exoPlayer.isCurrentMediaItemLive
            val dyn = exoPlayer.isCurrentMediaItemDynamic
            val dur = exoPlayer.duration
            val mediaSeekable = !live && !dyn && exoPlayer.isCurrentMediaItemSeekable && dur != C.TIME_UNSET && dur > 0L
            if (mediaSeekable && !ottSeekable) ottSeekable = true
            if (playing && st == Player.STATE_READY && !isBuffering && playbackError == null && !ottEnded) {
                captureOttPosition("checkpoint")
            }
        }
    }

    LaunchedEffect(resizeMode, exoPlayer) {
        val targetScaling = if (resizeMode == 3 || resizeMode == 4 || resizeMode == 6) {
            C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
        } else {
            C.VIDEO_SCALING_MODE_SCALE_TO_FIT
        }
        exoPlayer.videoScalingMode = targetScaling
    }

    // Deterministic audio session id: generate one and bind the player to it so audio-effect
    // attachment is reliable (the onAudioSessionIdChanged callback was unreliable on this hardware).
    val audioSessionId = remember(exoPlayer) {
        val am = context.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager
        val id = am.generateAudioSessionId()
        runCatching { exoPlayer.setAudioSessionId(id) }
        id
    }

    // Holds the freshest Akamai `__hdnea__` token. Read on the player's loader threads, written by the
    // refresh loop below, so it's an AtomicReference.
    val tokenHolder = builtPlayer.token
    // Headers for the AES-128 key of the non-DRM HLS. The key lives on tv.media.jio.com and
    // authenticates like the Widevine license server (ssoToken/Accesstoken/crmid…), NOT like the CDN,
    // so sending the CDN stream headers there gets a 403 and the stream never decrypts.
    val keyHeadersHolder = builtPlayer.keyHeaders

    // Reuse data source factories to avoid GC pressure on every channel switch. Manifests, segments
    // and AES keys go over the app's ONE OkHttp client (data/Net.kt): HTTP/2 to the CDN, pooled
    // connections shared with the zap prefetch's manifest probe and with Coil. Redirects (incl.
    // http<->https) are followed by the client; timeouts are set there (connect 8 s, read 15 s).
    // The Widevine license request is not routed here: it keeps Media3's default DRM HTTP stack.
    val httpDataSourceFactory = remember(ottItem != null) {
        OkHttpDataSource.Factory(
            if (ottItem != null) com.fenyx.jtv.data.Net.ottClient else com.fenyx.jtv.data.Net.client
        )
    }
    // The playing stream's freshest token on every request (see jioTokenDataSourceFactory).
    val resolvingDataSourceFactory = remember(builtPlayer, httpDataSourceFactory) {
        jioTokenDataSourceFactory(
            httpDataSourceFactory,
            { tokenHolder.get() },
            { keyHeadersHolder.get() },
            { ottItem != null },
            { com.fenyx.jtv.data.OttRepository.extractHost(streamBase.get()) },
        )
    }
    val mediaSourceFactory = remember(builtPlayer, resolvingDataSourceFactory) {
        DefaultMediaSourceFactory(context)
            .setDataSourceFactory(resolvingDataSourceFactory)
            // Retry transient/expiry errors (incl. 403/404 from an expired token) instead of failing
            // fatally and reloading. Works with the token rewrite above so the retry uses a fresh token.
            .setLoadErrorHandlingPolicy(com.fenyx.jtv.player.JioLoadErrorHandlingPolicy())
    }
    val ottLoadPolicy = remember { com.fenyx.jtv.player.JioLoadErrorHandlingPolicy(tokenRetryLimit = 1) }
    val ottMediaSourceFactory = remember(resolvingDataSourceFactory) {
        DefaultMediaSourceFactory(context)
            .setDataSourceFactory(resolvingDataSourceFactory)
            .setLoadErrorHandlingPolicy(ottLoadPolicy)
    }

    LaunchedEffect(exoPlayer, language, quality) {
        // NOTE: the anti-glitch setAllowVideoNonSeamlessAdaptiveness(false) is applied in
        // JioExoPlayerFactory — it lives on DefaultTrackSelector.Parameters.Builder, not on the base
        // TrackSelectionParameters.Builder that buildUpon() returns here. It persists across these
        // updates because buildUpon() carries the existing parameters forward.
        exoPlayer.applyTrackPrefs(quality, language)
    }

    /** #97: opens the playing playlist channel's link again, the way "Try again" does, or shows the error. */
    fun reopenPlaylist(why: String, gone: Boolean = false) {
        if (reopen.waiting || zap.gaveUp) return
        val ch = playingRef.value ?: return
        val now = android.os.SystemClock.elapsedRealtime()
        if (retryCount.intValue == 0) reopen.sinceMs = now
        val wait = reopenWaitMs(retryCount.intValue, now - reopen.sinceMs, zap.ready, gone)
        if (wait == null) {
            android.util.Log.w("TvPlayer", "Playlist stream $why: giving up after ${retryCount.intValue} tries")
            reopen.cancel()
            reopening = null
            exoPlayer.stop()
            isBuffering = false
            playbackError = PlayerError(if (zap.ready) R.string.player_err_picture_stopped else if (gone) R.string.player_err_link_gone else R.string.player_err_did_not_load, ErrorAction.Retry, ErrorAction.NextChannel)
            return
        }
        retryCount.intValue++
        android.util.Log.d("TvPlayer", "Playlist stream $why: opening it again in $wait ms (${retryCount.intValue})")
        if (zap.ready) reopening = ch
        isBuffering = true
        reopen.job = scope.launch {
            delay(wait)
            if (playingRef.value != ch || playbackError != null) return@launch
            reopen.opening = true
            picture.shown = false
            streamRefreshTrigger++
        }
    }

    // Listen for errors (keyed on exoPlayer so a rebuilt player gets its own listener)
    DisposableEffect(exoPlayer) {
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (ottItem == null || !player.isPlaying || player.isPlayingAd) return
                if (!events.contains(Player.EVENT_IS_PLAYING_CHANGED) &&
                    !events.contains(Player.EVENT_TRACKS_CHANGED)) return
                val code = audioTracks.firstOrNull { it.selected && it.supported }?.language ?: return
                com.fenyx.jtv.data.OttHistory.selectAudio(ottItem, code)
            }

            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                if (!tracks.isEmpty) noPicture = noPictureNote(
                    video = tracks.containsType(androidx.media3.common.C.TRACK_TYPE_VIDEO),
                    playable = tracks.isTypeSupported(androidx.media3.common.C.TRACK_TYPE_VIDEO),
                    locked = tracks.groups.any { g ->
                        g.type == androidx.media3.common.C.TRACK_TYPE_VIDEO &&
                            (0 until g.length).any { g.getTrackSupport(it) == androidx.media3.common.C.FORMAT_UNSUPPORTED_DRM }
                    },
                )
                val opts = mutableListOf<AudioOption>()
                // Diagnostic: log EVERY audio track the loaded manifest exposes, including ones the
                // device can't decode (adaptiveSupported/isSupported), so "missing language" reports can
                // be traced to (a) not present in the stream, or (b) unsupported codec. Filter logcat by
                // tag "TvPlayerAudio".
                val diag = StringBuilder()
                for (g in tracks.groups) {
                    if (g.type == androidx.media3.common.C.TRACK_TYPE_AUDIO) {
                        for (i in 0 until g.length) {
                            val f = g.getTrackFormat(i)
                            val lang = f.language
                            diag.append("\n  [${lang ?: "?"}] label=${f.label} codec=${f.codecs ?: f.sampleMimeType} " +
                                "ch=${f.channelCount} supported=${g.isTrackSupported(i)} selected=${g.isTrackSelected(i)}")
                            opts.add(AudioOption(g.mediaTrackGroup, i, lang, f.label, g.isTrackSelected(i), g.isTrackSupported(i)))
                        }
                    }
                }
                android.util.Log.d("TvPlayerAudio", "audio tracks (${opts.size}):$diag")
                // Offer only tracks the device can play, unless none are (then offer all, so the
                // language never looks "missing"; the log above says which codec failed).
                val usableAudio = opts.filter { it.supported }.ifEmpty { opts }
                audioTracks = usableAudio
                if (ottItem != null && usableAudio.isNotEmpty()) {
                    val discoveredCodes = usableAudio.mapNotNull { it.language?.takeIf(String::isNotBlank) }
                    if (discoveredCodes.isNotEmpty()) com.fenyx.jtv.data.OttHistory.recordLearnedAudio(ottItem, discoveredCodes)
                }

                // Diagnostic: which VIDEO rendition did ABR actually pick? Filter logcat by tag
                // "TvPlayerVideo" to confirm the quality setting is being honoured (the selected line
                // should match the chosen tier, not Jio's ~80 kbps floor).
                val vdiag = StringBuilder()
                for (g in tracks.groups) {
                    if (g.type == androidx.media3.common.C.TRACK_TYPE_VIDEO) {
                        for (i in 0 until g.length) {
                            val f = g.getTrackFormat(i)
                            vdiag.append("\n  ${f.width}x${f.height} @${f.bitrate}bps " +
                                "codec=${f.codecs} supported=${g.isTrackSupported(i)} " +
                                "SELECTED=${g.isTrackSelected(i)}")
                        }
                    }
                }
                android.util.Log.d("TvPlayerVideo", "video renditions:$vdiag")
            }
            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                if (timeline.isEmpty) return
                val w = timeline.getWindow(exoPlayer.currentMediaItemIndex.coerceIn(0, timeline.windowCount - 1),
                    androidx.media3.common.Timeline.Window())
                // A replay is a file too, but not a recorded-schedule channel (catch-up).
                if (!w.isPlaceholder && !w.isLive && !vodItem && replayRef.value == null && ottItem == null) vodItem = true
            }
            override fun onRenderedFirstFrame() {
                picture.shown = true
                com.fenyx.jtv.data.StreamFirst.end()
                ottSession.firstFrameRendered = true
                zapT.log(android.os.SystemClock.elapsedRealtime())
            }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY && zapT.open && zapT.ready == 0L) zapT.ready = android.os.SystemClock.elapsedRealtime()
                // Catch-up: the replayed programme is over -> "Watch next programme" / "Go live".
                if (state == Player.STATE_ENDED && replayRef.value != null) replayEnded = true
                // OTT VOD completed: pause at end and offer Replay / Back without reloading.
                if (state == Player.STATE_ENDED && ottItem != null) {
                    ottEnded = true
                    com.fenyx.jtv.data.OttHistory.forget(ottItem)
                    ottResume.clearPosition()
                    savedOttPositionMs = ottResume.positionMs
                    isBuffering = false
                    return
                }
                val playlistChannel = com.fenyx.jtv.data.CustomPlaylist.isCustom(playingRef.value?.channelNumber ?: 0)
                if (state == Player.STATE_ENDED && replayRef.value == null && playlistChannel) {
                    // #97: a playlist's server ended the stream.
                    reopenPlaylist("ended")
                } else if (state == Player.STATE_ENDED && vodItem) {
                    // Schedule file finished: Jio now hands out the next programme's file.
                    android.util.Log.d("TvPlayer", "Schedule file ended: loading the next programme")
                    streamRefreshTrigger++
                }
                isBuffering = state == Player.STATE_BUFFERING || reopen.waiting
                // Any non-READY state (incl. a stall) means this READY spell wasn't steady.
                retryReset.job?.cancel()
                if (state == Player.STATE_READY) {
                    zap.ready = true
                    if (ottItem != null) {
                        val dur = exoPlayer.duration
                        if (!exoPlayer.isCurrentMediaItemLive && !exoPlayer.isCurrentMediaItemDynamic &&
                            exoPlayer.isCurrentMediaItemSeekable && dur != C.TIME_UNSET && dur > 0L
                        ) {
                            ottSeekable = true
                        }
                    }
                    reopen.opening = false
                    if (playlistChannel) playingRef.value?.let { ch ->
                        com.fenyx.jtv.data.CustomPlaylist.played(ch.channelNumber)
                        picture.job?.cancel()
                        if (!picture.shown) picture.job = scope.launch {
                            delay(NoPictureMs)
                            if (!picture.shown && noPicture == null && playingRef.value == ch && exoPlayer.isPlaying && playbackError == null) reopenPlaylist("shows no picture")
                        }
                    }
                    // Playback recovered -> clear any error. Reset the recovery budget only after a minute
                    // of steady playback: resetting on every READY let a play-freeze-reload loop run forever
                    // without ever showing the error.
                    retryReset.job = scope.launch {
                        delay(steadyMs(playlistChannel))
                        retryCount.intValue = 0
                        reopening = null
                    }
                    playbackError = null
                }
            }
            override fun onPlayerError(error: PlaybackException) {
                // Paused (or rewound) past the start of the DVR window: the stream itself is fine, so go
                // back to live on the same source instead of re-fetching the URL.
                if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
                    android.util.Log.d("TvPlayer", "Behind the live window: back to live")
                    ts.reset()
                    exoPlayer.seekToDefaultPosition()
                    exoPlayer.prepare()
                    return
                }
                if (ottItem != null) {
                    captureOttPosition("player_error")
                    val classified = com.fenyx.jtv.player.classifyPlaybackException(error)
                    val elapsed = (android.os.SystemClock.elapsedRealtime() - ottSession.startElapsedMs).coerceAtLeast(0L)
                    val beforeFirst = !ottSession.firstFrameRendered
                    val authRecover = ottSession.authRecovery.tryConsume(
                        classified = classified,
                        hasRenderedFirstFrame = ottSession.firstFrameRendered,
                    )
                    val shouldRetry = authRecover || if (beforeFirst) {
                        !ottDeadlineExpired && com.fenyx.jtv.player.canAutoRetryOtt(
                            isRecoverable = classified.isRecoverable,
                            autoRetriesUsed = ottSession.autoRetriesUsed,
                            hasRenderedFirstFrame = false,
                            elapsedMs = elapsed,
                        )
                    } else {
                        classified.isRecoverable && retryCount.intValue < 3
                    }
                    if (shouldRetry) {
                        val remaining = if (beforeFirst) {
                            com.fenyx.jtv.player.ottDeadlineRemainingMs(
                                ottSession.startElapsedMs,
                                android.os.SystemClock.elapsedRealtime(),
                            )
                        } else Long.MAX_VALUE
                        if (remaining > 600L) {
                            if (authRecover) {
                                // Consumed once before scheduling; leave retryCount untouched.
                            } else if (beforeFirst) {
                                ottSession.autoRetriesUsed++
                                retryCount.intValue = ottSession.autoRetriesUsed
                            } else {
                                retryCount.intValue++
                            }
                            val failed = playingRef.value
                            ottSession.retryJob?.cancel()
                            ottSession.retryJob = scope.launch {
                                delay(if (beforeFirst) 500L else if (authRecover) 0L else 800L * retryCount.intValue)
                                if (playingRef.value == failed && (!beforeFirst || !ottDeadlineExpired)) {
                                    streamRefreshTrigger++
                                }
                            }
                            return
                        }
                    }
                    ottSession.retryJob?.cancel()
                    isBuffering = false
                    playbackError = PlayerError(ottPlayerErrorMessage(classified, elapsed), ErrorAction.Retry)
                    return
                }
                if (replayRef.value == null && com.fenyx.jtv.data.CustomPlaylist.isCustom(playingRef.value?.channelNumber ?: 0)) {
                    if (!zap.ready && isWrongFormat(error.errorCode)) playingRef.value?.let { com.fenyx.jtv.data.CustomPlaylist.wrongFormat(it.channelNumber) }
                    reopenPlaylist("failed (${error.errorCodeName})", gone = linkGone(error))
                    return
                }
                // Token/cookie expiration (often 403 Forbidden) causes a black screen.
                // We MUST re-fetch the stream URL entirely, not just retry the same expired URL.
                // A live Jio channel that never played this zap may be stuck on a learned DASH/HLS choice
                // that no longer works (slow 9X channels, #56): forget it so the re-fetch checks both again.
                if (!zap.ready && replay == null) playingRef.value?.let { ch ->
                    val n = ch.channelNumber.toString()
                    if (!com.fenyx.jtv.data.CustomPlaylist.isCustom(ch.channelNumber) &&
                        !com.fenyx.jtv.data.ZeeRepository.isZeeChannel(n)
                    ) scope.launch(kotlinx.coroutines.Dispatchers.IO) { com.fenyx.jtv.data.JioApiClient.forgetStreamMode(n) }
                }
                if (retryCount.intValue < 5) {
                    retryCount.intValue++
                    // Small backoff so a flapping CDN doesn't get hammered. Driven via the
                    // streamRefreshTrigger LaunchedEffect which re-fetches the stream URL.
                    val backoffMs = 800L * retryCount.intValue
                    // Only for the stream that failed: a zap in the meantime already loads afresh (a
                    // stale bump here re-ran the new channel's load ~0.6 s after the zap).
                    val failed = playingRef.value
                    scope.launch {
                        delay(backoffMs)
                        if (playingRef.value == failed) streamRefreshTrigger++
                    }
                } else {
                    // Auto-recovery exhausted: stop the spinner and show an actionable message
                    // instead of an indefinite black screen.
                    isBuffering = false
                    playbackError = PlayerError(R.string.player_err_picture_stopped, ErrorAction.Retry, ErrorAction.NextChannel)
                }
            }
        }
        exoPlayer.addListener(listener)
        val drmTiming = object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onDrmKeysLoaded(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime) {
                if (zapT.open && zapT.keys == 0L) zapT.keys = android.os.SystemClock.elapsedRealtime()
            }
            override fun onLoadCompleted(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
            ) {
                if (mediaLoadData.dataType == C.DATA_TYPE_MANIFEST) ottSession.manifestLoaded = true
            }
            // Jio's server is down for this channel (502 on its playlist): say so instead of ~25 s of spinner.
            override fun onLoadError(
                eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime,
                loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
                mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
                error: java.io.IOException,
                wasCanceled: Boolean,
            ) {
                val code = (error as? androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException)?.responseCode ?: return
                val manifest = mediaLoadData.dataType == C.DATA_TYPE_MANIFEST
                if (ottItem != null || wasCanceled || zap.ready || zap.gaveUp || replayRef.value != null || !manifest ||
                    !com.fenyx.jtv.player.JioLoadErrorHandlingPolicy.isJioHost(loadEventInfo.uri.host)) return
                if (!downAtJio(code, ++zap.serverErrors)) return
                android.util.Log.w("TvPlayer", "Jio's server answers $code for this channel, giving up")
                zap.gaveUp = true
                exoPlayer.stop()
                isBuffering = false
                playbackError = PlayerError(R.string.player_err_offline, ErrorAction.Retry, ErrorAction.NextChannel)
            }
        }
        exoPlayer.addAnalyticsListener(drmTiming)
        onDispose { exoPlayer.removeListener(listener); exoPlayer.removeAnalyticsListener(drmTiming) }
    }

    LaunchedEffect(playingChannel) {
        retryCount.intValue = 0 // Reset retries on intentional channel/language change
        reopen.cancel()
        reopening = null
        noPicture = null
        picture.shown = false
        picture.job?.cancel()
        playbackError = null
    }
    // Per zap (a new channel, replay or Go live): declared before the load effect so it is reset first.
    LaunchedEffect(playingChannel, activeReplay) { zap.reset() }
    // A quality change doesn't reload the stream, so it must not hide an error (that left a black screen).
    LaunchedEffect(quality) { retryCount.intValue = 0 }

    // Keyed on exoPlayer too: if the player is rebuilt (e.g. saved buffer/decoder/tunneling prefs load
    // a moment after open, or the hardware-decoder toggle changes), the NEW instance must be given the
    // media source — otherwise it buffers forever until some other change re-triggers this. That was the
    // "loads until I change a setting" bug.
    // Set while the app is stopped in the background, so error / retry / timer paths don't re-prepare the
    // stopped player there; the return to the foreground loads a fresh stream.
    val background = remember { object { var stopped = false } }
    // A retry (error or stuck load) plays Jio's own stream instead of a third-party one, and the token
    // loop then keeps renewing that same stream. Reset by every zap (retryCount back to 0).
    val ownStream = remember { object { var only = false } }
    // Overall bounded initial playback deadline (~25s) for OTT so resolve + auto-retry + manifest/DRM cannot spin indefinitely.
    LaunchedEffect(ottKey, ottAttemptToken) {
        if (ottItem == null) return@LaunchedEffect
        ottSession.retryJob?.cancel()
        ottSession.startElapsedMs = android.os.SystemClock.elapsedRealtime()
        ottSession.autoRetriesUsed = 0
        ottSession.manifestLoaded = false
        ottSession.firstFrameRendered = false
        ottSession.authRecovery.reset()
        ottDeadlineExpired = false
        retryCount.intValue = 0
        kickCount.intValue = 0
        playbackError = null
        ottEnded = false
        delay(com.fenyx.jtv.player.OTT_INITIAL_DEADLINE_MS)
        if (!ottSession.firstFrameRendered && playbackError == null) {
            ottDeadlineExpired = true
            captureOttPosition()
            ottSession.retryJob?.cancel()
            withContext(kotlinx.coroutines.Dispatchers.Main) {
                exoPlayer.stop()
                exoPlayer.clearMediaItems()
            }
            isBuffering = false
            playbackError = PlayerError(R.string.player_err_ott_timeout, ErrorAction.Retry)
        }
    }
    LaunchedEffect(exoPlayer, playingChannel, prefsLoaded, streamRefreshTrigger, activeReplay) {
        if (background.stopped) return@LaunchedEffect
        // The zap deadline gave up on this channel: stale retries don't reload behind the error.
        if (zap.gaveUp) return@LaunchedEffect
        val ch = playingChannel
        // Catch-up: replay this programme (from Jio's catch-up CDN) instead of the live stream.
        val cu = activeReplay
        // Re-loading the same replay (token expiry, error): carry on from where it was.
        val resumeMs = if (cu != null && cu == replayResume.req) exoPlayer.currentPosition.coerceAtLeast(0L) else 0L
        replayResume.req = cu
        ts.replay = cu != null
        // Wait for the saved prefs before the first prepare(), so the correct quality constraints are
        // already in place and playback never has to switch rendition (and re-init the secure decoder)
        // right after it starts. NOTE: `quality` is deliberately NOT a key here — it does not change
        // the stream URL, only track selection, which the separate effect below applies live.
        if (ch != null && prefsLoaded) {
            if (ottItem != null) {
                if (!ottSession.firstFrameRendered && ottDeadlineExpired) return@LaunchedEffect
                if (ottSession.startElapsedMs == 0L) ottSession.startElapsedMs = android.os.SystemClock.elapsedRealtime()
                captureOttPosition()
                ottResolvedTokenState.value = false
                exoPlayer.stop()
                exoPlayer.clearMediaItems()
                isBuffering = true
                ottEnded = false
                ts.reset()
                ts.ott = true
                val resolveTimeoutMs = com.fenyx.jtv.player.ottResolveTimeoutMs(
                    firstFrameRendered = ottSession.firstFrameRendered,
                    startElapsedMs = ottSession.startElapsedMs,
                    nowElapsedMs = android.os.SystemClock.elapsedRealtime(),
                )
                val isAuthRecoveryAttempt = ottSession.authRecovery.inFlight
                val ottRes = try {
                    if (resolveTimeoutMs == null) {
                        com.fenyx.jtv.data.OttResult.Failure(
                            com.fenyx.jtv.data.OttError.NetworkFailure("Initial playback deadline reached")
                        )
                    } else {
                        com.fenyx.jtv.data.OttRepository.resolvePlayback(
                            context,
                            ottItem,
                            timeoutMs = resolveTimeoutMs,
                        )
                    }
                } finally {
                    if (isAuthRecoveryAttempt) ottSession.authRecovery.finishAttempt()
                }
                if (!ottSession.firstFrameRendered && ottDeadlineExpired) return@LaunchedEffect
                when (ottRes) {
                    is com.fenyx.jtv.data.OttResult.Success -> {
                        val playback = ottRes.data
                        val streamData = playback.streamData
                        val finalUrl = streamData.streamUrl
                        tokenHolder.set(com.fenyx.jtv.data.OttRepository.extractOttHdneaToken(finalUrl))
                        streamBase.set(finalUrl.substringBefore('?'))
                        val effectiveSeekable = playback.isVod || ottResume.positionMs > 0L
                        ottSeekable = effectiveSeekable
                        val restorePositionMs = ottResume.positionToRestore(ottKey, effectiveSeekable)
                        ottResolvedTokenState.value = true
                        vodItem = false
                        replayEnded = false
                        keyHeadersHolder.set(if (streamData.isMpd) emptyMap() else streamData.licenseHeaders)

                        val mediaItemBuilder = MediaItem.Builder()
                            .setUri(finalUrl)
                            .setMimeType(if (streamData.isMpd) MimeTypes.APPLICATION_MPD else MimeTypes.APPLICATION_M3U8)
                            .setMediaMetadata(
                                androidx.media3.common.MediaMetadata.Builder()
                                    .setTitle(ottItem.title)
                                    .build()
                            )
                        if (!playback.isVod) {
                            mediaItemBuilder.setLiveConfiguration(
                                MediaItem.LiveConfiguration.Builder()
                                    .setTargetOffsetMs(20000)
                                    .build()
                            )
                        }
                        val isJwk = streamData.licenseUrl.startsWith("jwk:")
                        val useCustomOttDrm = streamData.isMpd && streamData.licenseUrl.isNotEmpty() && !isJwk
                        // Keep scoped Cookie/auth headers out of default props so ResolvingDataSource
                        // attaches them strictly per destination host (and never leaks to third-party segments/keys).
                        val defaultOttHeaders = streamData.headers.filterKeys { k ->
                            k.lowercase(java.util.Locale.ROOT) !in com.fenyx.jtv.data.OttRepository.SCOPED_SENSITIVE_HEADERS
                        }
                        httpDataSourceFactory.setDefaultRequestProperties(defaultOttHeaders)
                        val mediaSource = when {
                            isJwk -> {
                                val jwkJson = streamData.licenseUrl.removePrefix("jwk:")
                                val drmCallback = androidx.media3.exoplayer.drm.LocalMediaDrmCallback(jwkJson.toByteArray(Charsets.UTF_8))
                                val drmSessionManager = androidx.media3.exoplayer.drm.DefaultDrmSessionManager.Builder()
                                    .setUuidAndExoMediaDrmProvider(androidx.media3.common.C.CLEARKEY_UUID, androidx.media3.exoplayer.drm.FrameworkMediaDrm.DEFAULT_PROVIDER)
                                    .build(drmCallback)
                                DefaultMediaSourceFactory(context)
                                    .setDataSourceFactory(resolvingDataSourceFactory)
                                    .setDrmSessionManagerProvider { drmSessionManager }
                                    .setLoadErrorHandlingPolicy(ottLoadPolicy)
                                    .createMediaSource(mediaItemBuilder.build())
                            }
                            useCustomOttDrm -> {
                                // Route OTT Widevine license calls through Net.ottClient so cross-host
                                // redirects to unrelated non-Jio hosts strip Cookie/auth/nv-authorizations.
                                val drmHttpFactory = OkHttpDataSource.Factory(com.fenyx.jtv.data.Net.ottClient)
                                val drmCallback = androidx.media3.exoplayer.drm.HttpMediaDrmCallback(streamData.licenseUrl, drmHttpFactory)
                                streamData.licenseHeaders.forEach { (k, v) -> drmCallback.setKeyRequestProperty(k, v) }
                                val drmSessionManager = androidx.media3.exoplayer.drm.DefaultDrmSessionManager.Builder()
                                    .setUuidAndExoMediaDrmProvider(androidx.media3.common.C.WIDEVINE_UUID, androidx.media3.exoplayer.drm.FrameworkMediaDrm.DEFAULT_PROVIDER)
                                    .setPlayClearSamplesWithoutKeys(true)
                                    .setLoadErrorHandlingPolicy(ottLoadPolicy)
                                    .build(drmCallback)
                                DefaultMediaSourceFactory(context)
                                    .setDataSourceFactory(resolvingDataSourceFactory)
                                    .setDrmSessionManagerProvider { drmSessionManager }
                                    .setLoadErrorHandlingPolicy(ottLoadPolicy)
                                    .createMediaSource(mediaItemBuilder.build())
                            }
                            else -> ottMediaSourceFactory.createMediaSource(mediaItemBuilder.build())
                        }
                        withContext(kotlinx.coroutines.Dispatchers.Main) {
                            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                                .clearOverridesOfType(androidx.media3.common.C.TRACK_TYPE_AUDIO).build()
                            if (restorePositionMs != C.TIME_UNSET) {
                                exoPlayer.setMediaSource(mediaSource, restorePositionMs)
                            } else {
                                exoPlayer.setMediaSource(mediaSource)
                            }
                            exoPlayer.prepare()
                            exoPlayer.playWhenReady = !userPaused && isActiveState.value &&
                                lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                            ts.paused = userPaused
                        }
                    }
                    is com.fenyx.jtv.data.OttResult.Failure -> {
                        withContext(kotlinx.coroutines.Dispatchers.Main) { exoPlayer.clearMediaItems() }
                        val ottErr = ottRes.error
                        val elapsed = (android.os.SystemClock.elapsedRealtime() - ottSession.startElapsedMs).coerceAtLeast(0L)
                        when (ottErr) {
                            is com.fenyx.jtv.data.OttError.AuthExpired -> {
                                isBuffering = false
                                playbackError = PlayerError(R.string.player_err_sign_in_expired, ErrorAction.Settings, ErrorAction.Retry)
                            }
                            is com.fenyx.jtv.data.OttError.SubscriptionDenied -> {
                                isBuffering = false
                                playbackError = PlayerError(R.string.player_err_ott_subscription_denied, ErrorAction.Retry)
                            }
                            is com.fenyx.jtv.data.OttError.PartnerAppRequired -> {
                                ottSession.retryJob?.cancel()
                                com.fenyx.jtv.data.OttHistory.markPartnerOnly(ottItem)
                                zee5NativeDeepLink = ottErr.nativeDeepLinkUrl
                                zee5DeepLink = ottErr.deepLinkUrl
                                isBuffering = false
                                playbackError = PlayerError(R.string.player_err_ott_partner_app, ErrorAction.Back)
                            }
                            is com.fenyx.jtv.data.OttError.ContentUnavailable -> {
                                isBuffering = false
                                playbackError = PlayerError(R.string.player_err_ott_content_unavailable, ErrorAction.Retry)
                            }
                            is com.fenyx.jtv.data.OttError.UnsupportedContent -> {
                                isBuffering = false
                                playbackError = PlayerError(
                                    if (ottErr.isUnrecognizedResponse) R.string.player_err_ott_unsupported
                                    else R.string.player_err_ott_content_unavailable,
                                    ErrorAction.Retry,
                                )
                            }
                            is com.fenyx.jtv.data.OttError.UnresolvedProvider -> {
                                isBuffering = false
                                playbackError = PlayerError(R.string.player_err_ott_content_unavailable, ErrorAction.Retry)
                            }
                            is com.fenyx.jtv.data.OttError.InvalidResponse -> {
                                isBuffering = false
                                playbackError = PlayerError(R.string.player_err_ott_unsupported, ErrorAction.Retry)
                            }
                            else -> {
                                val recoverable = ottErr is com.fenyx.jtv.data.OttError.NetworkFailure ||
                                    ottErr is com.fenyx.jtv.data.OttError.UpstreamUnavailable ||
                                    ottErr is com.fenyx.jtv.data.OttError.RateLimited
                                val beforeFirst = !ottSession.firstFrameRendered
                                if (!beforeFirst) {
                                    if (!isAuthRecoveryAttempt && ottSession.authRecovery.shouldRetryPostStartFailure(recoverable, retryCount.intValue)) {
                                        retryCount.intValue++
                                        val backoffMs = 800L * retryCount.intValue
                                        ottSession.retryJob?.cancel()
                                        ottSession.retryJob = launch {
                                            delay(backoffMs)
                                            streamRefreshTrigger++
                                        }
                                    } else {
                                        isBuffering = false
                                        playbackError = PlayerError(R.string.player_err_ott_did_not_load, ErrorAction.Retry)
                                    }
                                } else {
                                    val canRetry = !ottDeadlineExpired && com.fenyx.jtv.player.canAutoRetryOtt(
                                        isRecoverable = recoverable,
                                        autoRetriesUsed = ottSession.autoRetriesUsed,
                                        hasRenderedFirstFrame = false,
                                        elapsedMs = elapsed,
                                    )
                                    val remaining = com.fenyx.jtv.player.ottDeadlineRemainingMs(
                                        ottSession.startElapsedMs,
                                        android.os.SystemClock.elapsedRealtime(),
                                    )
                                    if (canRetry && remaining > 700L) {
                                        ottSession.autoRetriesUsed++
                                        retryCount.intValue = ottSession.autoRetriesUsed
                                        ottSession.retryJob?.cancel()
                                        ottSession.retryJob = launch {
                                            delay(minOf(500L, remaining - 400L))
                                            if (!ottDeadlineExpired) streamRefreshTrigger++
                                        }
                                    } else {
                                        isBuffering = false
                                        val timedOut = ottDeadlineExpired ||
                                            remaining <= 700L ||
                                            (ottErr is com.fenyx.jtv.data.OttError.NetworkFailure && ottErr.message.contains("timed out", ignoreCase = true))
                                        playbackError = PlayerError(
                                            if (timedOut) R.string.player_err_ott_timeout else R.string.player_err_ott_did_not_load,
                                            ErrorAction.Retry,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                return@LaunchedEffect
            }
            com.fenyx.jtv.data.StreamFirst.begin()
            if (cu == null) zapT.apply {
                reload = this.ch == ch.channelNumber.toString() && open.not() && t0 != 0L
                t0 = android.os.SystemClock.elapsedRealtime(); url = 0L; prep = 0L; ready = 0L; keys = 0L
                this.ch = ch.channelNumber.toString(); via = ""; open = true
            } else zapT.open = false
            // Persist the representative (logical) channel for autoplay, not the language sibling, and
            // move it to the front of "Recent". These are DataStore disk writes, so they run in their
            // own child coroutine AFTER prepare() (or once the load has failed) instead of being
            // awaited before the stream request: they used to sit in front of every zap. A child of
            // this effect, so a newer zap cancels a stale write and the last channel/group always
            // come from the same tune.
            val lastId = currentChannel?.id
            val lastGroup = currentGroup
            fun persistLastChannel() = launch {
                lastId?.let { settingsManager.setLastChannelId(it) }
                settingsManager.setLastChannelGroup(lastGroup)
            }
            // Held zap: only the banner follows each step; the stream loads once the keys stop.
            if (zapHold.repeat) {
                delay(ZapHoldSettleMs)
                zapHold.repeat = false
            }
            exoPlayer.stop()
            exoPlayer.clearMediaItems()
            sizeId = currentChannel?.id
            zapPreloader?.dropHanded()
            // After stop/clear: their (synchronous) IDLE callback would clear it again.
            isBuffering = true

            // Own-playlist channels need no Jio sign-in (their streams never go to Jio).
            val authData = settingsManager.authDataFlow.first()
                ?: if (com.fenyx.jtv.data.CustomPlaylist.isCustom(ch.channelNumber)) com.fenyx.jtv.data.JioApiClient.AuthData("", "", "", "", "", "") else null

            if (authData == null) {
                android.util.Log.e("TvPlayer", "Missing auth data")
                persistLastChannel()
                isBuffering = false
                playbackError = PlayerError(R.string.player_err_not_signed_in, ErrorAction.Settings)
                return@LaunchedEffect
            }
            
            val chNumber = ch.channelNumber.toString()
            android.util.Log.d("TvPlayer", "Fetching stream URL for channel $chNumber")
            
            // Each request is capped (StreamFetchTimeoutMs): a hung request is a failed load, not a spinner.
            val result = if (cu != null) {
                // The language copy's own entry for the show (ids differ per copy); without one, the copy the guide showed.
                val feed = kotlinx.coroutines.withTimeoutOrNull(5_000) { com.fenyx.jtv.data.Catchup.onSibling(context, cu, ch) } ?: cu
                val got = fetchWithin(StreamFetchTimeoutMs) {
                    com.fenyx.jtv.data.JioApiClient.getStreamUrl(context, feed.channelNumber.toString(), authData, catchup = feed.toParams())
                }
                if (got.isSuccess || feed == cu) { replayFeed = feed; got } else {
                    replayFeed = cu
                    fetchWithin(StreamFetchTimeoutMs) {
                        com.fenyx.jtv.data.JioApiClient.getStreamUrl(context, cu.channelNumber.toString(), authData, catchup = cu.toParams())
                    }
                }
            } else {
                val retrying = retryCount.intValue > 0
                if (outsideLinkFailed(retrying, zap.via, zap.ready)) zap.outsideFailed = true
                ownStream.only = retrying || zap.outsideFailed
                val own = fetchWithin(StreamFetchTimeoutMs) {
                    com.fenyx.jtv.data.JioApiClient.getStreamUrl(
                        context, chNumber, authData,
                        thirdParty = !ownStream.only,
                        retrying = retrying,
                        preferredSource = serverChoice.takeIf { it != "auto" },
                    )
                }
                // Jio refuses it (not in the plan, e.g. Zee TV): back to the third-party stream, not an error.
                // Also when the 15-minute memory sent it to Jio: forget it, so the fallback really asks the third party.
                // Not when that outside link already failed this zap (Sony Aath, #60): Jio's answer ("not in
                // your plan", "not provided") is then shown at once instead of cycling between the two.
                if (own.isFailure && retryOutsideLink(
                        com.fenyx.jtv.data.ZeeRepository.isZeeChannel(chNumber) ||
                            com.fenyx.jtv.data.ZeeRepository.hasCncVerseForChannel(chNumber),
                        zap.outsideFailed,
                        ownStream.only
                    ) {
                        com.fenyx.jtv.data.JioApiClient.forgetOwnStream(chNumber)
                    }) {
                    ownStream.only = false
                    fetchWithin(StreamFetchTimeoutMs) { com.fenyx.jtv.data.JioApiClient.getStreamUrl(context, chNumber, authData) }
                } else own
            }
            // The zap deadline ran out while the address was being fetched: leave its error up.
            if (zap.gaveUp) return@LaunchedEffect

            if (result.isSuccess) {
                val streamData = result.getOrNull()!!
                val finalUrl = streamData.streamUrl
                zapT.url = android.os.SystemClock.elapsedRealtime(); zapT.via = streamData.via
                zap.via = streamData.via

                // Seed the token holder so the ResolvingDataSource and refresh loop have the current token.
                // A playlist channel with its own cookie keeps it whole (the token holder would replace it).
                val ownCookie = com.fenyx.jtv.data.CustomPlaylist.isCustom(ch.channelNumber) && "Cookie" in streamData.headers
                tokenHolder.set(if (ownCookie) "" else com.fenyx.jtv.data.JioApiClient.extractHdneaToken(finalUrl))
                streamBase.set(finalUrl.substringBefore('?'))
                vodItem = cu == null && isScheduleFileUrl(finalUrl)
                replayEnded = false
                keyHeadersHolder.set(if (streamData.isMpd) emptyMap() else streamData.licenseHeaders)

                // Host only: Xtream links carry the login in the path.
                android.util.Log.d("TvPlayer", "Loading stream: ${android.net.Uri.parse(finalUrl).host} (isMpd: ${streamData.isMpd})")

                // What the MediaSession shows ("now playing"). Live: the channel only, since a show title
                // set here would go stale at the next programme (no reload). Catch-up: the replayed show.
                val mediaItemBuilder = jioMediaItemBuilder(streamData, androidx.media3.common.MediaMetadata.Builder().apply {
                    val name = currentChannel?.name ?: ch.name
                    if (cu != null) setTitle(cu.title).setArtist(name) else setTitle(name)
                }.build())
                val isJwk = streamData.licenseUrl.startsWith("jwk:")

                httpDataSourceFactory.setDefaultRequestProperties(streamData.headers)
                ts.reset()
                ts.replay = cu != null

                // Fast channel switching: the channel preloaded from this very URL, if any.
                val preloaded = if (cu == null) zapPreloader?.take(chNumber, finalUrl) else null
                if (preloaded != null) zapT.via += "+preloaded"
                val mediaSource = preloaded
                    ?: if (isJwk) clearKeySource(context, resolvingDataSourceFactory, streamData, mediaItemBuilder.build())
                    else mediaSourceFactory.createMediaSource(mediaItemBuilder.build())

                withContext(kotlinx.coroutines.Dispatchers.Main) {
                    // A track override belongs to one stream; a new stream picks by preferred language.
                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                        .clearOverridesOfType(androidx.media3.common.C.TRACK_TYPE_AUDIO).build()
                    exoPlayer.setMediaSource(mediaSource)
                    if (resumeMs > 0) exoPlayer.seekTo(resumeMs) // catch-up: same replay, same place
                    exoPlayer.prepare()
                    zapT.prep = android.os.SystemClock.elapsedRealtime()
                    // Never un-pause the user, nor start sound behind Settings/Guide or in the background.
                    exoPlayer.playWhenReady = !userPaused && isActiveState.value &&
                        lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                    ts.paused = userPaused
                }
                persistLastChannel()
            } else {
                persistLastChannel()
                val fetchEx = result.exceptionOrNull()
                val fetchErr = fetchEx?.message ?: ""
                android.util.Log.e("TvPlayer", "Failed to fetch stream: $fetchErr")
                // No stream for this channel: drop the old one so its last frame doesn't sit under the
                // new channel's name and error (issue #4).
                withContext(kotlinx.coroutines.Dispatchers.Main) { exoPlayer.clearMediaItems(); zapPreloader?.dropHanded() }
                // Jio refusing the channel, or its stream being gone from the CDN, won't fix itself in
                // the next few seconds — say so at once instead of retrying 5x and then blaming the login.
                if (cu != null && fetchEx !is com.fenyx.jtv.data.JioApiClient.SessionExpiredException &&
                    (fetchEx is com.fenyx.jtv.data.JioApiClient.ChannelBlockedException || retryCount.intValue >= 2)) {
                    // Catch-up: Jio won't hand out this show (any more). Say so; live is one press away.
                    isBuffering = false
                    playbackError = PlayerError(R.string.player_err_no_replay, ErrorAction.GoLive, ErrorAction.Retry)
                } else if (fetchEx is com.fenyx.jtv.data.JioApiClient.SessionExpiredException) {
                    isBuffering = false
                    playbackError = if (playerSetupMode == "server" || playerSetupMode == "jtv")
                        PlayerError(R.string.player_err_server_sign_in_expired, ErrorAction.Retry)
                    else PlayerError(R.string.player_err_sign_in_expired, ErrorAction.Settings, ErrorAction.Retry)
                } else if (fetchEx is com.fenyx.jtv.data.JioApiClient.AllChannelsRefusedException) {
                    isBuffering = false
                    playbackError = if (playerSetupMode == "server" || playerSetupMode == "jtv")
                        PlayerError(R.string.player_err_all_refused_server, ErrorAction.Retry)
                    else PlayerError(R.string.player_err_all_refused, ErrorAction.Retry, ErrorAction.Settings)
                } else if (fetchEx is com.fenyx.jtv.data.JioApiClient.ChannelBlockedException) {
                    isBuffering = false
                    playbackError = PlayerError(
                        if (fetchEx is com.fenyx.jtv.data.JioApiClient.ChannelNotInPlanException) R.string.error_not_in_plan
                        else R.string.player_err_not_provided,
                        ErrorAction.NextChannel, ErrorAction.Retry)
                } else if (fetchEx is com.fenyx.jtv.data.JioApiClient.OutsideSourceDownException) {
                    isBuffering = false
                    playbackError = PlayerError(R.string.player_err_source_down, ErrorAction.NextChannel, ErrorAction.Retry)
                } else if (fetchEx is com.fenyx.jtv.data.JioApiClient.ChannelUnavailableException) {
                    isBuffering = false
                    playbackError = PlayerError(R.string.player_err_offline, ErrorAction.Retry, ErrorAction.NextChannel)
                // Let the auto-recovery budget retry transient fetch failures; only show the error
                // once it's exhausted, so a one-off hiccup doesn't flash a message.
                } else if (retryCount.intValue >= 5) {
                    isBuffering = false
                    // A persistent 401/403 after the built-in credential refresh means the upstream
                    // Jio login is dead — retrying won't help. In server/JTV mode that's fixed by
                    // re-logging-in the Jio account on the server, so say so instead of "press OK".
                    val authExpired = fetchErr.contains("401") || fetchErr.contains("403")
                    playbackError = when {
                        authExpired && (playerSetupMode == "server" || playerSetupMode == "jtv") ->
                            PlayerError(R.string.player_err_server_sign_in_expired, ErrorAction.Retry)
                        authExpired -> PlayerError(R.string.player_err_sign_in_expired, ErrorAction.Settings, ErrorAction.Retry)
                        else -> PlayerError(R.string.player_err_did_not_load, ErrorAction.Retry, ErrorAction.NextChannel)
                    }
                } else {
                    retryCount.intValue++
                    delay(800L * retryCount.intValue)
                    streamRefreshTrigger++
                }
            }
        }
    }

    // Buffering watchdog. A stuck first load (common right after setup: the stream is fetched and
    // prepare()d, but playback never leaves STATE_BUFFERING and no PlaybackException is thrown, so the
    // onPlayerError retry path can't fire) used to sit on the spinner forever until the user changed a
    // player setting by hand. The real cause is the AudioTrack for our explicit audio session not
    // starting until an audio effect is bound (see AudioEnhancer) — so recovery ESCALATES:
    //   1) re-attach the audio effect (audioKick) — the same thing the manual "Voice Boost" toggle did;
    //   2) if that still doesn't help, re-fetch the stream URL (streamRefreshTrigger);
    //   3) finally, surface an actionable error instead of an endless spinner.
    // Reset per channel so every zap gets a fresh recovery budget.
    LaunchedEffect(playingChannel) { kickCount.intValue = 0 }
    // A channel that never started (no READY yet this zap) gets no audio kicks (they only help a stalled
    // AudioTrack) and at most one re-fetch, after 12 s so a slow start isn't cut off; the zap deadline
    // below then ends it with an error instead of a minute or two of spinner.
    LaunchedEffect(isBuffering, playingChannel, streamRefreshTrigger, audioKick) {
        if (isBuffering && playingChannel != null && playbackError == null && !userPaused) {
            if (ottItem != null) {
                delay(6_000)
                if (isBuffering && playbackError == null && !userPaused) {
                    when {
                        !ottSession.firstFrameRendered -> {
                            if (com.fenyx.jtv.player.shouldRunOttWatchdogKick(ottSession.manifestLoaded, false, kickCount.intValue)) {
                                kickCount.intValue++
                                audioKick++
                            } else if (!ottDeadlineExpired &&
                                ottSession.autoRetriesUsed < com.fenyx.jtv.player.OTT_MAX_AUTO_RETRIES &&
                                com.fenyx.jtv.player.ottDeadlineRemainingMs(ottSession.startElapsedMs, android.os.SystemClock.elapsedRealtime()) > 1_000L
                            ) {
                                captureOttPosition("watchdog")
                                ottSession.autoRetriesUsed++
                                retryCount.intValue = ottSession.autoRetriesUsed
                                streamRefreshTrigger++
                            }
                        }
                        kickCount.intValue < 3 -> {
                            kickCount.intValue++
                            audioKick++
                        }
                        ottSession.authRecovery.inFlight -> Unit
                        retryCount.intValue < 3 -> {
                            captureOttPosition("watchdog")
                            retryCount.intValue++
                            streamRefreshTrigger++
                        }
                        else -> {
                            captureOttPosition("watchdog_exhausted")
                            isBuffering = false
                            playbackError = PlayerError(R.string.player_err_ott_did_not_load, ErrorAction.Retry)
                        }
                    }
                }
                return@LaunchedEffect
            }
            val started = zap.ready
            delay(stuckAfterMs(started, reopen.opening))
            if (isBuffering && playbackError == null && !userPaused && !zap.gaveUp && !reopen.waiting) {
                when {
                    !started && retryCount.intValue >= 1 -> {} // left to the zap deadline
                    started && kickCount.intValue < 3 && !stallNeedsReload(
                        com.fenyx.jtv.data.CustomPlaylist.isCustom(playingChannel?.channelNumber ?: 0) ||
                            com.fenyx.jtv.player.isPartnerStream(streamBase.get()),
                        exoPlayer.totalBufferedDuration,
                    ) -> {
                        kickCount.intValue++
                        android.util.Log.d("TvPlayer", "Buffering watchdog: audio kick ${kickCount.intValue}")
                        audioKick++
                    }
                    started && com.fenyx.jtv.data.CustomPlaylist.isCustom(playingChannel?.channelNumber ?: 0) -> reopenPlaylist("stuck")
                    retryCount.intValue < 5 -> {
                        retryCount.intValue++
                        android.util.Log.d("TvPlayer", "Buffering watchdog: re-fetch ${retryCount.intValue}")
                        streamRefreshTrigger++
                    }
                    else -> {
                        isBuffering = false
                        playbackError = PlayerError(R.string.player_err_picture_stopped, ErrorAction.Retry, ErrorAction.NextChannel)
                    }
                }
            }
        }
    }

    // Zap deadline: nothing on screen ZapDeadlineMs after a zap, Retry or the return from the background,
    // and no error either (a stuck fetch, a stream that never starts): stop and say so. Restarted by
    // each of those, so a slow channel that does start, catch-up and later stalls are untouched.
    LaunchedEffect(exoPlayer, playingChannel, activeReplay, prefsLoaded, loadAttempt) {
        if (ottItem != null || !prefsLoaded || playingChannel == null) return@LaunchedEffect
        zap.ready = false
        delay(ZapDeadlineMs)
        if (zap.ready || zap.gaveUp || exoPlayer.playbackState == Player.STATE_READY) return@LaunchedEffect
        if (playbackError != null || userPaused || background.stopped || replayEnded) return@LaunchedEffect
        android.util.Log.w("TvPlayer", "Zap deadline: nothing played in ${ZapDeadlineMs / 1000} s, giving up")
        zap.gaveUp = true
        exoPlayer.stop()
        isBuffering = false
        playbackError = PlayerError(R.string.player_err_did_not_load, ErrorAction.Retry, ErrorAction.NextChannel)
    }

    // ─── Transparent token refresh ───
    // The Jio `__hdnea__` token expires ~120s after issue. This loop fetches a fresh stream URL a few
    // seconds BEFORE expiry and publishes the new token to tokenHolder, so the ResolvingDataSource
    // keeps rewriting requests with a valid token. Playback never sees a 403 -> no reload, no buffering.
    // Catch-up: keyed on the replay too, and it asks geturl for the SAME catch-up programme, so a
    // replay's token is only ever refreshed from a replay URL (never swapped for the live stream's).
    // Also keyed on the reload trigger, so a loop that stopped on a tokenless URL restarts after a reload.
    LaunchedEffect(exoPlayer, playingChannel, activeReplay, streamRefreshTrigger, ottKey) {
        val ch = playingChannel ?: return@LaunchedEffect
        if (ottItem != null) {
            com.fenyx.jtv.player.ottTokenRefreshLoop(
                waitForResolvedToken = { ottResolvedTokenState.first { it } },
                currentToken = { tokenHolder.get() },
                extractExpiryEpochSec = { com.fenyx.jtv.data.JioApiClient.extractTokenExpiryEpochSec(it) },
                nowMs = { com.fenyx.jtv.data.JioClock.nowMs() },
                delayMs = { delay(it) },
                isPlaybackActive = { playbackError == null && exoPlayer.playbackState != Player.STATE_IDLE },
                refreshToken = {
                    if (settingsManager.authDataFlow.first() == null) return@ottTokenRefreshLoop null
                    val res = fetchWithin(StreamFetchTimeoutMs) {
                        when (val o = com.fenyx.jtv.data.OttRepository.resolvePlayback(context, ottItem)) {
                            is com.fenyx.jtv.data.OttResult.Success -> Result.success(o.data.streamData)
                            is com.fenyx.jtv.data.OttResult.Failure -> Result.failure(Exception("OTT refresh error"))
                        }
                    }
                    res.getOrNull()?.let {
                        com.fenyx.jtv.player.acceptRefreshedOttToken(
                            currentBaseUrl = streamBase.get(),
                            newUrl = it.streamUrl,
                            extractToken = com.fenyx.jtv.data.OttRepository::extractOttHdneaToken,
                        )
                    }
                },
                onTokenUpdated = { newToken ->
                    tokenHolder.set(newToken)
                    android.util.Log.d("TvPlayer", "OTT token refreshed")
                },
            )
            return@LaunchedEffect
        }
        if (com.fenyx.jtv.data.CustomPlaylist.isCustom(ch.channelNumber)) return@LaunchedEffect // no Jio token to keep fresh
        val cu = activeReplay
        while (true) {
            val token = tokenHolder.get()
            val expSec = com.fenyx.jtv.data.JioApiClient.extractTokenExpiryEpochSec(token)
            val nowSec = com.fenyx.jtv.data.JioClock.nowMs() / 1000
            // Refresh 15s before expiry; if we can't read an expiry, re-check in 60s.
            val waitMs = if (expSec > 0) ((expSec - nowSec - 15) * 1000).coerceIn(5_000, 110_000)
                         else 60_000L
            delay(waitMs)

            // Nothing is playing while an error is on screen (e.g. "sign-in expired"); polling then
            // only re-runs failing refreshes every minute. The user's OK press reloads the stream.
            // Same when the player is stopped (background / standby): the return loads a fresh stream.
            if (playbackError != null || exoPlayer.playbackState == Player.STATE_IDLE) continue
            val authData = settingsManager.authDataFlow.first() ?: continue
            val res = fetchWithin(StreamFetchTimeoutMs) {
                if (cu != null) (replayFeed ?: cu).let { com.fenyx.jtv.data.JioApiClient.getStreamUrl(
                    context, it.channelNumber.toString(), authData, catchup = it.toParams(), useCache = false)
                } else com.fenyx.jtv.data.JioApiClient.getStreamUrl(
                    context, ch.channelNumber.toString(), authData, useCache = false, thirdParty = !ownStream.only
                )
            }
            if (res.isSuccess) {
                val newUrl = res.getOrNull()!!.streamUrl
                val newToken = com.fenyx.jtv.data.JioApiClient.extractHdneaToken(newUrl)
                // Schedule file: geturl may already point at the NEXT programme's file; its token is for
                // that file, so only take it when it is the same file (never reload mid-programme).
                // Catch-up: likewise only for the same replay file.
                if ((vodItem || cu != null) && newUrl.substringBefore('?') != streamBase.get()) continue
                if (newToken.isEmpty()) {
                    // This channel's URLs carry no expiring token, so there is nothing to keep fresh.
                    android.util.Log.d("TvPlayer", "No token on channel ${ch.channelNumber}; stopping refresh loop")
                    return@LaunchedEffect
                }
                tokenHolder.set(newToken)
                android.util.Log.d("TvPlayer", "Token refreshed for channel ${ch.channelNumber}")
            }
        }
    }

    // ─── Zap prefetch / fast channel switching ───
    // Once the channel has been playing for ~1.5 s, resolve the stream URL of the channel a zap up and
    // a zap down would land on (same wrap-around as doZap, same language feed the zap would pick), so
    // that zap skips the geturl round trip. Sequential on IO and cancelled as soon as the channel
    // changes. JioApiClient keeps at most 6 entries, each until its token is ~20 s from expiry, and
    // never caches recorded-schedule (SonyLIV) files.
    // With fast channel switching (zapPreloader != null) each neighbour is also preloaded from that URL
    // (manifest, DRM keys, a few seconds of media; no second player or decoder), and the round repeats
    // every FastZap.RECHECK_MS so a renewed URL gets a fresh preload. Not during catch-up or schedule
    // files, and in Auto not on a metered network.
    LaunchedEffect(exoPlayer, playingChannel, currentChannels, currentIndex, prefsLoaded, streamRefreshTrigger) {
        if (ottItem != null) return@LaunchedEffect
        val playing = playingChannel ?: return@LaunchedEffect
        if (!prefsLoaded) return@LaunchedEffect
        while (exoPlayer.playbackState != Player.STATE_READY) delay(250)
        delay(1_500)
        if (exoPlayer.playbackState != Player.STATE_READY || playbackError != null) return@LaunchedEffect
        val list = currentChannels
        // (list index, channel number the zap would ask for)
        val targets = com.fenyx.jtv.data.zapNeighbourIndices(currentIndex, list.size)
            .mapNotNull { i -> list.getOrNull(i)?.let { i to it } }
            .filter { (_, ch) -> mayOpenNeighbour(playing.source, ch.source, public = com.fenyx.jtv.data.CustomPlaylist.preloadData(context, ch.id) != null) }
            .map { (i, ch) -> i to (variantsFor(ch.id).firstOrNull { it.langCode == language }?.channel ?: ch) }
            .map { (i, ch) -> Triple(i, ch.channelNumber.toString(), ch.name) }
            .filter { it.second != playing.channelNumber.toString() }
            .distinctBy { it.second }
        val pre = zapPreloader
        var round = 0
        while (true) {
            // Only while this channel plays in the foreground: not behind Settings/Guide, not stopped in
            // the background or standby, not on an error, catch-up or schedule file.
            val preloadNow = pre != null && activeReplay == null && !vodItem && isActiveState.value &&
                !background.stopped && playbackError == null &&
                lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                com.fenyx.jtv.data.FastZap.mayPreloadNow(fastZapMode, com.fenyx.jtv.player.ZapPreloader.meteredNow(context))
            // Later rounds exist only to renew preloads: with preloading paused, ask Jio for nothing.
            if (round++ > 0 && !preloadNow) {
                pre?.prune(emptySet(), exoPlayer.currentMediaItem)
                delay(com.fenyx.jtv.data.FastZap.RECHECK_MS)
                continue
            }
            pre?.setPlaying(currentIndex)
            for ((index, id, name) in targets) {
                val own = com.fenyx.jtv.data.CustomPlaylist.isCustom(id)
                val ownData = if (own) com.fenyx.jtv.data.CustomPlaylist.preloadData(context, id) else null
                val auth = settingsManager.authDataFlow.first() ?: if (own) null else return@LaunchedEffect
                val ok = if (own || auth == null) ownData != null else com.fenyx.jtv.data.JioApiClient.prefetchStreamUrl(context, id, auth)
                android.util.Log.d("TvPlayer", "Prefetch $id: ${if (ok) "cached" else "skipped"}")
                if (!ok || !preloadNow || pre == null) continue
                val sd = ownData ?: auth?.let { com.fenyx.jtv.data.JioApiClient.peekPrefetched(id, it) } ?: continue
                if (!com.fenyx.jtv.data.FastZap.canPreload(sd)) continue
                pre.preload(id, sd.streamUrl, index, currentIndex, exoPlayer) { handedOver ->
                    preloadSource(context, id, name, sd, handedOver, tokenHolder, keyHeadersHolder)
                }
            }
            pre?.prune(if (preloadNow) targets.map { it.second }.toSet() else emptySet(), exoPlayer.currentMediaItem)
            if (pre == null) break
            delay(com.fenyx.jtv.data.FastZap.RECHECK_MS)
        }
    }

    // Recorded-schedule channels: start at the scheduled position, move on at the programme end.
    // Keyed on each load (streamRefreshTrigger) so every new file gets its own start seek + end timer.
    LaunchedEffect(vodItem, playingChannel, streamRefreshTrigger) {
        if (!vodItem) return@LaunchedEffect
        // Only Jio's: a file in an own playlist isn't cut to that playlist's guide.
        if (playingChannel?.let { com.fenyx.jtv.data.CustomPlaylist.isCustom(it.channelNumber) } == true) return@LaunchedEffect
        val ids = listOfNotNull(playingChannel?.id, currentChannel?.id).distinct()
        if (ids.isEmpty() || vm == null) return@LaunchedEffect
        ids.forEach { vm.fetchNativeEpgIfMissing(it) }
        fun programme(m: Map<String, List<com.fenyx.jtv.data.EpgProgram>>): com.fenyx.jtv.data.EpgProgram? {
            val now = com.fenyx.jtv.data.JioClock.nowMs()
            return ids.firstNotNullOfOrNull { id -> m[id]?.firstOrNull { it.startMs <= now && now < it.stopMs } }
        }
        val p = kotlinx.coroutines.withTimeoutOrNull(15_000) { vm.epgData.first { programme(it) != null } }
            ?.let { programme(it) } ?: return@LaunchedEffect
        // (a) Once the file is ready, jump to where the broadcast is now (only if that's inside the file).
        val ready = kotlinx.coroutines.withTimeoutOrNull(30_000) {
            while (exoPlayer.playbackState != Player.STATE_READY) delay(200)
            true
        } ?: false
        ts.scheduleStartMs = p.startMs
        if (ready) {
            val target = com.fenyx.jtv.data.JioClock.nowMs() - p.startMs
            val dur = exoPlayer.duration
            if (dur != androidx.media3.common.C.TIME_UNSET && target in 5_000 until dur - 5_000 &&
                kotlin.math.abs(exoPlayer.currentPosition - target) > 5_000) {
                android.util.Log.d("TvPlayer", "Schedule file: start at ${target / 1000}s of ${dur / 1000}s")
                exoPlayer.seekTo(target)
            }
            ts.update(exoPlayer)
        }
        // (b) The programme's end (+2 s): fetch the next programme's file.
        val wait = p.stopMs + 2_000 - com.fenyx.jtv.data.JioClock.nowMs()
        if (wait > 0) delay(wait)
        android.util.Log.d("TvPlayer", "Schedule: programme over, loading the next one")
        streamRefreshTrigger++
    }

    // Apply audio enhancements whenever the session id or any audio setting changes.
    // - dialogueProcessor: center-channel voice isolation (live, no rebuild needed), level 0..4
    // - audioEnhancer: LoudnessEnhancer makeup/normalize bound to the session id
    LaunchedEffect(dialogueProcessor, voiceBoost) {
        dialogueProcessor.setLevel(voiceBoost)
    }
    LaunchedEffect(audioSessionId, voiceBoost, audioNormalize, audioKick) {
        audioEnhancer.apply(audioSessionId, audioNormalize, voiceBoost)
    }
    DisposableEffect(Unit) {
        onDispose { audioEnhancer.release() }
    }

    // Release the player when it is replaced (hardware-decoder toggle) or the screen leaves.
    DisposableEffect(builtPlayer) {
        onDispose {
            captureOttPosition()
            ottSession.retryJob?.cancel()
            exoPlayer.volume = 0f
            exoPlayer.stop()
            exoPlayer.clearMediaItems()
            exoPlayer.release()
            builtPlayer.preloader?.release()
            com.fenyx.jtv.player.WarmPlayer.closed(builtPlayer)
        }
    }

    // When the TV player is obscured by another screen (e.g. Settings or Guide), pause playback
    // so no ghost audio plays and hardware decoders are relieved. Resume when returning to top.
    LaunchedEffect(isActive) {
        if (!isActive) {
            exoPlayer.pause()
        } else if (!userPaused && prefsLoaded) {
            exoPlayer.play()
        }
    }

    // Stop playback when the app is backgrounded (Home / app switch) so audio doesn't keep playing in
    // the background, and resume when it returns to the foreground (unless the user had paused).
    val userPausedState = rememberUpdatedState(userPaused)
    val ottEndedState = rememberUpdatedState(ottEnded)
    DisposableEffect(lifecycleOwner, exoPlayer) {
        // A paused live stream keeps its old buffer and token, so after standby it would replay stale video
        // and then fail. Stop it instead and load a fresh stream (new URL, token, live edge) on return.
        // A user pause or PiP (the video stays on screen) keeps the old pause-only behaviour.
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP ->
                    if (userPausedState.value || ottEndedState.value || Pip.inPip.value || Pip.entering.value) exoPlayer.pause()
                    else {
                        captureOttPosition()
                        ottSession.retryJob?.cancel()
                        exoPlayer.stop()
                        background.stopped = true
                        // Nothing stays preloaded in the background (ON_START loads afresh).
                        zapPreloader?.prune(emptySet(), null)
                    }
                Lifecycle.Event.ON_START -> {
                    // The load effect re-runs on the trigger (fresh URL) and keeps Settings-on-top silent.
                    if (background.stopped && !ottEndedState.value) {
                        background.stopped = false
                        if (ottItem != null) {
                            ottSession.startElapsedMs = android.os.SystemClock.elapsedRealtime()
                            ottSession.autoRetriesUsed = 0
                            ottSession.manifestLoaded = false
                            ottSession.firstFrameRendered = false
                            ottSession.authRecovery.reset()
                            ottDeadlineExpired = false
                            ottAttemptToken++
                        } else {
                            if (com.fenyx.jtv.data.CustomPlaylist.isCustom(playingRef.value?.channelNumber ?: 0)) {
                                reopen.cancel(); retryCount.intValue = 0
                            }
                            loadAttempt++
                        }
                        streamRefreshTrigger++
                    }
                    else if (!userPausedState.value && !ottEndedState.value) exoPlayer.play()
                    if (!userPausedState.value && !ottEndedState.value && !mini) ui.showBanner()
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // ─────────────────────────── v2 overlay + key model ───────────────────────────

    val isTv = Jtv.isTv
    val portrait = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_PORTRAIT
    // Phone portrait has no banner state (its info is always on screen), so Back skips that step.
    val isPhone = Jtv.form == FormFactor.Phone
    val phonePortrait = isPhone && portrait
    // Tablet: the expanded player is a page (two columns when wide, else the phone page) until the
    // user asks for full screen. Saved, so turning the tablet while full screen stays full screen.
    val isTablet = Jtv.form == FormFactor.Tablet
    var tabletFull by rememberSaveable { mutableStateOf(false) }
    val tabletPage = isTablet && !tabletFull
    val tabletTwoColumn = tabletPage && LocalConfiguration.current.screenWidthDp >= TabletTwoColumnMinWidthDp
    // A page with the info always on screen (no banner step for Back).
    val pagePlayer = phonePortrait || tabletPage
    val errorFocus = remember { FocusRequester() }
    // Plain (non-state) bookkeeping for the hold-OK gesture and Back de-duplication.
    val press = remember {
        object {
            var job: kotlinx.coroutines.Job? = null
            var longFired = false
            var swallow = false
            /** OK went down here in clean/banner state (a key-up alone, e.g. after tuning from the rail, is ignored). */
            var downSeen = false
            var lastKeyBack = 0L
        }
    }
    var numberJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    // Mouse / air-mouse: only real movement (PointerMoveThreshold from where it last counted) shows chrome.
    val density = androidx.compose.ui.platform.LocalDensity.current
    val pointerGate = remember(density) { PointerMoveGate(with(density) { PointerMoveThreshold.toPx() }) }

    // Phone "Full screen": lock landscape until the phone is actually turned, then hand rotation back
    // to the sensor (so turning it upright again returns to the portrait page). "Exit full screen" does
    // the same towards portrait. With auto-rotate off the lock simply stays until the other button.
    val activity = remember(context) { context.findActivity() }
    var orientationLock by remember { mutableStateOf<Int?>(null) } // null = not locked by us
    fun setFullScreen(on: Boolean) {
        // Tablet: no rotation games, just the full-screen video and back to the page.
        if (isTablet) {
            tabletFull = on
            ui.showBanner()
            return
        }
        val a = activity ?: return
        val lock = if (on) android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                   else android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        a.requestedOrientation = lock
        orientationLock = lock
    }
    DisposableEffect(activity, orientationLock) {
        val a = activity
        val lock = orientationLock
        val autoRotate = a != null && runCatching {
            android.provider.Settings.System.getInt(a.contentResolver, android.provider.Settings.System.ACCELEROMETER_ROTATION) == 1
        }.getOrDefault(false)
        val listener = if (a != null && lock != null && autoRotate) {
            object : android.view.OrientationEventListener(a) {
                override fun onOrientationChanged(deg: Int) {
                    if (deg == ORIENTATION_UNKNOWN) return
                    val landscape = deg in 60..120 || deg in 240..300
                    val upright = deg <= 25 || deg >= 335
                    val wantLand = lock == android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                    if ((wantLand && landscape) || (!wantLand && upright)) {
                        a.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                        disable()
                    }
                }
            }.also { if (it.canDetectOrientation()) it.enable() }
        } else null
        onDispose { listener?.disable() }
    }
    // Leaving the player always gives rotation back.
    DisposableEffect(activity) {
        onDispose {
            if (orientationLock != null) activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // System bars (phone/tablet): hidden only in true full screen (phone landscape, tablet full
    // screen). The portrait phone page and the tablet page keep the status bar, laid out below it.
    // TV has no system bars at all (MainActivity). Mini: the app's own state, so nothing to do.
    val trueFullScreen = !isTv && !mini && !pagePlayer
    val appLight = appColors.bg.luminance() > 0.5f
    val hostView = androidx.compose.ui.platform.LocalView.current
    DisposableEffect(activity, trueFullScreen, mini, phonePortrait, appLight) {
        val window = activity?.window
        val ctl = if (!isTv && window != null) androidx.core.view.WindowInsetsControllerCompat(window, hostView) else null
        val bars = androidx.core.view.WindowInsetsCompat.Type.systemBars()
        if (ctl != null && !mini) {
            if (trueFullScreen) {
                ctl.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                ctl.hide(bars)
            } else {
                ctl.show(bars)
                // The phone page is always dark: light icons on it, whatever the app theme.
                if (phonePortrait) {
                    ctl.isAppearanceLightStatusBars = false
                    ctl.isAppearanceLightNavigationBars = false
                }
            }
        }
        onDispose {
            ctl?.show(bars)
            ctl?.isAppearanceLightStatusBars = appLight
            ctl?.isAppearanceLightNavigationBars = appLight
        }
    }

    val browseGroups = remember(groups, currentGroup) {
        playerGroups(groups, currentGroup)
    }

    // Banner on every tune.
    LaunchedEffect(currentChannel?.id) { if (currentChannel != null) ui.showBanner() }
    // Catch-up: the strap ("Replay · …") on every replay start too; the end panel only while expanded.
    LaunchedEffect(activeReplay) { if (activeReplay != null && !mini) ui.showBanner() }
    // A start-over (the show on now, from its start) has no end panel: it goes back to live instead.
    val replayEndShown = replayEnded && activeReplay != null && !activeReplay.isStartOver && !mini && playbackError == null

    fun setPaused(p: Boolean) {
        if (p) { exoPlayer.pause(); userPaused = true } else { exoPlayer.play(); userPaused = false }
        ts.paused = userPaused
        ts.update(exoPlayer)
    }

    // Timeshift polling: at most every 500 ms, and only while the controls / strap are up or the user
    // has paused (nothing reads the values otherwise; while playing behind live the offset is constant).
    LaunchedEffect(exoPlayer, mini) {
        if (mini) return@LaunchedEffect
        snapshotFlow {
            val ov = ui.overlay
            ov == PlayerOverlay.Banner || ov == PlayerOverlay.Controls || userPaused
        }.collectLatest { active ->
            if (active) while (true) {
                ts.update(exoPlayer)
                delay(500)
            }
        }
    }

    /** Seek inside the live window; at (or past) the right end it means live. Keeps play/pause as is. */
    fun commitSeek(ms: Long) {
        if (!ts.seekable) return
        if (ts.ott) {
            val t = ms.coerceIn(0L, ts.spanMs.coerceAtLeast(0L))
            exoPlayer.seekTo(t)
            ts.positionMs = t
            ottResume.recordUserSeek(ottKey, t, true)
            savedOttTitleId = ottResume.titleId
            savedOttPositionMs = ottResume.positionMs
        } else if (ts.vod) {
            val t = ms.coerceIn(0L, (ts.spanMs - 1_000).coerceAtLeast(0L))
            exoPlayer.seekTo(t)
            ts.positionMs = t
        } else if (ms >= ts.spanMs - LiveToleranceMs) {
            exoPlayer.seekToDefaultPosition()
            ts.positionMs = ts.spanMs
        } else {
            val t = ms.coerceAtLeast(0L)
            exoPlayer.seekTo(t)
            ts.positionMs = t
        }
        ui.bannerToken++
    }

    // ── Catch-up actions ──
    /** Leave the replay: the same channel, live (the load effect re-tunes on the change). */
    fun exitReplay() {
        replay = null
        replayEnded = false
        playbackError = null
        retryCount.intValue = 0
        ui.showBanner()
    }

    /** "Watch next programme": replay the show after the one that ended, else go live. */
    fun replayNext(next: com.fenyx.jtv.data.EpgProgram?) {
        val ch = currentChannel
        val req = if (ch != null && next != null) com.fenyx.jtv.data.Catchup.request(ch, next) else null
        if (req == null) { exitReplay(); return }
        replay = req
        replayEnded = false
        ui.showBanner()
    }

    /** "Watch from the start": the show on now, replayed from its start up to a minute ago. */
    fun doWatchFromStart(p: com.fenyx.jtv.data.EpgProgram) {
        val req = currentChannel?.let { com.fenyx.jtv.data.Catchup.startOver(it, p) } ?: return
        replay = req
        replayEnded = false
        playbackError = null
        retryCount.intValue = 0
        ui.showBanner()
    }

    // The start-over recording caught up with the broadcast: carry on live (the show is still on).
    LaunchedEffect(replayEnded) { if (replayEnded && activeReplay?.isStartOver == true) exitReplay() }
    // ── end catch-up actions ──

    fun doGoLive() {
        if (ottItem != null || ts.ott) return
        if (replay != null) { exitReplay(); return } // catch-up: "Go live"
        if (ts.vod) {
            // Back to schedule: where the broadcast is now.
            val t = ts.scheduleMs
            android.util.Log.d("TvPlayer", "Back to schedule: ${t / 1000}s")
            if (t >= 0) { exoPlayer.seekTo(t); ts.positionMs = t }
            setPaused(false)
            ui.bannerToken++
            return
        }
        exoPlayer.seekToDefaultPosition()
        ts.positionMs = ts.spanMs
        setPaused(false)
        ts.positionMs = ts.spanMs
        ui.bannerToken++
    }

    /** [held]: from a key repeat; the stream then loads only once the hold ends. */
    fun doZap(delta: Int, held: Boolean = false) {
        if (ottItem != null) return
        val n = currentChannels.size
        if (n == 0) return
        zapHold.repeat = held
        replay = null; replayEnded = false // catch-up: a zap goes to the live neighbour
        userPaused = false // a channel the user picked always starts playing
        currentIndex = ((currentIndex + delta) % n + n) % n
        ui.showBanner()
    }

    fun doTune(group: String?, index: Int) {
        val list = if (group == currentGroup) currentChannels else resolveGroup(group)
        if (list.isEmpty()) return
        replay = null; replayEnded = false // catch-up: tuning anywhere is live
        userPaused = false
        zapHold.repeat = false
        currentGroup = group
        currentIndex = index.coerceIn(0, list.size - 1)
        // Set now, not in SideEffect, so the remap on the group's list change keeps this target.
        playingId = list[currentIndex].id
        ui.overlay = PlayerOverlay.Banner
        ui.bannerToken++
    }

    fun doRetry() {
        captureOttPosition("manual_retry")
        ottSession.retryJob?.cancel()
        ottSession.startElapsedMs = android.os.SystemClock.elapsedRealtime()
        ottSession.autoRetriesUsed = 0
        ottSession.manifestLoaded = false
        ottSession.firstFrameRendered = false
        ottSession.authRecovery.reset()
        ottDeadlineExpired = false
        ottEnded = false
        playbackError = null
        reopen.cancel()
        retryCount.intValue = 0
        if (ottItem != null) kickCount.intValue = 0
        zap.gaveUp = false; zap.serverErrors = 0
        if (ottItem == null) loadAttempt++ // a fresh zap deadline
        isBuffering = true
        ottAttemptToken++
        streamRefreshTrigger++
    }

    // The internet went away and is back: load the channel again by itself, whether it already shows an error or is
    // still between two tries. A channel that kept playing from its buffer is left alone.
    var internet by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        com.fenyx.jtv.player.internetUsable(context).collect { usable ->
            val back = usable && !internet
            internet = usable
            if (!back || background.stopped) return@collect
            val stuck = playbackError?.let { endsWithInternet(it.message) } ?: (isBuffering && retryCount.intValue > 0)
            if (stuck) {
                android.util.Log.d("TvPlayer", "Internet is back: loading the channel again")
                doRetry()
            }
        }
    }

    val shownError = playbackError?.let { if (!internet && endsWithInternet(it.message)) it.copy(message = R.string.player_err_no_internet) else it }

    // MediaSession while the player is up: Google Assistant ("pause"), headset / Bluetooth media keys and
    // the Android TV "now playing" card. Media keys the player's own key handling consumes never reach it;
    // D-pad / OK aren't media keys. Play / pause go through setPaused, so they count as a user pause.
    val sessionCalls = rememberUpdatedState(object {
        fun paused(p: Boolean) = setPaused(p)
        fun retry() = doRetry()
    })
    DisposableEffect(exoPlayer) {
        val player = object : androidx.media3.common.ForwardingPlayer(exoPlayer) {
            override fun play() = sessionCalls.value.paused(false)
            override fun pause() = sessionCalls.value.paused(true)
            override fun setPlayWhenReady(playWhenReady: Boolean) = sessionCalls.value.paused(!playWhenReady)
            override fun stop() = sessionCalls.value.paused(true)
            // Play from idle (stopped / error): load a fresh URL and token, never the stale source.
            override fun prepare() = sessionCalls.value.retry()
        }
        val session = androidx.media3.session.MediaSession.Builder(context, player)
            .setId("jtv-player-${System.identityHashCode(exoPlayer)}")
            .build()
        onDispose { session.release() }
    }

    fun openBrowse() {
        if (ottItem != null) return
        val gs = browseGroups
        var g: String = currentGroup ?: MainViewModel.GROUP_ALL
        var list = resolveGroup(g)
        if (list.isEmpty()) {
            g = gs.firstOrNull { resolveGroup(it).isNotEmpty() } ?: return
            list = resolveGroup(g)
        }
        ui.browseGroup = g
        ui.browseIndex = list.indexOfFirst { it.id == currentChannel?.id }.coerceAtLeast(0)
        ui.browseFocusToken++
        ui.overlay = PlayerOverlay.Browse
    }

    fun browseCategory(delta: Int) {
        val gs = browseGroups
        if (gs.isEmpty()) return
        var i = gs.indexOf(ui.browseGroup ?: MainViewModel.GROUP_ALL).coerceAtLeast(0)
        // Skip empty categories so focus always has a tile to land on.
        repeat(gs.size) {
            i = ((i + delta) % gs.size + gs.size) % gs.size
            val list = resolveGroup(gs[i])
            if (list.isNotEmpty()) {
                ui.browseGroup = gs[i]
                ui.browseIndex = list.indexOfFirst { it.id == currentChannel?.id }.takeIf { it >= 0 } ?: 0
                ui.browseFocusToken++
                return
            }
        }
    }

    /**
     * Shown channel number (Jio's, or a playlist's own) → (group, index): the current category first,
     * then the playing channel's own source (JioTV or that playlist), then all channels.
     */
    fun findByNumber(num: Int): Pair<String?, Int>? {
        // Favourites are numbered by position (1, 2, 3…), as the lists show them (#7).
        if (currentGroup == MainViewModel.GROUP_FAVORITES && num in 1..currentChannels.size) return currentGroup to num - 1
        val src = currentChannel?.source.orEmpty()
        // All / Recent hold every source: the playing channel's own source first there too.
        val i = currentChannels.indexOfFirst { it.shownNo == num && it.source == src }.takeIf { it >= 0 }
            ?: currentChannels.indexOfFirst { it.shownNo == num }
        if (i >= 0) return currentGroup to i
        val all = resolveGroup(MainViewModel.GROUP_ALL)
        val j = all.indexOfFirst { it.shownNo == num && it.source == src }.takeIf { it >= 0 } ?: all.indexOfFirst { it.shownNo == num }
        return if (j >= 0) MainViewModel.GROUP_ALL to j else null
    }

    fun commitNumber() {
        numberJob?.cancel()
        val num = ui.number.toIntOrNull()
        ui.number = ""
        if (num == null) return
        val hit = findByNumber(num)
        if (hit != null) {
            doTune(hit.first, hit.second)
        } else {
            ui.numberMiss = context.getString(R.string.player_no_channel, num.toString())
            scope.launch { delay(2_000); if (ui.number.isEmpty()) ui.numberMiss = null }
        }
    }
    val commitLatest by rememberUpdatedState({ commitNumber() })

    fun restartNumberTimer() {
        numberJob?.cancel()
        numberJob = scope.launch { delay(numberWaitMs.toLong()); commitLatest() }
    }

    /** Into the mini player where the host offers one (rotation is handed back); else leave. */
    fun doMinimize() {
        val m = onMinimize ?: return onBack()
        tabletFull = false // expanding again opens the page
        if (orientationLock != null) {
            activity?.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            orientationLock = null
        }
        m()
    }

    // Entering the mini player drops every overlay and any half-typed number, so nothing is left
    // waiting for keys the player no longer receives.
    LaunchedEffect(mini) {
        if (mini) {
            numberJob?.cancel()
            press.job?.cancel()
            ui.number = ""
            ui.numberMiss = null
            ui.pointerChrome = false
            ui.overlay = PlayerOverlay.None
        } else {
            ui.showBanner() // expanded: controls show briefly, as after a tune
        }
    }

    /** Back ladder: entry/menu/panel/browse → close; banner → hide; clean video → leave the player. */
    fun backLadder() {
        // Whatever Back hides, a resting mouse must not bring it straight back: only new movement does.
        pointerGate.reanchor()
        when {
            ui.number.isNotEmpty() -> { numberJob?.cancel(); ui.number = "" }
            ui.overlay == PlayerOverlay.Browse -> ui.overlay = PlayerOverlay.None
            ui.overlay == PlayerOverlay.Options ->
                if (ui.optionsPage != OptionsPage.Main && ui.optionsEntry == OptionsPage.Main) ui.optionsPage = OptionsPage.Main
                else ui.overlay = PlayerOverlay.None
            ui.overlay == PlayerOverlay.Controls -> { ui.overlay = PlayerOverlay.None; ui.pointerChrome = false }
            ui.overlay == PlayerOverlay.Banner && !pagePlayer -> { ui.overlay = PlayerOverlay.None; ui.pointerChrome = false }
            // Tablet full screen: Back returns to the page first.
            isTablet && tabletFull -> setFullScreen(false)
            // Phone full screen: Back returns to the portrait page first.
            isPhone && !portrait && orientationLock == android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE ->
                setFullScreen(false)
            // Phone/tablet: Back shrinks into the mini player (YouTube); TV: Back leaves.
            else -> doMinimize()
        }
    }

    val actions = object : PlayerActions {
        override fun toggleFavourite() {
            if (ottItem != null) return
            val id = currentChannel?.id ?: return
            scope.launch { settingsManager.toggleFavoriteChannel(id) }
        }
        override fun pickLanguage(value: String) {
            when {
                value.startsWith(LANG_AUDIO) -> {
                    // In-stream language: a preference, not an override, so ExoPlayer picks the matching
                    // rendition for whichever video variant is playing (HD masters carry one per group).
                    val code = value.removePrefix(LANG_AUDIO)
                    // Stay on this feed: the language preference must not also hop to a sibling channel.
                    if (currentVariants.isNotEmpty()) langOverride = playingChannel
                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                        .clearOverridesOfType(androidx.media3.common.C.TRACK_TYPE_AUDIO)
                        .setPreferredAudioLanguage(code)
                        .build()
                    language = code
                    if (ottItem == null) scope.launch { settingsManager.setDefaultLanguage(code) }
                    else com.fenyx.jtv.data.OttHistory.selectAudio(ottItem, code)
                }
                value.startsWith(LANG_TRACK) -> {
                    // Unnamed track: only an override can tell them apart.
                    val opt = value.removePrefix(LANG_TRACK).toIntOrNull()?.let { audioTracks.getOrNull(it) } ?: return
                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                        .setOverrideForType(androidx.media3.common.TrackSelectionOverride(opt.group, listOf(opt.trackIndex)))
                        .build()
                }
                value.startsWith(LANG_CHANNEL) -> {
                    val id = value.removePrefix(LANG_CHANNEL)
                    val v = currentVariants.firstOrNull { it.channel.id == id } ?: return
                    langOverride = v.channel
                    // Remember the chosen language so other channels + this one default to it.
                    v.langCode?.let { lc ->
                        language = lc
                        scope.launch { settingsManager.setDefaultLanguage(lc) }
                    }
                }
            }
        }
        override fun pickQuality(value: String) {
            quality = value
            scope.launch { settingsManager.setDefaultQuality(value) }
        }
        override fun pickServer(value: String) {
            if (serverChoice == value) return
            serverChoice = value
            retryCount.intValue = 0
            zap.reset()
            playbackError = null
            streamRefreshTrigger++
        }
        override fun pickAspect(mode: Int) {
            val id = sizeId
            val change: (PictureSizes) -> PictureSizes = when (mode) {
                ASPECT_USE_USUAL -> { s -> s.reset(id) }
                ASPECT_MAKE_USUAL -> { s -> s.makeUsual(id) }
                else -> { s -> s.pick(id, mode) }
            }
            pictureSizes = change(pictureSizes)
            scope.launch { settingsManager.updatePictureSizes(change) }
        }
        override fun pickVoice(level: Int) { scope.launch { settingsManager.setVoiceBoost(level) } }
        override fun toggleAutoVolume() { scope.launch { settingsManager.setAudioNormalize(!audioNormalize) } }
        override fun pickSleep(minutes: Int) { sleepTimerMin = minutes }
        override fun togglePause() { setPaused(!userPaused) }
        override fun openChannelList() {
            if (isTv) openBrowse() else { ui.overlay = PlayerOverlay.None; ui.showBanner() }
        }
        override fun openSettings() {
            ui.overlay = PlayerOverlay.None
            onSettings()
        }
        override fun refreshLogin() {
            // Server mode: force a credential re-pull from the proxy and reload the stream, so a
            // rotated/expired shared token can be fixed without leaving the player.
            if (!refreshingCreds) scope.launch {
                refreshingCreds = true
                com.fenyx.jtv.data.JioApiClient.refreshCredentials(context)
                refreshingCreds = false
                doRetry()
                ui.overlay = PlayerOverlay.None
            }
        }
        override fun zap(delta: Int) = doZap(delta)
        override fun tune(group: String?, index: Int) = doTune(group, index)
        override fun back() = backLadder()
        override fun leave() = onBack()
        override val canMinimize: Boolean get() = onMinimize != null
        override fun minimize() = doMinimize()
        override fun retry() = doRetry()
        override fun fullScreen(on: Boolean) = setFullScreen(on)
        override fun seekTo(ms: Long) = commitSeek(ms)
        override fun seekBy(deltaMs: Long) = commitSeek(ts.positionMs + deltaMs)
        override fun goLive() = doGoLive()
        override fun watchFromStart(p: com.fenyx.jtv.data.EpgProgram) = doWatchFromStart(p)
    }
    val actionsState = rememberUpdatedState<PlayerActions>(actions)

    // ─────────── Remote buttons (INTERACTION.md §6): custom keys → player actions ───────────
    val remoteMap by settingsManager.remoteKeyMapFlow.collectAsState(initial = com.fenyx.jtv.data.RemoteKeys.Default)
    val remoteView = androidx.compose.ui.platform.LocalView.current
    val remoteHook = remember(remoteView) { RemoteKeyHook(scope, remoteView) }
    remoteHook.map = remoteMap
    var muted by remember { mutableStateOf(false) }
    LaunchedEffect(exoPlayer, muted) { exoPlayer.volume = if (muted) 0f else 1f }
    // Previous channel: the (group, index) tuned before the current one.
    var tunedNow by remember { mutableStateOf<Pair<String?, Int>?>(null) }
    var tunedBefore by remember { mutableStateOf<Pair<String?, Int>?>(null) }
    LaunchedEffect(currentGroup, currentIndex) {
        val pos = currentGroup to currentIndex
        if (tunedNow != null && tunedNow != pos) tunedBefore = tunedNow
        tunedNow = pos
    }
    // Number entry without number keys: ▲/▼ change the last digit, ▶ adds one, ◀ deletes, OK goes.
    var numberPicker by remember { mutableStateOf(false) }
    fun flash(msg: String) {
        if (ui.number.isNotEmpty()) return
        ui.numberMiss = msg
        scope.launch { delay(2_000); if (ui.numberMiss == msg) ui.numberMiss = null }
    }
    fun restartPickerTimer() {
        numberJob?.cancel()
        numberJob = scope.launch { delay(6_000); commitLatest() }
    }
    fun doRemote(a: com.fenyx.jtv.data.RemoteAction) {
        val ov = ui.overlay
        when (a) {
            com.fenyx.jtv.data.RemoteAction.QuickMenu ->
                if (ov == PlayerOverlay.Options) ui.overlay = PlayerOverlay.None else ui.openOptions()
            com.fenyx.jtv.data.RemoteAction.Options -> ui.openOptions()
            com.fenyx.jtv.data.RemoteAction.Favourite -> {
                if (ottItem != null) return
                val id = currentChannel?.id ?: return
                flash(context.getString(if (id in favoriteChannels) R.string.player_fav_removed else R.string.player_fav_added))
                actions.toggleFavourite()
            }
            // The full guide when it is on; otherwise the channel list (what the Guide key did before).
            com.fenyx.jtv.data.RemoteAction.Guide ->
                if (ottItem == null) {
                    if (epgModeState.value) onRemoteScreen(a) else if (ov != PlayerOverlay.Browse) openBrowse()
                }
            com.fenyx.jtv.data.RemoteAction.ChannelList -> if (ottItem == null && ov != PlayerOverlay.Browse) openBrowse()
            com.fenyx.jtv.data.RemoteAction.ChannelUp -> if (ottItem == null) doZap(1)
            com.fenyx.jtv.data.RemoteAction.ChannelDown -> if (ottItem == null) doZap(-1)
            com.fenyx.jtv.data.RemoteAction.PreviousChannel -> {
                if (ottItem != null) return
                val p = tunedBefore
                if (p == null) flash(context.getString(R.string.player_no_previous)) else doTune(p.first, p.second)
            }
            com.fenyx.jtv.data.RemoteAction.PlayPause -> {
                setPaused(!userPaused)
                if (isTv) ui.openControls() else if (userPaused) ui.showBanner()
            }
            com.fenyx.jtv.data.RemoteAction.Language -> ui.openOptions(OptionsPage.Language)
            com.fenyx.jtv.data.RemoteAction.Quality -> ui.openOptions(OptionsPage.Quality)
            com.fenyx.jtv.data.RemoteAction.Aspect -> ui.openOptions(OptionsPage.Aspect)
            com.fenyx.jtv.data.RemoteAction.Sleep -> ui.openOptions(OptionsPage.Sleep)
            com.fenyx.jtv.data.RemoteAction.VoiceBoost -> {
                val next = (voiceBoost + 1) % VOICE_OPTIONS.size
                actions.pickVoice(next)
                flash(context.getString(R.string.player_voice_boost_is, context.getString(voiceLabelRes(next))))
            }
            com.fenyx.jtv.data.RemoteAction.Mute -> { muted = !muted; flash(context.getString(if (muted) R.string.player_sound_off else R.string.player_sound_on)) }
            // The system volume, with its usual on-screen slider (for controllers without volume keys).
            com.fenyx.jtv.data.RemoteAction.VolumeUp, com.fenyx.jtv.data.RemoteAction.VolumeDown ->
                (context.getSystemService(android.content.Context.AUDIO_SERVICE) as android.media.AudioManager).adjustStreamVolume(
                    android.media.AudioManager.STREAM_MUSIC,
                    if (a == com.fenyx.jtv.data.RemoteAction.VolumeUp) android.media.AudioManager.ADJUST_RAISE else android.media.AudioManager.ADJUST_LOWER,
                    android.media.AudioManager.FLAG_SHOW_UI,
                )
            com.fenyx.jtv.data.RemoteAction.Search -> onRemoteScreen(a)
            com.fenyx.jtv.data.RemoteAction.GoLive -> if (ts.seekable) { doGoLive(); flash(context.getString(R.string.common_live)) }
            com.fenyx.jtv.data.RemoteAction.NumberEntry -> {
                if (ottItem != null) return
                if (ov == PlayerOverlay.Options || ov == PlayerOverlay.Browse) ui.overlay = PlayerOverlay.None
                ui.numberMiss = null
                ui.number = (currentChannel?.shownNo?.takeIf { it > 0 } ?: 1).toString().take(4) // playlist channels: their own number, not 50000+
                numberPicker = true
                restartPickerTimer()
            }
        }
    }
    // ─────────── end remote buttons ───────────

    // ─────────── Picture-in-picture (phone/tablet, ui/player/Pip.kt) ───────────
    // In PiP only the video is drawn: no overlays, controls, mini-bar chrome or navigation.
    val inPip = !isTv && Pip.inPip.value
    val ottEndShown = isOttEndModalShown(ottEnded, ottItem != null, mini, inPip, playbackError != null)
    PipBridge(
        activity = activity,
        enabled = !isTv,
        playing = !userPaused && playbackError == null,
        onPrevious = { if (ottItem == null) doZap(-1) },
        onToggle = { setPaused(!userPaused) },
        onNext = { if (ottItem == null) doZap(1) },
        onClosed = onBack,
    )
    // ─────────── end picture-in-picture ───────────

    val originalSound = stringResource(R.string.player_original_sound)
    val soundNFormat = stringResource(R.string.player_sound_n)
    val appLanguage = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val langChoices = remember(audioTracks, currentVariants, playingChannel, appLanguage, activeReplay, replayFeed) {
        // In a replay: the copy that really plays, and only copies that keep replays.
        val feedNo = if (activeReplay != null) (replayFeed ?: activeReplay).channelNumber else null
        val pid = if (feedNo == null) playingChannel?.id else currentVariants.firstOrNull { it.channel.channelNumber == feedNo }?.channel?.id ?: playingChannel?.id
        buildLanguageChoices(
            tracks = audioTracks.mapIndexed { i, t -> StreamAudio(i, t.language, t.name, t.selected) },
            variants = if (feedNo == null) currentVariants else currentVariants.filter { it.channel.isCatchup },
            playingId = pid,
            playingLang = currentVariants.firstOrNull { it.channel.id == pid }?.langCode,
            fallbackLabel = playingChannel?.language?.takeIf { it.isNotBlank() } ?: originalSound,
            originalSound = originalSound,
            soundN = { n -> String.format(appLanguage, soundNFormat, n) },
            nameOf = { code -> languageName(code, appLanguage) },
        )
    }
    val serverChoices = remember(currentChannel?.id, currentChannel?.channelNumber, replay) {
        val ch = currentChannel
        if (ch == null || replay != null || com.fenyx.jtv.data.CustomPlaylist.isCustom(ch.channelNumber)) {
            emptyList()
        } else {
            val idStr = ch.channelNumber.toString()
            val hasOutside = com.fenyx.jtv.data.ZeeRepository.isZeeChannel(idStr) ||
                com.fenyx.jtv.data.ZeeRepository.hasCncVerseForChannel(idStr)
            val isCncOnly = com.fenyx.jtv.data.ZeeRepository.isCncVerseExtra(ch.channelNumber)
            if (hasOutside && !isCncOnly) {
                listOf(
                    "auto" to "Auto (fastest)",
                    "jio" to "JioTV",
                    "cncverse" to "JiotvPlus(CNCVerse)",
                )
            } else emptyList()
        }
    }
    LaunchedEffect(currentChannel?.id) { serverChoice = "auto" }
    val model = OptionsModel(
        favourite = currentChannel?.id?.let { it in favoriteChannels } ?: false,
        langChoices = langChoices.options,
        langCurrent = langChoices.current,
        langLabel = langChoices.label,
        quality = quality,
        aspect = resizeMode,
        usualAspect = pictureSizes.usual.takeIf { pictureSizes.hasOwn(sizeId) },
        voice = voiceBoost,
        autoVolume = audioNormalize,
        serverChoices = serverChoices,
        serverCurrent = serverChoice,
        serverLabel = serverChoices.firstOrNull { it.first == serverChoice }?.second ?: "Auto (fastest)",
        sleep = sleepTimerMin,
        paused = userPaused,
        showRefresh = playerSetupMode == "server" || playerSetupMode == "jtv",
        refreshing = refreshingCreds,
    )

    val overlayData = OverlayData(
        playing = currentChannel,
        currentGroup = currentGroup,
        browseGroups = browseGroups,
        resolveGroup = ::resolveGroup,
        findByNumber = { n ->
            findByNumber(n)?.let { (g, i) -> if (g == currentGroup) currentChannels.getOrNull(i) else resolveGroup(g).getOrNull(i) }
        },
        epg = epg,
        model = model,
        actions = actions,
        timeshift = ts,
        buffering = isBuffering && playbackError == null,
        browserPanel = browserPanel,
        isOtt = ottItem != null,
    )

    // Keep focus somewhere sensible: on the error's first button (TV), else on the player itself, so
    // keys keep arriving after a panel, rail or pointer bar goes away.
    // Not while mini: the screen behind owns focus then (restarted on expand, which re-takes focus).
    LaunchedEffect(mini) {
        if (mini) return@LaunchedEffect
        // (The catch-up end panel takes focus like the error panel: it uses the same first-button focus.)
        snapshotFlow { Triple(ui.overlay, ui.pointerChrome, (playbackError != null && !isBuffering) || (replayEnded && replay != null) || ottEndShown) }
            .collect { (ov, _, err) ->
                if (ov == PlayerOverlay.None || ov == PlayerOverlay.Banner) {
                    withFrameNanos { }
                    runCatching { if (err && isTv) errorFocus.requestFocus() else focusRequester.requestFocus() }
                }
            }
    }

    // System back (gesture / predictive back). Key-event Back is handled in the key handler below; skip
    // the duplicate if both arrive for one press.
    // Mini: no handler, so Back works normally for the screen behind. Composed conditionally (not
    // `enabled = !mini`) so expanding re-registers it ON TOP of any handler a screen added meanwhile.
    if (!mini) {
        androidx.activity.compose.BackHandler {
            if (android.os.SystemClock.uptimeMillis() - press.lastKeyBack > 1_000) backLadder()
        }
    }

    // Mini drag offset (swipe to close) and the video's box in each mode.
    val miniDrag = remember { MiniDrag() }
    LaunchedEffect(mini) { miniDrag.reset() }
    val card = Jtv.form == FormFactor.Tablet || Jtv.isPhoneLandscape
    val videoMode = when {
        inPip -> VideoBox.Fill
        mini && !card -> VideoBox.MiniBar
        mini -> VideoBox.TopWide
        tabletTwoColumn -> VideoBox.TwoColumn
        pagePlayer -> VideoBox.TopWide
        else -> VideoBox.Fill
    }
    // The phone page stays dark, the tablet page follows the app theme.
    val pageColour = (if (phonePortrait) JtvDark else appColors).bg
    val rootFrame = when {
        inPip -> Modifier.fillMaxSize().background(Color.Black)
        // The tablet page follows the app theme, the phone page stays dark.
        !mini -> Modifier.fillMaxSize().then(if (tabletPage || phonePortrait) Modifier.background(pageColour) else Modifier.background(Color.Black))
        card -> Modifier.width(MiniCardWidth)
            .offset { androidx.compose.ui.unit.IntOffset(miniDrag.x.toInt(), miniDrag.y.toInt()) }
            .clip(StageShape.Row).stagePlate()
        else -> Modifier.fillMaxWidth().height(MiniBarHeight)
            .offset { androidx.compose.ui.unit.IntOffset(miniDrag.x.toInt(), miniDrag.y.toInt()) }
            .stagePlate()
    }


    JtvDarkOnly {
      // Catch-up: overlays show "Replay · …" for the replayed show (see PlayerReplay.kt).
      val favNumbers = remember(currentGroup, currentChannels) {
          if (currentGroup == MainViewModel.GROUP_FAVORITES) positions(currentChannels) else emptyMap()
      }
      CompositionLocalProvider(LocalReplay provides activeReplay, LocalFavNumbers provides favNumbers) {
        Box(
            modifier = (if (inPip) Modifier else modifier)
                .then(rootFrame)
                // The phone / tablet page sits below the status bar (and above the navigation bar).
                .then(if (!mini && pagePlayer && !inPip) Modifier.windowInsetsPadding(androidx.compose.foundation.layout.WindowInsets.safeDrawing) else Modifier)
                .focusRequester(focusRequester)
                .focusable(enabled = !mini)
                .then(if (mini) Modifier else Modifier.pointerInput(ui, pointerGate) {
                    // Mouse / air-mouse: a real move (not jitter, see PointerMoveGate) shows the banner +
                    // top bar, wheel zaps, right-click opens the quick menu; on TV a click on the picture
                    // opens the controls (below). Touch: any touch while controls show restarts their hide timer.
                    awaitPointerEventScope {
                        var lastWheel = 0L
                        while (true) {
                            val e = awaitPointerEvent(PointerEventPass.Initial)
                            val ch = e.changes.firstOrNull() ?: continue
                            val mouse = ch.type == PointerType.Mouse
                            when (e.type) {
                                PointerEventType.Move -> if (mouse) {
                                    // Jitter and same-place moves neither show chrome nor hold it up (#57, #50).
                                    if (pointerGate.moved(ch.position.x, ch.position.y)) {
                                        if (!ui.pointerChrome) ui.pointerChrome = true
                                        if (ui.overlay == PlayerOverlay.None) ui.showBanner() else ui.bumpThrottled()
                                    }
                                } else if (ui.overlay == PlayerOverlay.Banner) ui.bumpThrottled()
                                PointerEventType.Scroll -> {
                                    val ov = ui.overlay
                                    if (ottItem == null && (ov == PlayerOverlay.None || ov == PlayerOverlay.Banner)) {
                                        val t = android.os.SystemClock.uptimeMillis()
                                        val dy = ch.scrollDelta.y
                                        if (dy != 0f && t - lastWheel > 250) {
                                            lastWheel = t
                                            actionsState.value.zap(if (dy > 0) 1 else -1)
                                        }
                                        e.changes.forEach { it.consume() }
                                    }
                                }
                                PointerEventType.Press -> if (mouse && e.buttons.isSecondaryPressed) {
                                    ui.openOptions()
                                    e.changes.forEach { it.consume() }
                                } else if (!mouse && ui.overlay == PlayerOverlay.Banner) ui.bumpThrottled()
                                else -> {}
                            }
                        }
                    }
                })
                // TV: a mouse click on the bare picture (not on a button: those consume it) opens the
                // controls. Main pass, so the buttons under the pointer have had the event first.
                .then(if (mini || !isTv) Modifier else Modifier.pointerInput(ui) {
                    awaitPointerEventScope {
                        var primaryDown = false
                        while (true) {
                            val e = awaitPointerEvent(PointerEventPass.Main)
                            val ch = e.changes.firstOrNull() ?: continue
                            if (ch.type != PointerType.Mouse) continue
                            when (e.type) {
                                PointerEventType.Press ->
                                    primaryDown = e.buttons.isPrimaryPressed && !e.buttons.isSecondaryPressed && !ch.isConsumed
                                PointerEventType.Release -> {
                                    val click = primaryDown && !ch.isConsumed
                                    primaryDown = false
                                    val ov = ui.overlay
                                    if (click && (ov == PlayerOverlay.None || ov == PlayerOverlay.Banner)) {
                                        ui.pointerChrome = true
                                        ui.openControls()
                                        ch.consume()
                                    }
                                }
                                else -> {}
                            }
                        }
                    }
                })
                .onPreviewKeyEvent { ev ->
                    // Mini: the bar's own buttons may hold focus; never zap / open menus from there.
                    if (mini) return@onPreviewKeyEvent false
                    // Remote buttons: mapped keys and hold slots first (null = not mapped, carry on).
                    if (ui.number.isEmpty()) numberPicker = false
                    remoteHook.handle(
                        ev.nativeKeyEvent,
                        lockedHoldAllowed = (ui.overlay == PlayerOverlay.None || ui.overlay == PlayerOverlay.Banner) &&
                            ui.number.isEmpty() && !userPaused && ts.scrubMs == null,
                        perform = ::doRemote,
                    )?.let { return@onPreviewKeyEvent it }
                    // The Search / mic key opens the app's voice search even when the key map has no
                    // Search button (left unhandled it reached Google's search over the channel, #34).
                    if (ev.nativeKeyEvent.keyCode == android.view.KeyEvent.KEYCODE_SEARCH) {
                        if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0) doRemote(com.fenyx.jtv.data.RemoteAction.Search)
                        return@onPreviewKeyEvent true
                    }
                    val k = ev.key
                    val down = ev.type == KeyEventType.KeyDown
                    val isCenter = k == Key.Enter || k == Key.DirectionCenter || k == Key.NumPadEnter
                    val ov = ui.overlay
                    val clean = ov == PlayerOverlay.None || ov == PlayerOverlay.Banner
                    val errShown = (playbackError != null && !isBuffering) || replayEndShown || ottEndShown // catch-up/OTT end panel keeps OK / Left / Right
                    val entering = ui.number.isNotEmpty()
                    val controlsUp = ov == PlayerOverlay.Controls
                    // Any key inside the TV controls layer keeps it up.
                    if (controlsUp && down) ui.bannerToken++

                    // TV timeshift: Left/Right seek (10 s, held: 30 s then 60 s; the seek happens on release)
                    // on the seek bar, or anywhere while paused (except Prev/Next and the top bar).
                    if (isTv && !entering && !errShown && (k == Key.DirectionLeft || k == Key.DirectionRight)) {
                        val onBar = controlsUp && ui.focusedControl == ControlFocus.Bar
                        val scrubHere = ts.scrubMs != null || onBar || when {
                            ottItem != null -> clean || (controlsUp && ui.focusedControl == ControlFocus.Play)
                            controlsUp -> userPaused && ui.focusedControl == ControlFocus.Play
                            clean -> userPaused
                            else -> false
                        }
                        if (scrubHere && ts.seekable) {
                            if (clean && down) ui.openControls(ControlFocus.Bar)
                            if (ts.scrubKey(ev, yieldAtLive = onBar && ottItem == null, commit = ::commitSeek)) return@onPreviewKeyEvent true
                        }
                    }

                    // The rest of a hold-OK that already opened the menu (repeats + key-up) is swallowed so
                    // it doesn't also press the menu's first item.
                    if (isCenter && press.swallow) {
                        if (!down) press.swallow = false
                        return@onPreviewKeyEvent true
                    }
                    // Number entry: OK goes now.
                    if (isCenter && entering) {
                        if (down) commitNumber()
                        return@onPreviewKeyEvent true
                    }
                    // Clean / banner: short OK toggles the banner (or resumes), hold OK opens the quick menu.
                    if (isCenter && clean && !errShown) {
                        if (down) {
                            if (ev.nativeKeyEvent.repeatCount == 0) {
                                press.downSeen = true
                                press.longFired = false
                                press.job?.cancel()
                                // Hold OK: the remote-buttons hold slot (Standard: the quick menu).
                                val holdOk = remoteHook.holdOkAction()
                                press.job = if (holdOk == null) null else scope.launch {
                                    delay(450) // long-press threshold
                                    press.longFired = true
                                    press.swallow = true
                                    doRemote(holdOk)
                                }
                            }
                        } else {
                            press.job?.cancel()
                            if (press.downSeen && !press.longFired) {
                                when {
                                    isTv -> {
                                        if (userPaused) setPaused(false)
                                        ui.openControls(ControlFocus.Play)
                                    }
                                    userPaused -> setPaused(false)
                                    ui.overlay == PlayerOverlay.Banner -> { ui.overlay = PlayerOverlay.None; ui.pointerChrome = false }
                                    else -> ui.showBanner()
                                }
                            }
                            press.longFired = false
                            press.downSeen = false
                        }
                        return@onPreviewKeyEvent true
                    }

                    if (!down) return@onPreviewKeyEvent false

                    val digit = when (k) {
                        Key.Zero, Key.NumPad0 -> 0; Key.One, Key.NumPad1 -> 1; Key.Two, Key.NumPad2 -> 2
                        Key.Three, Key.NumPad3 -> 3; Key.Four, Key.NumPad4 -> 4; Key.Five, Key.NumPad5 -> 5
                        Key.Six, Key.NumPad6 -> 6; Key.Seven, Key.NumPad7 -> 7; Key.Eight, Key.NumPad8 -> 8
                        Key.Nine, Key.NumPad9 -> 9
                        else -> null
                    }
                    if (digit != null) {
                        if (ottItem != null) return@onPreviewKeyEvent false
                        if (ov == PlayerOverlay.Options) return@onPreviewKeyEvent false
                        if (!(ui.number.isEmpty() && digit == 0) && ui.number.length < 4) {
                            ui.number += digit.toString()
                            ui.numberMiss = null
                            restartNumberTimer()
                        }
                        return@onPreviewKeyEvent true
                    }

                    if (k == Key.Back || k == Key.Escape) {
                        press.lastKeyBack = android.os.SystemClock.uptimeMillis()
                        // Held Back: one step only (repeats would run the whole ladder and leave).
                        if (ev.nativeKeyEvent.repeatCount == 0) backLadder()
                        return@onPreviewKeyEvent true
                    }

                    // Number entry started from a remote button (no number keys): arrows pick the digits.
                    if (entering && numberPicker) {
                        val last = ui.number.last().digitToInt()
                        when (k) {
                            Key.DirectionUp, Key.DirectionDown -> {
                                val d = (last + if (k == Key.DirectionUp) 1 else 9) % 10
                                ui.number = ui.number.dropLast(1) + d
                                restartPickerTimer()
                                return@onPreviewKeyEvent true
                            }
                            Key.DirectionRight -> {
                                if (ui.number.length < 4) ui.number += "0"
                                restartPickerTimer()
                                return@onPreviewKeyEvent true
                            }
                            Key.DirectionLeft -> {
                                ui.number = ui.number.dropLast(1)
                                if (ui.number.isEmpty()) numberJob?.cancel() else restartPickerTimer()
                                return@onPreviewKeyEvent true
                            }
                            else -> {}
                        }
                    }
                    if (entering) {
                        when (k) {
                            Key.DirectionLeft, Key.Backspace -> {
                                ui.number = ui.number.dropLast(1)
                                if (ui.number.isEmpty()) numberJob?.cancel() else restartNumberTimer()
                                return@onPreviewKeyEvent true
                            }
                            Key.DirectionUp, Key.DirectionDown, Key.DirectionRight -> return@onPreviewKeyEvent true
                            else -> {}
                        }
                    }

                    if (!controlsUp && (k == Key.DirectionUp || k == Key.DirectionDown || k == Key.DirectionLeft || k == Key.DirectionRight)) {
                        ui.pointerChrome = false
                    }
                    val panel = ov == PlayerOverlay.Options
                    val held = ev.nativeKeyEvent.repeatCount > 0
                    val replaying = replayRef.value != null || ts.vod

                    when (k) {
                        Key.ChannelUp, Key.MediaNext, Key.PageUp -> { if (!panel) doZap(1, held); true }
                        Key.ChannelDown, Key.MediaPrevious, Key.PageDown -> { if (!panel) doZap(-1, held); true }
                        Key.MediaPlayPause -> {
                            setPaused(!userPaused)
                            if (isTv) ui.openControls() else if (userPaused) ui.showBanner()
                            true
                        }
                        Key.MediaPlay -> { setPaused(false); true }
                        Key.MediaPause -> { setPaused(true); if (isTv) ui.openControls() else ui.showBanner(); true }
                        Key.MediaFastForward, Key.MediaRewind -> {
                            if (ts.seekable && !panel) {
                                val base = if (ts.atLive && !ts.vod) ts.spanMs else ts.positionMs
                                commitSeek(base + if (k == Key.MediaFastForward) 10_000 else -10_000)
                                if (isTv) ui.openControls(ControlFocus.Bar) else ui.showBanner()
                            }
                            true
                        }
                        Key.Menu -> { if (ov == PlayerOverlay.Options) ui.overlay = PlayerOverlay.None else ui.openOptions(); true }
                        Key.Guide -> { if (ottItem == null && ov != PlayerOverlay.Browse) openBrowse(); true }
                        Key.Info -> {
                            if (ov == PlayerOverlay.Banner) ui.overlay = PlayerOverlay.None
                            else if (ov == PlayerOverlay.None) ui.showBanner()
                            true
                        }
                        Key.DirectionUp -> when (ov) {
                            // Strip: Up/Down switch category. Panel: its own columns take the arrows.
                            PlayerOverlay.Browse -> if (browserPanel) false else { browseCategory(-1); true }
                            PlayerOverlay.Options, PlayerOverlay.Controls -> false
                            else -> if (ottItem != null) {
                                if (errShown) false else { ui.openControls(ControlFocus.Play); true }
                            } else {
                                doZap(if (upIsNext) 1 else -1, held)
                                true
                            }
                        }
                        // Replay / older episode: Down shows the seek bar first; Down again on the bar
                        // changes channel. Live channels zap straight away.
                        Key.DirectionDown -> when (ov) {
                            PlayerOverlay.Browse -> if (browserPanel) false else { browseCategory(1); true }
                            PlayerOverlay.Controls ->
                                if (ottItem == null && replaying && ui.focusedControl == ControlFocus.Bar) {
                                    if (!held) doZap(if (upIsNext) -1 else 1, false)
                                    true
                                } else false
                            PlayerOverlay.Options -> false
                            else -> if (ottItem != null) {
                                if (errShown) false else { ui.openControls(ControlFocus.Play); true }
                            } else {
                                if (replaying && !errShown) {
                                    if (isTv) ui.openControls(ControlFocus.Bar) else ui.showBanner()
                                } else doZap(if (upIsNext) -1 else 1, held)
                                true
                            }
                        }
                        Key.DirectionLeft -> when (ov) {
                            PlayerOverlay.Browse, PlayerOverlay.Controls -> false
                            PlayerOverlay.Options -> { backLadder(); true }
                            else -> if (ottItem != null || errShown) false else { openBrowse(); true }
                        }
                        Key.DirectionRight -> when (ov) {
                            PlayerOverlay.Browse, PlayerOverlay.Options, PlayerOverlay.Controls -> false
                            else -> if (ottItem != null || errShown) false else { ui.openOptions(); true }
                        }
                        else -> false
                    }
                }
        ) {
            // The ONE video surface: always the first child, in every mode (full, portrait page, mini),
            // so it is never recreated; only its box changes (layout phase). Everything else draws over it.
            VideoSurface(exoPlayer, resizeMode, Modifier.videoBox(videoMode).pipSourceRect(activity, enabled = !isTv && !inPip), currentChannel,
                keepScreenOn = !userPaused && playbackError == null && !replayEnded && !ottEnded,
                keepPicture = reopening != null && reopening == playingChannel,
                note = noPicture?.takeIf { !mini && !inPip && playbackError == null && !isBuffering }?.let { stringResource(it) })

            val name = currentChannel?.name
            val buffering = isBuffering && playbackError == null
            val paused = userPaused && !isBuffering
            val status: @Composable BoxScope.() -> Unit = {
                // One loading sign: with the controls up, the ring around Play/Pause already shows it.
                // TV shows them as the Controls overlay; touch as the Banner (or while paused).
                val controlsUp = if (isTv) ui.overlay == PlayerOverlay.Controls
                    else ui.overlay == PlayerOverlay.Banner || overlayData.model.paused
                if (buffering && !controlsUp) BufferingIndicator(name, Modifier.align(Alignment.Center))
                if (paused && isTv) TvPausedBadge(ui, Modifier.align(Alignment.Center))
            }

            if (inPip) {
                // Picture-in-picture: the video only.
            } else if (mini) {
                MiniPlayerContent(
                    appColors = appColors,
                    card = card,
                    channel = currentChannel,
                    epg = epg,
                    paused = userPaused,
                    buffering = buffering,
                    error = shownError?.takeIf { !isBuffering }?.let { stringResource(it.message) },
                    drag = miniDrag,
                    onExpand = onExpand,
                    onTogglePause = { setPaused(!userPaused) },
                    onClose = onBack,
                )
            } else if (phonePortrait) {
                // Draws its own buffering ring and keeps its Play control up while paused.
                PhonePortraitPlayer(ui = ui, d = overlayData, actionsState = actionsState, buffering = buffering)
            } else if (tabletPage) {
                // The app theme (light or dark); the controls on the picture stay dark.
                CompositionLocalProvider(LocalJtvColors provides appColors) {
                    if (tabletTwoColumn) {
                        TabletLandscapePlayer(ui = ui, d = overlayData, actionsState = actionsState, buffering = buffering)
                    } else {
                        PhonePortraitPlayer(
                            ui = ui, d = overlayData, actionsState = actionsState, buffering = buffering,
                            maxContentWidth = TabletPortraitContentWidth,
                        )
                    }
                }
            } else {
                if (!isTv) Box(Modifier.fillMaxSize().touchVideoGestures(ui, actionsState, tapToggles = true, canZap = ottItem == null))
                Box(Modifier.fillMaxSize()) { status() }
                if (isTv) TvOverlays(ui, overlayData)
                else TouchOverlays(ui, overlayData, compact = isPhone, exitFullScreen = isPhone || isTablet)
            }

            val err = shownError
            // Full screen: the list and the options open over the middle too, so the message waits until they close.
            val covered = !pagePlayer && (ui.overlay == PlayerOverlay.Options || ui.overlay == PlayerOverlay.Browse)
            if (err != null && !isBuffering && !mini && !inPip && !covered) {
                if (err.message == R.string.player_err_ott_partner_app && ottItem != null &&
                    (zee5NativeDeepLink != null || zee5DeepLink != null)
                ) {
                    Zee5Dialog(
                        title = ottItem.title,
                        links = listOfNotNull(zee5NativeDeepLink, zee5DeepLink).distinct(),
                        firstFocus = errorFocus,
                        isTv = isTv,
                        onBack = onBack,
                    )
                } else {
                    // Page players: over the picture, not the middle of the page (it used to cover the
                    // channel list on phones). Full screen: small, in the middle, clear of the channel card.
                    val errBox = if (pagePlayer) Modifier.videoBox(videoMode) else Modifier.matchParentSize()
                    Box(errBox, contentAlignment = Alignment.Center) { ErrorPanel(
                        error = err,
                        channel = currentChannel,
                        firstFocus = errorFocus,
                        touch = !isTv,
                        onAction = { a ->
                            when (a) {
                                ErrorAction.Retry -> doRetry()
                                ErrorAction.NextChannel -> doZap(1)
                                ErrorAction.Settings -> onSettings()
                                ErrorAction.GoLive -> exitReplay()
                                ErrorAction.Back -> onBack()
                            }
                        },
                        modifier = Modifier.padding(8.dp),
                    ) }
                }
            }

            if (ottEndShown) {
                val errBox = if (pagePlayer) Modifier.videoBox(videoMode) else Modifier.matchParentSize()
                Box(errBox.background(Color.Black.copy(alpha = 0.72f)), contentAlignment = Alignment.Center) {
                    Column(
                        Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(Jtv.colors.s1)
                            .padding(22.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(stringResource(R.string.player_ott_playback_completed), style = textStyle(18.sp, FontWeight.Bold), color = Jtv.colors.tx)
                        Spacer(Modifier.height(14.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            com.fenyx.jtv.ui.components.JtvClickable(
                                onClick = {
                                    ottEnded = false
                                    ottResume.clearPosition()
                                    savedOttPositionMs = ottResume.positionMs
                                    exoPlayer.seekTo(0)
                                    exoPlayer.playWhenReady = true
                                },
                                container = Jtv.colors.s2,
                                focusedContainer = Jtv.colors.inv,
                                modifier = Modifier.height(40.dp).focusRequester(errorFocus),
                            ) { focused ->
                                Text(
                                    stringResource(R.string.player_ott_replay),
                                    style = textStyle(14.sp, FontWeight.SemiBold),
                                    color = if (focused) Jtv.colors.invTx else Jtv.colors.tx,
                                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 18.dp),
                                )
                            }
                            com.fenyx.jtv.ui.components.JtvClickable(
                                onClick = onBack,
                                container = Jtv.colors.s2,
                                focusedContainer = Jtv.colors.inv,
                                modifier = Modifier.height(40.dp),
                            ) { focused ->
                                Text(
                                    stringResource(R.string.common_back),
                                    style = textStyle(14.sp, FontWeight.SemiBold),
                                    color = if (focused) Jtv.colors.invTx else Jtv.colors.tx,
                                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 18.dp),
                                )
                            }
                        }
                    }
                }
            }

            // ── Catch-up: the replayed programme ended ──
            val endedReplay = activeReplay
            if (replayEndShown && endedReplay != null) {
                val errBox = if (tabletPage) Modifier.videoBox(videoMode) else Modifier.matchParentSize()
                val next = remember(endedReplay) {
                    val ch = currentChannel
                    val progs = vm?.epgData?.value?.get(endedReplay.channelId).orEmpty()
                    com.fenyx.jtv.data.Catchup.nextProgramme(progs, endedReplay)
                        ?.takeIf { ch != null && com.fenyx.jtv.data.Catchup.isReplayable(ch, it, System.currentTimeMillis()) }
                }
                Box(errBox, contentAlignment = Alignment.Center) {
                    ReplayEndPanel(
                        finished = endedReplay.title,
                        next = next,
                        firstFocus = errorFocus,
                        touch = !isTv,
                        onNext = { replayNext(next) },
                        onLive = { exitReplay() },
                        modifier = Modifier.padding(24.dp),
                    )
                }
            }
        }
      }
    }

    LaunchedEffect(mini) {
        if (!mini) runCatching { focusRequester.requestFocus() }
    }
}

/** The video. Its own composable so overlay changes never recompose (or re-layout) the PlayerView. */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun VideoSurface(player: ExoPlayer, resizeMode: Int, modifier: Modifier, channel: Channel? = null, keepScreenOn: Boolean = true, keepPicture: Boolean = false, note: String? = null) {
    // Debuggable builds only: a "novideo" file in the app's external files dir replaces the picture with
    // a neutral placeholder, so UI screenshots for the README never contain channel video.
    val ctx0 = LocalContext.current
    val noVideo = remember {
        (ctx0.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0 &&
            java.io.File(ctx0.getExternalFilesDir(null), "novideo").exists()
    }

    var playerViewRef by remember { mutableStateOf<PlayerView?>(null) }

    DisposableEffect(player, resizeMode, channel) {
        val listener = object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                playerViewRef?.let { view ->
                    view.post { applyAspectRatio(view, player, resizeMode, channel) }
                }
            }
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
        }
    }

    androidx.compose.foundation.layout.Box(
        modifier = modifier.clipToBounds(),
        contentAlignment = Alignment.Center
    ) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = if (noVideo) null else player
                    useController = false
                    clipChildren = false
                    clipToPadding = false
                    setBackgroundColor(android.graphics.Color.BLACK)
                    playerViewRef = this
                    post { applyAspectRatio(this, player, resizeMode, channel) }
                }
            },
            update = { view ->
                playerViewRef = view
                // Let the TV sleep / screensaver run on a user pause, an error or the replay-ended prompt.
                view.keepScreenOn = keepScreenOn
                view.setKeepContentOnPlayerReset(keepPicture)
                if (!noVideo && view.player !== player) {
                    view.player = player
                }
                applyAspectRatio(view, player, resizeMode, channel)
            },
            onRelease = { view ->
                if (playerViewRef === view) playerViewRef = null
                view.player = null
            },
            modifier = Modifier.fillMaxSize()
        )
        if (noVideo) {
            // Screenshot stand-in for channel video: a frame from "Big Buck Bunny" (CC BY 3.0, Blender
            // Foundation) placed in the app's files dir as novideo.jpg; plain dark if it's missing.
            val frame: androidx.compose.ui.graphics.ImageBitmap? = remember {
                runCatching {
                    android.graphics.BitmapFactory.decodeFile(java.io.File(ctx0.getExternalFilesDir(null), "novideo.jpg").path)
                        ?.asImageBitmap()
                }.getOrNull()
            }
            if (frame != null) androidx.compose.foundation.Image(
                frame, contentDescription = null, contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.fillMaxSize().clipToBounds(),
            ) else androidx.compose.foundation.layout.Box(Modifier.fillMaxSize().drawBehind { drawRect(androidx.compose.ui.graphics.Color(0xFF17171A)) })
        }
        if (note != null) com.fenyx.jtv.ui.components.JText(note, 18.sp, color = androidx.compose.ui.graphics.Color(0xFFB8B8BD), maxLines = 3)
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private fun applyAspectRatio(view: PlayerView, player: ExoPlayer, resizeMode: Int, channel: Channel? = null) {
    val contentFrame = view.findViewById<AspectRatioFrameLayout>(androidx.media3.ui.R.id.exo_content_frame) ?: return
    val parentWidth = view.width.takeIf { it > 0 } ?: view.resources.displayMetrics.widthPixels
    val parentHeight = view.height.takeIf { it > 0 } ?: view.resources.displayMetrics.heightPixels

    val videoSize = player.videoSize
    val rawW = videoSize.width
    val rawH = videoSize.height
    val streamAspect = correctedStreamAspect(rawW, rawH, videoSize.pixelWidthHeightRatio, channel?.aspectRatio)

    val is43Stream = streamAspect < 1.5f
    val isSdStream = (rawH in 1..576) || (rawW in 1..1024 && rawH in 1..600)
    // FILL already stretches the decoded frame to the view. The extra 4:3 -> 16:9 widening is only for a
    // wide frame carrying 4:3 picture with burned-in side bars (e.g. Zee Talkies 1024x576); on a frame
    // that is itself 4:3 it pushed ~12.5% of the picture off each side.
    val wideFrame = isWideFrame(rawW, rawH, videoSize.pixelWidthHeightRatio)
    val fillWiden = (16.0f / 9.0f) / (4.0f / 3.0f) // ~1.3333334f

    val pX = if (contentFrame.width > 0) contentFrame.width / 2f else parentWidth / 2f
    val pY = if (contentFrame.height > 0) contentFrame.height / 2f else parentHeight / 2f
    contentFrame.pivotX = pX
    contentFrame.pivotY = pY
    contentFrame.translationX = 0f
    contentFrame.translationY = 0f

    contentFrame.layoutParams = FrameLayout.LayoutParams(
        FrameLayout.LayoutParams.MATCH_PARENT,
        FrameLayout.LayoutParams.MATCH_PARENT,
        Gravity.CENTER
    )

    when (resizeMode) {
        0 -> { // Fit (Original view / Natural presentation)
            contentFrame.setAspectRatio(streamAspect)
            contentFrame.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT)
            view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            player.videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT
            contentFrame.scaleX = 1.0f
            contentFrame.scaleY = 1.0f
        }
        1, 3 -> { // Stretch / Fill (Full screen)
            contentFrame.setAspectRatio(streamAspect)
            contentFrame.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FILL)
            view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
            player.videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
            if ((is43Stream || isSdStream) && wideFrame) {
                // Stretch 4:3 broadcast content (pillarboxed in a 16:9 frame) horizontally to fill the screen
                contentFrame.scaleX = fillWiden
                contentFrame.scaleY = 1.0f
            } else {
                contentFrame.scaleX = 1.0f
                contentFrame.scaleY = 1.0f
            }
        }
        2, 4 -> { // Zoom (Crop black bars)
            contentFrame.setAspectRatio(streamAspect)
            contentFrame.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_ZOOM)
            view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
            player.videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
            if (is43Stream || isSdStream) {
                // SD channels broadcasting in 16:9 windowbox/letterbox (like Zee Talkies 1024x576)
                // Scaling both X and Y by 1.34x crops both pillarbox and letterbox black bars,
                // displaying the widescreen movie full-screen with 100% natural proportions.
                val zoomFactor = 1.34f
                contentFrame.scaleX = zoomFactor
                contentFrame.scaleY = zoomFactor
            } else {
                // HD stream zoom to crop cinema letterboxes (2.35:1)
                contentFrame.scaleX = 1.15f
                contentFrame.scaleY = 1.15f
            }
        }
        5 -> { // 4:3 Forced (Classic television box format)
            contentFrame.setAspectRatio(4.0f / 3.0f)
            contentFrame.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT)
            view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            player.videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT
            if (is43Stream) {
                contentFrame.scaleX = 1.0f
                contentFrame.scaleY = 1.0f
            } else {
                // Squeeze 16:9 wide frame to 4:3 (75% width centered)
                contentFrame.scaleX = (4.0f / 3.0f) / (16.0f / 9.0f) // 0.75f
                contentFrame.scaleY = 1.0f
            }
        }
        6 -> { // 16:9 Forced (Widescreen format)
            contentFrame.setAspectRatio(16.0f / 9.0f)
            contentFrame.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FILL)
            view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FILL
            player.videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT_WITH_CROPPING
            if (is43Stream && wideFrame) {
                contentFrame.scaleX = fillWiden
                contentFrame.scaleY = 1.0f
            } else {
                contentFrame.scaleX = 1.0f
                contentFrame.scaleY = 1.0f
            }
        }
        else -> {
            contentFrame.setAspectRatio(streamAspect)
            contentFrame.setResizeMode(AspectRatioFrameLayout.RESIZE_MODE_FIT)
            view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
            player.videoScalingMode = C.VIDEO_SCALING_MODE_SCALE_TO_FIT
            contentFrame.scaleX = 1.0f
            contentFrame.scaleY = 1.0f
        }
    }

    contentFrame.requestLayout()
}

private fun android.content.Context.findActivity(): ComponentActivity? {
    var c: android.content.Context? = this
    while (c is android.content.ContextWrapper) {
        if (c is ComponentActivity) return c
        c = c.baseContext
    }
    return null
}

/** Saved quality and audio language as track-selection bounds; also used by [com.fenyx.jtv.player.WarmPlayer]. */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun Player.applyTrackPrefs(quality: String, language: String) {
    val builder = trackSelectionParameters.buildUpon()
        .setPreferredAudioLanguage(language)
    // Tunneling is applied at construction (see remember key above), not here, because the base
    // TrackSelectionParameters.Builder doesn't expose setTunnelingEnabled in Media3 1.4.

    // An explicit quality choice is a FLOOR as well as a ceiling. Previously these were max-only
    // caps, so ABR was free to sit on Jio's ~80 kbps / 480p rendition even when the user had asked
    // for 1080p — the "doesn't follow my quality setting, starts blurry and creeps up" complaint.
    // Pinning min == max keeps the chosen tier locked. This can't black-screen: DefaultTrackSelector
    // has exceedVideoConstraintsIfNecessary=true by default, so a channel whose top rendition is
    // below the floor still falls back to its best available.
    when (quality) {
        // "low" is a deliberate data-saver / weak-link choice, so keep it a ceiling only and let
        // ABR drop further if the network genuinely can't hold 480p.
        "low" -> builder.setMaxVideoSize(854, 480)
        "medium" -> builder.setMinVideoSize(1280, 720).setMaxVideoSize(1280, 720)
        "high" -> builder.setMinVideoSize(1920, 1080).setMaxVideoSize(1920, 1080)
        // "auto": no floor — ABR adapts freely, but it now *starts* high because the bandwidth
        // meter is seeded optimistically in JioExoPlayerFactory instead of ramping from the floor.
        else -> builder.setMaxVideoSize(1920, 1080)
    }

    trackSelectionParameters = builder.build()
}

/**
 * The source to preload [id] from [sd]: its own token and AES-key headers until it is played
 * ([handedOver]), then the live holders (just filled with this same stream's values).
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun preloadSource(
    context: android.content.Context,
    id: String,
    name: String,
    sd: com.fenyx.jtv.data.JioApiClient.StreamData,
    handedOver: java.util.concurrent.atomic.AtomicBoolean,
    token: java.util.concurrent.atomic.AtomicReference<String>,
    keyHeaders: java.util.concurrent.atomic.AtomicReference<Map<String, String>>,
): androidx.media3.exoplayer.source.MediaSource {
    // As in the player: a playlist channel with its own cookie keeps it whole.
    val ownCookie = com.fenyx.jtv.data.CustomPlaylist.isCustom(id) && "Cookie" in sd.headers
    val ownToken = if (ownCookie) "" else com.fenyx.jtv.data.JioApiClient.extractHdneaToken(sd.streamUrl)
    val ownKeyHeaders: Map<String, String> = if (sd.isMpd) emptyMap() else sd.licenseHeaders
    val dataSource = jioTokenDataSourceFactory(
        OkHttpDataSource.Factory(com.fenyx.jtv.data.Net.client).setDefaultRequestProperties(sd.headers),
        { if (handedOver.get()) token.get() else ownToken },
        { if (handedOver.get()) keyHeaders.get() else ownKeyHeaders },
    )
    val item = jioMediaItemBuilder(sd, androidx.media3.common.MediaMetadata.Builder().setTitle(name).build()).setMediaId(id).build()
    if (sd.licenseUrl.startsWith("jwk:")) return clearKeySource(context, dataSource, sd, item)
    return DefaultMediaSourceFactory(context)
        .setDataSourceFactory(dataSource)
        .setLoadErrorHandlingPolicy(com.fenyx.jtv.player.JioLoadErrorHandlingPolicy())
        .createMediaSource(item)
}

/** The source for a stream whose keys we hold (`jwk:` licence). */
@androidx.annotation.OptIn(UnstableApi::class)
private fun clearKeySource(
    context: android.content.Context,
    dataSource: androidx.media3.datasource.DataSource.Factory,
    sd: com.fenyx.jtv.data.JioApiClient.StreamData,
    item: MediaItem,
): androidx.media3.exoplayer.source.MediaSource {
    val jwk = sd.licenseUrl.removePrefix("jwk:")
    val drm = androidx.media3.exoplayer.drm.DefaultDrmSessionManager.Builder()
        .setUuidAndExoMediaDrmProvider(androidx.media3.common.C.CLEARKEY_UUID, androidx.media3.exoplayer.drm.FrameworkMediaDrm.DEFAULT_PROVIDER)
        .build(androidx.media3.exoplayer.drm.LocalMediaDrmCallback(jwk.toByteArray(Charsets.UTF_8)))
    val factory = if (sd.isMpd) androidx.media3.exoplayer.dash.DashMediaSource.Factory(dataSource)
        .setManifestParser(com.fenyx.jtv.player.ClearKeyManifestParser(jwk))
    else DefaultMediaSourceFactory(context).setDataSourceFactory(dataSource)
    return factory.setDrmSessionManagerProvider { drm }
        .setLoadErrorHandlingPolicy(com.fenyx.jtv.player.JioLoadErrorHandlingPolicy())
        .createMediaSource(item)
}

/**
 * The [MediaItem] for a resolved stream: type, ~20 s live offset and the Widevine licence (ClearKey
 * `jwk:` licences are handled by the caller with their own DRM session manager).
 */
@androidx.annotation.OptIn(UnstableApi::class)
private fun jioMediaItemBuilder(
    streamData: com.fenyx.jtv.data.JioApiClient.StreamData,
    metadata: androidx.media3.common.MediaMetadata,
): MediaItem.Builder {
    val builder = MediaItem.Builder()
        .setUri(streamData.streamUrl)
        .setMimeType(streamData.mimeType ?: when {
            streamData.isMpd -> MimeTypes.APPLICATION_MPD
            streamData.detectType -> null // own playlist (e.g. Xtream MPEG-TS): detect from the stream
            else -> MimeTypes.APPLICATION_M3U8
        })
        .setMediaMetadata(metadata)
        // Play ~20s behind the live edge so brief network/CDN jitter is absorbed by the
        // buffer instead of starving the player and causing a rebuffer (the "loading").
        .setLiveConfiguration(
            MediaItem.LiveConfiguration.Builder()
                .setTargetOffsetMs(com.fenyx.jtv.player.liveOffsetMs(streamData.streamUrl))
                .build()
        )
    if (streamData.isMpd && streamData.licenseUrl.isNotEmpty() && !streamData.licenseUrl.startsWith("jwk:")) {
        val drmConfig = MediaItem.DrmConfiguration.Builder(androidx.media3.common.C.WIDEVINE_UUID)
            .setLicenseUri(streamData.licenseUrl)
            .setLicenseRequestHeaders(streamData.licenseHeaders)
            // Don't hard-block the pipeline on the Widevine license round-trip: render any
            // clear leading segments while the key is still being fetched. Shaves the
            // license RTT off every channel zap. The device already does secure hardware
            // (L1) decode, so protected segments still wait for their key as required.
            .setPlayClearContentWithoutKey(true)
            // NOTE: multiSession is deliberately left at the default (false). Enabling it
            // spun up a fresh Widevine session on every key rotation, and logcat showed the
            // resulting CryptoHal/CDM churn contributing to the mid-playback hitch.
            .build()
        builder.setDrmConfiguration(drmConfig)
    }
    return builder
}

/** AES-128 key URIs of Jio's non-DRM "Fallback" HLS (same rule the companion server uses). */
private val JIO_KEY_HOST = Regex("(^|//)tv\\.media\\.jio\\.com/", RegexOption.IGNORE_CASE)

private fun isHlsKeyUri(uri: String): Boolean =
    uri.contains(".pkey", ignoreCase = true) || uri.contains("aes128.key", ignoreCase = true) ||
        JIO_KEY_HOST.containsMatchIn(uri)

/**
 * Applies the stream's current Akamai token to EVERY request (manifest + segments) two ways, because Jio
 * authorizes segments via BOTH the URL query token AND a `Cookie: __hdnea__=...` header:
 *   1) rewrite the `__hdnea__` query param in the URL (if present), and
 *   2) override the Cookie header with the token.
 * So the CDN never sees an expired token -> no 403 -> no reload. With no token yet, the original
 * (still-valid) request is used unchanged. AES-128 key requests of the non-DRM HLS get [keyHeaders]
 * instead (they authenticate like the licence server, not like the CDN).
 */
@androidx.annotation.OptIn(UnstableApi::class)
private fun jioTokenDataSourceFactory(
    upstream: androidx.media3.datasource.DataSource.Factory,
    token: () -> String,
    keyHeaders: () -> Map<String, String>,
    isOtt: () -> Boolean = { false },
    ottSourceHost: () -> String? = { null },
) = androidx.media3.datasource.ResolvingDataSource.Factory(upstream) { dataSpec ->
    val t = token()
    val kh = keyHeaders()
    val uriStr = dataSpec.uri.toString()
    val ott = isOtt()
    val sourceHost = if (ott) ottSourceHost() else null
    if (kh.isNotEmpty() && isHlsKeyUri(uriStr)) {
        val scopedKeyHeaders = if (ott) {
            com.fenyx.jtv.data.OttRepository.filterScopedRequestHeaders(uriStr, kh, sourceHost)
        } else {
            kh
        }
        dataSpec.withRequestHeaders(scopedKeyHeaders)
    } else if (t.isEmpty()) {
        dataSpec
    } else if (ott && !com.fenyx.jtv.data.OttRepository.shouldSendScopedHdnea(uriStr, sourceHost)) {
        val cleaned = dataSpec.httpRequestHeaders.filterKeys { k ->
            k.lowercase(java.util.Locale.ROOT) !in com.fenyx.jtv.data.OttRepository.SCOPED_SENSITIVE_HEADERS
        }
        dataSpec.withRequestHeaders(cleaned)
    } else {
        var spec = dataSpec
        val headers = HashMap(spec.httpRequestHeaders)
        if (ott) {
            val rewritten = com.fenyx.jtv.data.OttRepository.rewriteOttHdneaQueryParam(uriStr, t)
            if (rewritten != uriStr) {
                spec = spec.withUri(android.net.Uri.parse(rewritten))
            }
            headers["Cookie"] = "__hdnea__=$t"
        } else {
            val marker = "__hdnea__="
            val i = uriStr.indexOf(marker)
            if (i >= 0) {
                spec = spec.withUri(android.net.Uri.parse(uriStr.substring(0, i) + marker + t))
            }
            headers["Cookie"] = marker + t
        }
        spec.withRequestHeaders(headers)
    }
}

/** TV: "Paused / Press OK to continue" once the controls layer has been closed while paused. */
@Composable
private fun TvPausedBadge(ui: PlayerUi, modifier: Modifier) {
    val ov = ui.overlay
    if (ov == PlayerOverlay.None || ov == PlayerOverlay.Banner) PausedBadge(touch = false, onPlay = {}, modifier = modifier)
}

/** Jio's recorded-schedule channels hand out a SonyLIV programme file instead of a live stream. */
private fun isScheduleFileUrl(url: String): Boolean =
    url.contains("slivcdn.com", ignoreCase = true) || url.contains("partner=jiotvvod", ignoreCase = true)

/** A held zap loads the stream once no further zap came for this long. */
private const val ZapHoldSettleMs = 300L

/** A mouse move shorter than this from where the pointer last counted is jitter (#57, #50). */
private val PointerMoveThreshold = 24.dp

/** The decoded frame is 16:9-shaped (unknown size counts as wide). Decides the FILL modes' 4:3 widening. */
internal fun isWideFrame(rawW: Int, rawH: Int, pixelAspect: Float): Boolean {
    if (rawW <= 0 || rawH <= 0) return true
    val par = if (pixelAspect > 0f) pixelAspect else 1f
    return rawW * par / rawH >= 1.5f
}

internal fun isOttEndModalShown(
    ottEnded: Boolean,
    hasOttItem: Boolean,
    mini: Boolean,
    inPip: Boolean,
    hasPlaybackError: Boolean,
): Boolean = ottEnded && hasOttItem && !mini && !inPip && !hasPlaybackError

internal fun ottPlayerErrorMessage(
    classified: com.fenyx.jtv.player.OttErrorClassification,
    elapsedMs: Long,
): Int = when (classified.category) {
    com.fenyx.jtv.player.OttFailureCategory.AUTH_EXPIRED -> R.string.player_err_sign_in_expired
    com.fenyx.jtv.player.OttFailureCategory.ENTITLEMENT_DENIED -> R.string.player_err_ott_subscription_denied
    com.fenyx.jtv.player.OttFailureCategory.HTTP_ACCESS_REFUSED -> R.string.player_err_ott_access_refused
    com.fenyx.jtv.player.OttFailureCategory.CONTENT_UNAVAILABLE -> R.string.player_err_ott_content_unavailable
    com.fenyx.jtv.player.OttFailureCategory.UNSUPPORTED_RESPONSE -> R.string.player_err_ott_unsupported
    com.fenyx.jtv.player.OttFailureCategory.DRM_PERMANENT,
    com.fenyx.jtv.player.OttFailureCategory.DRM_RECOVERABLE -> R.string.player_err_ott_drm_failed
    com.fenyx.jtv.player.OttFailureCategory.NETWORK_OR_TIMEOUT ->
        if (elapsedMs >= com.fenyx.jtv.player.OTT_INITIAL_DEADLINE_MS) R.string.player_err_ott_timeout
        else R.string.player_err_ott_did_not_load
    com.fenyx.jtv.player.OttFailureCategory.NON_RECOVERABLE_OTHER -> R.string.player_err_ott_did_not_load
}
