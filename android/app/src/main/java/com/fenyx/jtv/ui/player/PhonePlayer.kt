package com.fenyx.jtv.ui.player

import com.fenyx.jtv.ui.components.keepTapsInside
import com.fenyx.jtv.ui.stage.panelPadding
import com.fenyx.jtv.ui.stage.stageGround
import com.fenyx.jtv.ui.stage.stagePlate
import com.fenyx.jtv.ui.stage.StageShape
import com.fenyx.jtv.data.shownNo
import com.fenyx.jtv.R
import androidx.compose.ui.res.stringResource
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.BasicText
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.fenyx.jtv.data.Channel
import com.fenyx.jtv.data.EpgProgram
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.theme.JtvDarkOnly
import com.fenyx.jtv.ui.components.JText
import com.fenyx.jtv.ui.components.JtvClickable
import com.fenyx.jtv.ui.components.LocalNow
import com.fenyx.jtv.ui.components.formatTime
import com.fenyx.jtv.ui.components.numberStyle
import com.fenyx.jtv.ui.components.rememberMinuteClock
import com.fenyx.jtv.ui.components.textStyle
import com.fenyx.jtv.ui.main.MainViewModel
import kotlinx.coroutines.delay

/**
 * Phone, portrait. The jobs, in order: see what's on, change channel, fix sound or picture.
 *
 *  1. 16:9 video flush at the top. Tap it for icon controls (Back, Full screen, Previous / Pause /
 *     Next) that hide after 4 s; they also show for 4 s after every tune so people learn they exist.
 *     The number tag stays on the picture.
 *  2. One lazy page below it: what's on now, a compact row of labelled icon actions, what's next on
 *     this channel, then the channel list with sticky categories. Tap a row to tune.
 *
 * Tablet portrait reuses this page as-is, with the content below the (full-width) video held to
 * [maxContentWidth] so lines stay readable.
 */
@Composable
internal fun PhonePortraitPlayer(
    ui: PlayerUi,
    d: OverlayData,
    actionsState: State<PlayerActions>,
    buffering: Boolean,
    maxContentWidth: Dp = Dp.Unspecified,
) {
    val now = rememberMinuteClock()
    val act by rememberUpdatedState(d.actions)
    val playing = d.playing
    CompositionLocalProvider(LocalNow provides now) {
        // No page background here: the player root paints it BEFORE the video surface, which sits
        // under this page at the top 16:9 (anything opaque drawn here would cover the picture).
        Box(Modifier.fillMaxSize()) {
            BannerAutoHide(ui, 4_000, ts = d.timeshift)
            Column(Modifier.fillMaxSize()) {
                PhoneVideo(ui, d, actionsState, buffering)

                LaunchedEffect(d.currentGroup) { ui.browseGroup = d.currentGroup ?: MainViewModel.GROUP_ALL }
                val bGroup = ui.browseGroup ?: d.currentGroup ?: MainViewModel.GROUP_ALL
                val list = remember(bGroup, d.browseGroups) { d.resolveGroup(bGroup) }
                // The watched channel always has its guide (one request), whatever the guide setting.
                val nn = if (playing != null) rememberNowNext(d.epg, playing.id, always = true) else null
                val later = nn?.later.orEmpty().take(3)

                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.TopCenter) {
                    LazyColumn(
                        Modifier.widthIn(max = maxContentWidth).fillMaxSize(),
                        contentPadding = PaddingValues(bottom = 16.dp),
                    ) {
                        if (playing != null) nowSection(playing, nn?.now, later, d, ui, act)
                        if (!d.isOtt) channelsSection(ui, d, bGroup, list, act)
                    }
                }
            }
            PlayerSheets(ui, d, sheetMaxWidth = maxContentWidth)
        }
    }
}

/** Language label for the meta line: the picked audio language, else the channel's own. */
internal fun pageLanguage(d: OverlayData): String? {
    val m = d.model
    return if (m.langCurrent.startsWith(LANG_TRACK) || m.langChoices.isEmpty()) d.playing?.language else m.langLabel
}

/** What's on now, the action row and "Next on <channel>" (phone page; tablet left column). */
internal fun LazyListScope.nowSection(
    playing: Channel,
    cur: EpgProgram?,
    later: List<EpgProgram>,
    d: OverlayData,
    ui: PlayerUi,
    act: PlayerActions,
) {
    val language = pageLanguage(d)
    item(key = "now", contentType = "now") { NowCard(playing, cur, language, isOtt = d.isOtt) }
    item(key = "actions", contentType = "actions") {
        ActionRow(d.model, onFavourite = { act.toggleFavourite() }, onOpen = { ui.openOptions(it) }, showFavourite = !d.isOtt)
    }
    if (later.isNotEmpty()) {
        item(key = "next-h", contentType = "header") { SectionHeader(stringResource(R.string.player_next_on, playing.name)) }
        items(later, key = { "next:${it.startMs}" }, contentType = { "next" }) { NextRow(it) }
    }
}

/** "Channels": the categories (sticky) and one row per channel; the playing one is marked. */
@OptIn(ExperimentalFoundationApi::class)
internal fun LazyListScope.channelsSection(
    ui: PlayerUi,
    d: OverlayData,
    bGroup: String,
    list: List<Channel>,
    act: PlayerActions,
) {
    val playingId = d.playing?.id
    stickyHeader(key = "channels-h", contentType = "chips") {
        // The page's own colour, so rows pass under it unseen.
        Box(Modifier.fillMaxWidth().stageGround().padding(vertical = 6.dp)) {
            PlayerCategories(d.browseGroups, bGroup, onPick = { ui.browseGroup = it }, margin = 16.dp)
        }
    }
    itemsIndexed(list, key = { _, ch -> "ch:${ch.id}" }, contentType = { _, _ -> "row" }) { i, ch ->
        val isPlaying = ch.id == playingId
        val onTap = remember(bGroup, i) { { act.tune(bGroup, i) } }
        val onHold = remember(bGroup, i, isPlaying) {
            {
                if (!isPlaying) act.tune(bGroup, i)
                ui.openOptions()
            }
        }
        com.fenyx.jtv.ui.stage.StageRow(
            ch, if (bGroup == MainViewModel.GROUP_FAVORITES) i + 1 else ch.shownNo, rememberNowNext(d.epg, ch.id, always = isPlaying)?.now, LocalNow.current,
            isFavorite = false, isMoving = false, onClick = onTap, onLongClick = onHold, modifier = Modifier.padding(horizontal = 6.dp), playing = isPlaying,
        )
    }
}

/** Options as a bottom sheet; a tap outside closes it. */
@Composable
internal fun BoxScope.PlayerSheets(ui: PlayerUi, d: OverlayData, sheetMaxWidth: Dp = Dp.Unspecified) {
    if (ui.overlay != PlayerOverlay.Options) return
    Box(
        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)).clickable(
            interactionSource = remember { MutableInteractionSource() }, indication = null,
        ) { ui.overlay = PlayerOverlay.None },
    )
    OptionsPanel(
        page = ui.optionsPage, entry = ui.optionsEntry, model = d.model, channel = d.playing, epg = d.epg,
        actions = d.actions, touch = true,
        onPage = { ui.optionsPage = it }, onClose = { ui.overlay = PlayerOverlay.None },
        modifier = Modifier.align(Alignment.BottomCenter).widthIn(max = sheetMaxWidth).fillMaxWidth()
            .heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.75f).dp).clip(StageShape.Sheet).keepTapsInside().stagePlate().panelPadding(),
        isOtt = d.isOtt,
    )
}

// ───────────────────────── 1. Video ─────────────────────────

@Composable
internal fun PhoneVideo(
    ui: PlayerUi,
    d: OverlayData,
    actionsState: State<PlayerActions>,
    buffering: Boolean,
) = JtvDarkOnly {
    // The controls sit on the picture, so they keep the player's dark plates whatever the page theme.
    val c = Jtv.colors
    val act by actionsState
    val playing = d.playing
    val paused = d.model.paused
    // Paused keeps the controls up, so Play is always one tap away (no separate paused card).
    val controls = ui.overlay == PlayerOverlay.Banner || paused
    // The video itself is the player's single surface, laid out exactly under this 16:9 box (see
    // videoBox); this box only carries the controls and gestures. Swipe down minimises (YouTube).
    Box(
        Modifier.fillMaxWidth().aspectRatio(16f / 9f)
            .touchVideoGestures(ui, actionsState, tapToggles = true, canZap = !d.isOtt)
            .swipeDownToMinimize(actionsState),
    ) {
        if (buffering && !controls) {
            CircularProgressIndicator(color = c.acc, strokeWidth = 3.dp, modifier = Modifier.align(Alignment.Center))
        }
        // The number tag (and "Behind live") while the controls are hidden; the controls carry the name.
        if (playing != null && !controls) {
            // Inset 12dp from the left and bottom edges, one rounded see-through plaque like the TV card:
            // number, name.
            Row(Modifier.align(Alignment.BottomStart).padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.clip(StageShape.Row).background(StrapBg).padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val num = shownNumber(playing)
                    if (num > 0) {
                        JText(num.toString(), 15.sp, weight = FontWeight.Bold)
                        Spacer(Modifier.width(8.dp))
                    }
                    JText(playing.name, 15.sp, weight = FontWeight.SemiBold)
                }
                BehindLiveTag(
                    d.timeshift, 14.sp,
                    Modifier.padding(start = 6.dp).background(StrapBg, StageShape.Row)
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                )
            }
        }
        AnimatedVisibility(
            visible = controls, enter = fadeIn(tween(150)), exit = fadeOut(tween(120)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(Modifier.fillMaxSize()) {
                // ── Top: minimise, channel, options ──
                Row(
                    Modifier.align(Alignment.TopStart).fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (act.canMinimize) OverVideoIcon(PlayerIcons.ExpandMore, stringResource(R.string.player_minimise), { act.minimize() }, iconSize = 30.dp)
                    else OverVideoIcon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back), { act.leave() })
                    Box(Modifier.weight(1f)) { ControlsTitle(playing, 15.sp, 420.dp) }
                    OverVideoIcon(Icons.Filled.Settings, stringResource(R.string.player_options), { ui.openOptions() })
                }
                // ── Centre: previous · play/pause · next ──
                CentreControls(
                    paused = paused, buffering = buffering, actions = act,
                    modifier = Modifier.align(Alignment.Center),
                    side = 48.dp, main = 56.dp, gap = 28.dp,
                    isOtt = d.isOtt,
                )
                // ── Bottom: seek bar · time behind · Live · full screen ──
                SeekRow(
                    d.timeshift, act, onInteract = { ui.bannerToken++ },
                    modifier = Modifier.align(Alignment.BottomStart).padding(start = 12.dp, end = 4.dp, bottom = 2.dp),
                ) {
                    OverVideoIcon(PlayerIcons.Fullscreen, stringResource(R.string.player_full_screen), { act.fullScreen(true) })
                }
            }
        }
    }
}

// ───────────────────────── 2. Now ─────────────────────────

@Composable
internal fun NowCard(ch: Channel, cur: EpgProgram?, language: String?, isOtt: Boolean = false) {
    val c = Jtv.colors
    val now = LocalNow.current
    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 12.dp)) {
        // Channel number + name are already on the tag over the video, so the card starts with the show.
        if (cur == null) {
            JText(ch.name, 24.sp, weight = FontWeight.Bold, maxLines = 2, modifier = Modifier.padding(top = 2.dp))
            val sub = listOfNotNull(com.fenyx.jtv.ui.main.groupLabel(ch.group), language).filter { it.isNotBlank() }.distinct().joinToString(", ")
            if (sub.isNotEmpty()) JText(sub, 14.sp, color = c.t2, modifier = Modifier.padding(top = 4.dp))
            if (!isOtt) {
                // Give the one guide request a moment before saying there's nothing.
                var noGuide by remember(ch.id) { mutableStateOf(false) }
                LaunchedEffect(ch.id) { delay(2_500); noGuide = true }
                if (noGuide) {
                    JText(stringResource(R.string.player_no_details), 16.sp, color = c.t2, maxLines = 2,
                        modifier = Modifier.padding(top = 8.dp))
                }
            }
            return@Column
        }

        JText(cur.title, 24.sp, weight = FontWeight.Bold, maxLines = 2, modifier = Modifier.padding(top = 2.dp))
        val meta = programMeta(cur, language)
        if (meta.isNotEmpty()) JText(meta, 14.sp, color = c.t2, modifier = Modifier.padding(top = 4.dp))

        if (isReplaying(cur)) {
            // Catch-up: when it was on (the seek bar over the video shows the position).
            JText(replayStatus(cur), 14.sp, color = c.tx, weight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
        } else {
            com.fenyx.jtv.ui.stage.ShowTime(cur, now, Modifier.padding(top = 8.dp), size = 15.sp)
        }

        // Description: two lines, "More" opens everything the guide has.
        val desc = cur.description.ifBlank { cur.episodeDesc.orEmpty() }
        val extraEpisode = cur.episodeDesc?.takeIf { cur.description.isNotBlank() }
        val hasExtras = extraEpisode != null || cur.cast != null || cur.director != null || cur.episodeNum != null
        var expanded by remember(ch.id, cur.startMs) { mutableStateOf(false) }
        var clipped by remember(ch.id, cur.startMs) { mutableStateOf(false) }
        if (desc.isNotBlank()) {
            BasicText(
                desc,
                style = textStyle(16.sp).copy(color = c.tx),
                maxLines = if (expanded) Int.MAX_VALUE else 2,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (!expanded) clipped = it.hasVisualOverflow },
                modifier = Modifier.padding(top = 8.dp),
            )
        }
        if (expanded) {
            val t2 = c.t2
            extraEpisode?.let { JText(it, 16.sp, maxLines = Int.MAX_VALUE, modifier = Modifier.padding(top = 8.dp)) }
            cur.episodeNum?.let { JText(stringResource(R.string.player_episode, it.toString()), 14.sp, color = t2, modifier = Modifier.padding(top = 8.dp)) }
            cur.cast?.let { JText(stringResource(R.string.player_cast, it), 14.sp, color = t2, maxLines = 3, modifier = Modifier.padding(top = 6.dp)) }
            cur.director?.let { JText(stringResource(R.string.player_director, it), 14.sp, color = t2, maxLines = 2, modifier = Modifier.padding(top = 6.dp)) }
        }
        if (clipped || hasExtras || expanded) {
            JtvClickable(
                onClick = { expanded = !expanded },
                modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 64.dp),
            ) { focused ->
                JText(
                    stringResource(if (expanded) R.string.player_less else R.string.player_more), 16.sp,
                    color = if (focused) c.invTx else c.tx, weight = FontWeight.SemiBold,
                    modifier = Modifier.align(Alignment.CenterStart),
                )
            }
        } else {
            Spacer(Modifier.height(8.dp))
        }
    }
}

// ───────────────────────── 3. Actions ─────────────────────────

/** One compact row of labelled icons (no boxes). Language only when there is a real choice. */
@Composable
internal fun ActionRow(m: OptionsModel, onFavourite: () -> Unit, onOpen: (OptionsPage) -> Unit, showFavourite: Boolean = true) {
    val c = Jtv.colors
    // Held together on wide pages (tablet) instead of spreading across the whole column.
    Row(Modifier.widthIn(max = 560.dp).fillMaxWidth().padding(horizontal = 8.dp)) {
        if (showFavourite) {
            val fav = m.favourite
            ActionIcon(
                if (fav) Icons.Filled.Star else PlayerIcons.StarBorder,
                stringResource(R.string.player_favourite), stateText = if (fav) stringResource(R.string.player_favourite_saved) else null,
                tint = if (fav) c.acc else c.tx, onClick = onFavourite,
            )
        }
        if (m.langChoices.size > 1) ActionIcon(PlayerIcons.Translate, stringResource(R.string.player_language), onClick = { onOpen(OptionsPage.Language) })
        ActionIcon(PlayerIcons.Hd, stringResource(R.string.player_quality_short), onClick = { onOpen(OptionsPage.Quality) })
        ActionIcon(
            PlayerIcons.Timer, if (m.sleep > 0) sleepLabel(m.sleep) else stringResource(R.string.player_sleep),
            tint = if (m.sleep > 0) c.acc else c.tx, onClick = { onOpen(OptionsPage.Sleep) },
        )
        ActionIcon(Icons.Filled.Settings, stringResource(R.string.player_options), onClick = { onOpen(OptionsPage.Main) })
    }
}

@Composable
private fun androidx.compose.foundation.layout.RowScope.ActionIcon(
    icon: ImageVector,
    label: String,
    tint: Color = Jtv.colors.tx,
    /** Spoken with the label ("Favourite, saved"); the picture shows it by colour. */
    stateText: String? = null,
    onClick: () -> Unit,
) {
    val c = Jtv.colors
    JtvClickable(
        onClick = onClick,
        modifier = Modifier.weight(1f).widthIn(min = 48.dp).heightIn(min = 56.dp)
            .semantics(mergeDescendants = true) { role = Role.Button; stateText?.let { stateDescription = it } },
        shape = StageShape.Row,
    ) { focused ->
        Column(
            Modifier.align(Alignment.Center).padding(vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(icon, contentDescription = null, tint = if (focused) c.invTx else tint, modifier = Modifier.size(24.dp))
            Spacer(Modifier.height(4.dp))
            JText(label, 13.sp, color = if (focused) c.invTx else c.tx, weight = FontWeight.Medium)
        }
    }
}

// ───────────────────────── 4. Next ─────────────────────────

@Composable
internal fun SectionHeader(text: String) {
    com.fenyx.jtv.ui.stage.StageHeading(text, Modifier.padding(horizontal = 16.dp))
}

/** Information only: time, title, category. */
@Composable
internal fun NextRow(p: EpgProgram) {
    val c = Jtv.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(formatTime(p.startMs), style = numberStyle(16.sp), color = c.tx, maxLines = 1, modifier = Modifier.width(92.dp))
        Column(Modifier.weight(1f)) {
            JText(p.title, 16.sp)
            val sub = listOfNotNull(p.category, p.genre?.takeUnless { it.equals(p.category, true) }).joinToString(", ")
            if (sub.isNotEmpty()) JText(sub, 14.sp, color = c.t2)
        }
    }
}
