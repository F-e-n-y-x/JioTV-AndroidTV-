package com.fenyx.jtv.ui.player

import com.fenyx.jtv.ui.stage.panelPadding
import com.fenyx.jtv.ui.stage.stagePlate
import com.fenyx.jtv.ui.stage.PanelWidth
import com.fenyx.jtv.ui.main.ignoreHeldOk
import com.fenyx.jtv.R
import androidx.compose.ui.res.stringResource
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.tv.material3.Icon
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.fenyx.jtv.data.Channel
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.components.JText
import com.fenyx.jtv.ui.components.JtvButton
import com.fenyx.jtv.ui.components.JtvClickable
import com.fenyx.jtv.ui.components.KeyHint
import com.fenyx.jtv.ui.components.LocalNow
import com.fenyx.jtv.ui.components.rememberMinuteClock
import com.fenyx.jtv.ui.main.MainViewModel
import kotlinx.coroutines.delay
import kotlin.math.abs

private val fadeInFast = fadeIn(tween(150))
private val fadeOutFast = fadeOut(tween(120))

private val BannerHint = listOf(
    R.string.player_key_up_down to R.string.player_hint_change_channel, R.string.player_key_left to R.string.player_hint_channel_list,
    R.string.player_key_right to R.string.player_hint_options,
)
private val ControlsHint = listOf(
    R.string.player_key_left_right to R.string.player_hint_move, R.string.player_key_up_down to R.string.player_hint_row,
    R.string.player_key_ok to R.string.player_hint_select, R.string.player_key_back to R.string.player_hint_hide,
)
private val ControlsPausedHint = listOf(
    R.string.player_key_left_right to R.string.player_hint_rewind_forward, R.string.player_key_hold to R.string.player_hint_faster,
    R.string.player_key_ok to R.string.player_hint_play, R.string.player_key_back to R.string.player_hint_hide,
)
private val OttControlsHint = listOf(
    R.string.player_key_left_right to R.string.player_hint_rewind_forward, R.string.player_key_hold to R.string.player_hint_faster,
    R.string.player_key_ok to R.string.player_hint_play_pause, R.string.player_key_back to R.string.player_hint_hide,
)
private val BrowseHint = listOf(
    R.string.player_key_left_right to R.string.player_hint_browse, R.string.player_key_ok to R.string.player_hint_watch,
    R.string.player_key_up_down to R.string.player_hint_category, R.string.player_key_digits to R.string.player_hint_channel_number,
    R.string.player_key_back to R.string.player_hint_hide,
)

/** A key-hint list from (key, action) string resources, in the app language. */
@Composable
private fun hints(items: List<Pair<Int, Int>>): List<Pair<String, String>> =
    items.map { (k, a) -> stringResource(k) to stringResource(a) }

/**
 * Hides the banner / touch controls (and the TV controls layer) after [ms] unless something restarts
 * the timer. The controls stay up while [paused], and while a finger is still dragging the seek bar.
 */
@Composable
internal fun BannerAutoHide(ui: PlayerUi, ms: Long, paused: Boolean = false, ts: Timeshift? = null) {
    val ov = ui.overlay
    val token = ui.bannerToken
    LaunchedEffect(ov, token, paused) {
        if (ov == PlayerOverlay.Banner || (ov == PlayerOverlay.Controls && !paused)) {
            delay(ms)
            while (ts?.scrubMs != null) delay(500)
            if (ui.overlay == ov) {
                ui.overlay = PlayerOverlay.None
                ui.pointerChrome = false
            }
        }
    }
}

/** Data the overlays need from the player. Passed as one object so the call sites stay readable. */
internal class OverlayData(
    val playing: Channel?,
    val currentGroup: String?,
    val browseGroups: List<String>,
    val resolveGroup: (String?) -> List<Channel>,
    val findByNumber: (Int) -> Channel?,
    val epg: EpgSource,
    val model: OptionsModel,
    val actions: PlayerActions,
    val timeshift: Timeshift,
    /** A buffering spinner is up (drawn round Play/Pause in the controls). */
    val buffering: Boolean = false,
    /** TV channel browser: true = two-pane panel (default), false = the old tile strip. */
    val browserPanel: Boolean = true,
    /** True when playing an OTT/VOD item (replaces Live TV controls with seek/back controls). */
    val isOtt: Boolean = false,
)

@Composable
private fun neighbours(groups: List<String>, g: String?): Pair<String?, String?> {
    if (groups.size < 2) return null to null
    val i = groups.indexOf(g ?: MainViewModel.GROUP_ALL).coerceAtLeast(0)
    val n = groups.size
    return groupLabel(groups[(i - 1 + n) % n]) to groupLabel(groups[(i + 1) % n])
}

// ───────────────────────── TV ─────────────────────────

@Composable
internal fun TvOverlays(ui: PlayerUi, d: OverlayData) {
    val c = Jtv.colors
    val now = rememberMinuteClock()
    val act by rememberUpdatedState(d.actions)
    CompositionLocalProvider(LocalNow provides now) {
        Box(Modifier.fillMaxSize()) {
            BannerAutoHide(ui, 4_000, paused = d.model.paused, ts = d.timeshift)
            val ov = ui.overlay
            val browsing = ov == PlayerOverlay.Browse
            val panel = browsing && d.browserPanel
            val strip = browsing && !d.browserPanel
            val strapVisible = ov == PlayerOverlay.Banner || browsing
            val bGroup = ui.browseGroup
            val browseList = remember(bGroup, strip) { if (strip) d.resolveGroup(bGroup) else emptyList() }
            val onRailFocus = remember(ui) { { i: Int -> ui.browseIndex = i } }
            val onRailClick = remember(bGroup) { { i: Int -> act.tune(bGroup, i) } }

            if (strapVisible) Box(Modifier.fillMaxWidth().height(170.dp).overlayHead())
            // Top-left: category header while browsing, or the mouse top bar.
            if (strip) {
                val (prev, next) = neighbours(d.browseGroups, bGroup)
                BrowseHeader(
                    groupLabel(bGroup), browseList.size, prev, next,
                    Modifier.align(Alignment.TopStart).padding(start = 48.dp, top = 27.dp),
                )
            } else if (ui.pointerChrome && ov == PlayerOverlay.Banner) {
                PointerTopBar(d.playing, onBack = { act.leave() }, onOptions = { ui.openOptions() },
                    Modifier.align(Alignment.TopStart).padding(start = 48.dp, top = 27.dp))
            }

            // Top-right: number entry replaces the clock.
            val digits = ui.number
            val miss = ui.numberMiss
            if (digits.isNotEmpty() || miss != null) {
                val match = remember(digits) { digits.toIntOrNull()?.let(d.findByNumber) }
                NumberEntry(digits, match, miss, Modifier.align(Alignment.TopEnd).padding(end = 48.dp, top = 27.dp))
            } else if (strapVisible) {
                com.fenyx.jtv.ui.stage.StageClock(now, onArt = true, Modifier.align(Alignment.TopEnd).padding(end = 48.dp, top = 27.dp))
            }

            AnimatedVisibility(
                visible = panel, enter = fadeInFast, exit = fadeOutFast,
                modifier = Modifier.align(Alignment.CenterStart),
            ) { BrowsePanel(ui, d) }

            AnimatedVisibility(
                visible = ov == PlayerOverlay.Banner || strip, enter = fadeInFast, exit = fadeOutFast,
                modifier = Modifier.align(Alignment.BottomStart),
            ) {
                Column(Modifier.fillMaxWidth().background(OverlayFoot).padding(top = 72.dp)) {
                    val strapCh = if (browsing) browseList.getOrNull(ui.browseIndex) ?: d.playing else d.playing
                    if (strapCh != null) {
                        val isPlaying = strapCh.id == d.playing?.id
                        val nums = when {
                            !browsing -> LocalFavNumbers.current
                            ui.browseGroup == MainViewModel.GROUP_FAVORITES -> positions(browseList)
                            else -> emptyMap()
                        }
                        CompositionLocalProvider(LocalFavNumbers provides nums) {
                            StageStrap(strapCh, d.epg, Modifier.padding(horizontal = 48.dp), timeshift = if (isPlaying) d.timeshift else null)
                        }
                    }
                    if (strip && browseList.isNotEmpty()) {
                        Spacer(Modifier.height(16.dp))
                        ChannelRail(
                            channels = browseList,
                            playingId = d.playing?.id,
                            focusIndex = ui.browseIndex.coerceIn(0, browseList.size - 1),
                            focusToken = ui.browseFocusToken,
                            takeFocus = true,
                            sizes = TvTiles,
                            onFocused = onRailFocus,
                            onClick = onRailClick,
                            positional = ui.browseGroup == MainViewModel.GROUP_FAVORITES,
                            wrap = true,
                            art = d.epg,
                        )
                    }
                    if (!d.isOtt) BottomHint(hints(if (browsing) BrowseHint else BannerHint))
                }
            }

            AnimatedVisibility(visible = ov == PlayerOverlay.Controls, enter = fadeInFast, exit = fadeOutFast) {
                TvControls(ui, d)
            }

            OptionsSide(ui, d, touch = false)
        }
    }
}

/**
 * TV controls layer (OK on the picture): top bar (Back with a mouse, channel, Channels, Settings,
 * clock), Previous / Play-Pause / Next, then seek bar, time behind and Live, the slim show line and
 * the key hint. Focus starts on Play/Pause (or the bar when opened by seeking). Up from the centre
 * row goes to Settings, Down to the bar, Down again to Live.
 */
@Composable
private fun TvControls(ui: PlayerUi, d: OverlayData) {
    val c = Jtv.colors
    val act by rememberUpdatedState(d.actions)
    val ts = d.timeshift
    val paused = d.model.paused
    val playFr = remember { FocusRequester() }
    val barFr = remember { FocusRequester() }
    val liveFr = remember { FocusRequester() }
    val settingsFr = remember { FocusRequester() }
    val token = ui.controlsFocusToken
    LaunchedEffect(token) {
        withFrameNanos { }
        runCatching {
            if (ui.controlsFocusTarget == ControlFocus.Bar && ts.seekable) barFr.requestFocus() else playFr.requestFocus()
        }
    }
    val bump = remember(ui) { { ui.bannerToken++; Unit } }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxWidth().height(170.dp).overlayHead())
        Row(
            Modifier.align(Alignment.TopStart).fillMaxWidth().padding(horizontal = 48.dp, vertical = 27.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val toCentre = Modifier.focusProperties { down = playFr }
            if (ui.pointerChrome || d.isOtt) OverVideoButton(stringResource(R.string.common_back), { act.leave() }, icon = Icons.AutoMirrored.Filled.ArrowBack, modifier = toCentre)
            // The channel and show are at the foot of the picture.
            Spacer(Modifier.weight(1f))
            if (!d.isOtt) OverVideoButton(stringResource(R.string.player_channels), { act.openChannelList() }, icon = Icons.AutoMirrored.Filled.List, modifier = toCentre)
            OverVideoButton(
                stringResource(R.string.player_options), { ui.openOptions() }, icon = Icons.Filled.Settings,
                modifier = toCentre.focusRequester(settingsFr),
            )
            com.fenyx.jtv.ui.stage.StageClock(LocalNow.current, onArt = true)
        }
        CentreControls(
            paused = paused, buffering = d.buffering, actions = act,
            modifier = Modifier.align(Alignment.Center),
            side = 56.dp, main = 72.dp, gap = 48.dp,
            playFocus = playFr, upFocus = settingsFr,
            downFocus = if (ts.seekable) barFr else if (ts.hasLiveButton) liveFr else null,
            isOtt = d.isOtt,
            onPlayFocus = { f ->
                if (f) ui.focusedControl = ControlFocus.Play
                else if (ui.focusedControl == ControlFocus.Play) ui.focusedControl = ControlFocus.None
            },
        )
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().background(OverlayFoot).padding(start = 48.dp, end = 48.dp, top = 56.dp)) {
            SeekRow(
                ts, act, onInteract = bump,
                barFocus = barFr, liveFocus = liveFr, upFocus = playFr,
                onBarFocus = { f ->
                    if (f) ui.focusedControl = ControlFocus.Bar
                    else if (ui.focusedControl == ControlFocus.Bar) ui.focusedControl = ControlFocus.None
                },
            )
            Spacer(Modifier.height(10.dp))
            d.playing?.let { StageStrap(it, d.epg) }
            BottomHint(hints(when {
                d.isOtt -> OttControlsHint
                paused && ts.seekable -> ControlsPausedHint
                else -> ControlsHint
            }), side = 0.dp)
        }
    }
}

/** The key hint on the darkened foot, in the 48dp gap under the channel. */
@Composable
private fun BottomHint(items: List<Pair<String, String>>, side: androidx.compose.ui.unit.Dp = 48.dp) {
    val c = Jtv.colors
    Box(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = side), contentAlignment = Alignment.CenterStart) {
        KeyHint(items, keyColor = c.tx.copy(alpha = 0.8f), color = c.tx.copy(alpha = 0.6f))
    }
}

@Composable
private fun PointerTopBar(playing: Channel?, onBack: () -> Unit, onOptions: () -> Unit, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        OverVideoButton(stringResource(R.string.common_back), onBack, icon = Icons.AutoMirrored.Filled.ArrowBack)
        if (playing != null) {
            JText(
                shownNumber(playing).let { if (it > 0) "$it  ${playing.name}" else playing.name },
                18.sp, weight = FontWeight.SemiBold,
            )
        }
        OverVideoButton(stringResource(R.string.player_options), onOptions)
    }
}

/** A button on a dark plate, so it reads over any picture. */
@Composable
internal fun OverVideoButton(
    text: String,
    onClick: () -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    modifier: Modifier = Modifier,
) {
    JtvButton(
        text, onClick,
        modifier = modifier.background(StrapBg, CircleShape), icon = icon,
    )
}

/**
 * Icon-only control over the video (touch): a solid #141416 plate at 80% alpha, never a scrim.
 * Always carries a contentDescription.
 */
@Composable
internal fun OverVideoIcon(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    iconSize: Dp = 26.dp,
) {
    val c = Jtv.colors
    JtvClickable(
        onClick = onClick,
        modifier = modifier.size(size).semantics { contentDescription = description; role = Role.Button },
        shape = CircleShape,
        container = StrapBg,
    ) { focused ->
        Icon(
            icon, contentDescription = null, tint = if (focused) c.invTx else c.tx,
            modifier = Modifier.align(Alignment.Center).size(iconSize),
        )
    }
}

/** The options panel at the right edge, for TV and full-screen touch. */
@Composable
internal fun OptionsSide(ui: PlayerUi, d: OverlayData, touch: Boolean) {
    val ov = ui.overlay
    Box(Modifier.fillMaxSize()) {
        // Touch: an invisible tap-catcher closes the panel (no scrim is drawn).
        if (touch && ov == PlayerOverlay.Options) Box(
            Modifier.fillMaxSize().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { ui.overlay = PlayerOverlay.None },
        )
        AnimatedVisibility(
            visible = ov == PlayerOverlay.Options, enter = fadeInFast, exit = fadeOutFast,
            modifier = Modifier.align(Alignment.CenterEnd),
        ) {
            OptionsPanel(
                page = ui.optionsPage,
                entry = ui.optionsEntry,
                model = d.model,
                channel = d.playing,
                epg = d.epg,
                actions = d.actions,
                touch = touch,
                onPage = { ui.optionsPage = it },
                onClose = { ui.overlay = PlayerOverlay.None },
                // Opened by holding OK: the release must not press the first row.
                modifier = Modifier.ignoreHeldOk().width(PanelWidth).fillMaxHeight().stagePlate().panelPadding(),
                isOtt = d.isOtt,
            )
        }
    }
}

// ───────────────────────── Touch, full-screen video (tablet, phone landscape) ─────────────────────────

/** Tap toggles controls, long-press opens the options, horizontal swipe zaps. */
internal fun Modifier.touchVideoGestures(
    ui: PlayerUi,
    actions: State<PlayerActions>,
    tapToggles: Boolean,
    canZap: Boolean = true,
): Modifier = this
    .pointerInput(ui) {
        detectTapGestures(
            onTap = {
                if (!tapToggles) return@detectTapGestures
                when (ui.overlay) {
                    PlayerOverlay.None -> ui.showBanner()
                    else -> ui.overlay = PlayerOverlay.None
                }
            },
            onLongPress = { ui.openOptions() },
        )
    }
    .then(
        if (!canZap) Modifier else Modifier.pointerInput(ui) {
            var total = 0f
            val threshold = 80.dp.toPx()
            detectHorizontalDragGestures(
                onDragStart = { total = 0f },
                onDragEnd = { if (abs(total) > threshold) actions.value.zap(if (total < 0) 1 else -1) },
                onHorizontalDrag = { change, dx -> total += dx; change.consume() },
            )
        }
    )

/** Portrait phone video: a downward swipe shrinks the player into the mini player. */
internal fun Modifier.swipeDownToMinimize(actions: State<PlayerActions>): Modifier = this
    .pointerInput(actions) {
        var total = 0f
        val threshold = 72.dp.toPx()
        detectVerticalDragGestures(
            onDragStart = { total = 0f },
            onDragEnd = { if (total > threshold && actions.value.canMinimize) actions.value.minimize() },
            onVerticalDrag = { change, dy -> total += dy; change.consume() },
        )
    }

/**
 * Touch, full-screen (phone landscape + tablet), YouTube-style: the picture stays visible. Small round
 * icons at the edges, Previous / Play-Pause / Next in the centre, one slim info line at the bottom.
 * Channel tiles + categories are one tap away behind "Channels" instead of always covering the video.
 */
@Composable
internal fun TouchOverlays(ui: PlayerUi, d: OverlayData, compact: Boolean, exitFullScreen: Boolean = compact) {
    val now = rememberMinuteClock()
    val act by rememberUpdatedState(d.actions)
    val c = Jtv.colors
    val pad = if (compact) 12.dp else 24.dp
    val tiles = if (compact) PhoneLandTiles else TabletTiles
    CompositionLocalProvider(LocalNow provides now) {
        Box(Modifier.fillMaxSize()) {
            BannerAutoHide(ui, 4_000, ts = d.timeshift)
            val paused = d.model.paused
            val bump = remember(ui) { { ui.bannerToken++; Unit } }
            val controls = ui.overlay == PlayerOverlay.Banner || paused
            var showChannels by remember { mutableStateOf(false) }
            LaunchedEffect(controls) { if (!controls) showChannels = false }
            val playingId = d.playing?.id
            LaunchedEffect(showChannels) {
                if (showChannels) {
                    ui.browseGroup = d.currentGroup ?: MainViewModel.GROUP_ALL
                    ui.browseIndex = d.resolveGroup(ui.browseGroup).indexOfFirst { it.id == playingId }.coerceAtLeast(0)
                    ui.browseFocusToken++
                }
            }
            val bGroup = ui.browseGroup
            val list = remember(bGroup, showChannels) { if (showChannels) d.resolveGroup(bGroup) else emptyList() }
            val onRailClick = remember(bGroup) { { i: Int -> act.tune(bGroup, i) } }
            val noFocus = remember { { _: Int -> } }

            AnimatedVisibility(visible = controls, enter = fadeInFast, exit = fadeOutFast) {
                Box(Modifier.fillMaxSize()) {
                    Box(Modifier.fillMaxWidth().height(170.dp).overlayHead())
                    // ── Top: minimise · channel · (channels, settings, exit full screen, clock) ──
                    Row(
                        Modifier.align(Alignment.TopStart).fillMaxWidth().padding(horizontal = pad, vertical = pad),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (act.canMinimize) OverVideoIcon(PlayerIcons.ExpandMore, stringResource(R.string.player_minimise), { act.minimize() }, iconSize = 30.dp)
                        else OverVideoIcon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back), { act.leave() })
                        ControlsTitle(d.playing, 16.sp, 360.dp)
                        Spacer(Modifier.weight(1f))
                        if (!d.isOtt) OverVideoIcon(Icons.AutoMirrored.Filled.List, stringResource(if (showChannels) R.string.player_hide_channels else R.string.player_channels), {
                            showChannels = !showChannels; ui.bannerToken++
                        })
                        OverVideoIcon(Icons.Filled.Settings, stringResource(R.string.player_options), { ui.openOptions() })
                        if (exitFullScreen) OverVideoIcon(PlayerIcons.FullscreenExit, stringResource(R.string.player_exit_full_screen), { act.fullScreen(false) })
                        if (!compact) com.fenyx.jtv.ui.stage.StageClock(now, onArt = true)
                    }
                    // ── Centre: previous · play/pause · next ──
                    if (!showChannels) CentreControls(
                        paused = paused, buffering = d.buffering, actions = act,
                        modifier = Modifier.align(Alignment.Center),
                        gap = if (compact) 40.dp else 56.dp,
                        isOtt = d.isOtt,
                    )
                    // ── Bottom: seek bar + Live, or the channel rail; then the slim info line ──
                    Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().background(OverlayFoot).padding(start = pad, end = pad, top = 48.dp, bottom = pad)) {
                        if (showChannels) {
                            PlayerCategories(
                                d.browseGroups, bGroup,
                                onPick = { g ->
                                    ui.browseGroup = g
                                    ui.browseIndex = d.resolveGroup(g).indexOfFirst { it.id == playingId }.coerceAtLeast(0)
                                    ui.browseFocusToken++
                                    ui.bannerToken++
                                },
                            )
                            Spacer(Modifier.height(8.dp))
                            if (list.isNotEmpty()) ChannelRail(
                                channels = list, playingId = playingId,
                                focusIndex = ui.browseIndex.coerceIn(0, list.size - 1),
                                focusToken = ui.browseFocusToken, takeFocus = false, sizes = tiles,
                                onFocused = noFocus, onClick = onRailClick,
                                positional = bGroup == MainViewModel.GROUP_FAVORITES, art = d.epg,
                            )
                        } else {
                            SeekRow(d.timeshift, act, onInteract = bump)
                            Spacer(Modifier.height(4.dp))
                        }
                        // The channel cards say what's on themselves.
                        if (!showChannels) d.playing?.let { StageStrap(it, d.epg, timeshift = d.timeshift) }
                    }
                }
            }

            OptionsSide(ui, d, touch = true)
        }
    }
}

/** The player's categories: the same words as on Live TV. */
@Composable
internal fun PlayerCategories(groups: List<String>, selected: String?, onPick: (String) -> Unit, modifier: Modifier = Modifier, margin: Dp = 0.dp) {
    val tabs = groups.map { com.fenyx.jtv.ui.stage.StageTab(it, groupLabel(it)) }
    com.fenyx.jtv.ui.stage.StageTabs(tabs, selected ?: MainViewModel.GROUP_ALL, onPick, selectOnFocus = false, modifier.fillMaxWidth(),
        PaddingValues(start = (margin - com.fenyx.jtv.ui.stage.TabInset).coerceAtLeast(0.dp), end = 24.dp))
}
