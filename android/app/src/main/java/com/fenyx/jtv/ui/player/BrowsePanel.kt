package com.fenyx.jtv.ui.player

import com.fenyx.jtv.ui.stage.focusFor
import com.fenyx.jtv.data.shownNo
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.fenyx.jtv.R
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.components.JText
import com.fenyx.jtv.ui.components.KeyHint
import com.fenyx.jtv.ui.components.LocalNow
import com.fenyx.jtv.ui.components.textStyle
import com.fenyx.jtv.ui.main.MainViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/*
 * One slim, see-through column at the side of the picture (#82): the channels, and with Left the categories in
 * their place. The horizontal strip in PlayerOverlays/PlayerStrap is the other style, chosen by the `player_browser_style` setting.
 *
 * Keys are handled here, in the column, not in the player's root handler (which lets arrows through
 * while the panel is open): Up/Down/Left/Right never leave the panel by accident.
 */

// ───────────────────────── Pure logic (unit tested) ─────────────────────────

internal enum class BrowseCol { Categories, Channels }
internal enum class PanelKey { Left, Right, Ok }

/** Which column holds focus after [key]: Left goes to the categories, Right / OK into the channels. */
internal fun panelColumnAfter(col: BrowseCol, key: PanelKey): BrowseCol = when (col) {
    BrowseCol.Channels -> if (key == PanelKey.Left) BrowseCol.Categories else col
    BrowseCol.Categories -> if (key == PanelKey.Right || key == PanelKey.Ok) BrowseCol.Channels else col
}

/** Rows to move per key repeat: 1 for a tap, then faster the longer Up/Down is held. */
internal fun holdStep(repeat: Int): Int = when {
    repeat >= 16 -> 4
    repeat >= 6 -> 2
    else -> 1
}

/**
 * The next index moving [dir] (-1 up, +1 down) in a list of [size], [holdStep] rows at a time. Wraps at
 * the ends; a long jump that would overshoot stops on the end first, the next press wraps.
 */
internal fun stepIndex(cur: Int, dir: Int, size: Int, repeat: Int = 0): Int {
    if (size <= 0) return 0
    val last = size - 1
    val c = cur.coerceIn(0, last)
    val t = c + dir * holdStep(repeat)
    return when {
        t in 0..last -> t
        c == 0 && dir < 0 -> last
        c == last && dir > 0 -> 0
        else -> if (dir < 0) 0 else last
    }
}

/**
 * First item to scroll to so [index] is visible, or null when it already is. [firstFull] / [lastFull]
 * are the first and last fully visible items (-1 when nothing is laid out yet). [open] puts the item one
 * row below the top, so the playing channel sits near the top with a little context above it.
 */
internal fun scrollTarget(index: Int, firstFull: Int, lastFull: Int, open: Boolean): Int? = when {
    open || lastFull < firstFull -> (index - 1).coerceAtLeast(0)
    index < firstFull -> index
    index > lastFull -> firstFull + (index - lastFull)
    else -> null
}

// ───────────────────────── Panel ─────────────────────────

@Immutable
private data class CatItem(val id: String, val count: Int)

private class JobSlot { var job: Job? = null }

private val PanelWidth = 400.dp

/** Dark enough for white words over a white picture, light enough to follow the show behind it. */
private val PanelGround = androidx.compose.ui.graphics.Color(0xCC0B0B0D)

/** The left overlay plate. Put it at the start edge of the player; the video stays visible on the right. */
@Composable
internal fun BrowsePanel(ui: PlayerUi, d: OverlayData, modifier: Modifier = Modifier) {
    val c = Jtv.colors
    val act by rememberUpdatedState(d.actions)
    val scope = rememberCoroutineScope()
    val playingId = d.playing?.id
    val playingGroup = d.currentGroup ?: MainViewModel.GROUP_ALL

    // Categories with their counts, once per open (empty ones are skipped; the browsed one is always kept).
    val cats = remember(d.browseGroups) {
        val current = Snapshot.withoutReadObservation { ui.browseGroup }
        d.browseGroups.mapNotNull { g ->
            val n = d.resolveGroup(g).size
            if (n > 0 || g == current) CatItem(g, n) else null
        }
    }
    val bGroup = ui.browseGroup ?: MainViewModel.GROUP_ALL
    val list = remember(bGroup) { d.resolveGroup(bGroup) }
    val positional = bGroup == MainViewModel.GROUP_FAVORITES

    // One state per previewed category: the list starts near the playing channel, no flash of the top.
    val listState = remember(bGroup) { LazyListState(Snapshot.withoutReadObservation { ui.browseIndex }.minus(1).coerceAtLeast(0)) }
    val catState = remember(cats) { LazyListState(Snapshot.withoutReadObservation { cats.indexOfFirst { it.id == ui.browseGroup } }.minus(3).coerceAtLeast(0)) }
    val chanReq = remember(bGroup) { HashMap<Int, FocusRequester>() }
    val catReq = remember(cats) { HashMap<String, FocusRequester>() }

    var col by remember { mutableStateOf(BrowseCol.Channels) }
    var enterTok by remember { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf<String?>(null) }
    var catIdx by remember { mutableIntStateOf(0) }
    val stepJob = remember { JobSlot() }

    fun commit(g: String) {
        ui.browseGroup = g
        ui.browseIndex = d.resolveGroup(g).indexOfFirst { it.id == playingId }.coerceAtLeast(0)
    }

    /** Scroll [ui.browseIndex] into view (open = near the top) and give that row focus. */
    suspend fun focusChannel(open: Boolean) {
        if (list.isEmpty()) return
        val i = ui.browseIndex.coerceIn(0, list.lastIndex)
        val info = listState.layoutInfo
        val full = info.visibleItemsInfo.filter { it.offset >= info.viewportStartOffset && it.offset + it.size <= info.viewportEndOffset }
        scrollTarget(i, full.firstOrNull()?.index ?: -1, full.lastOrNull()?.index ?: -1, open)?.let { listState.scrollToItem(it) }
        // The row may not be composed yet: retry for a few frames.
        repeat(4) {
            withFrameNanos { }
            if (runCatching { chanReq[i]?.requestFocus() ?: false }.getOrDefault(false)) return
        }
    }

    fun route(key: PanelKey) {
        // The category focus rests on opens now, not while passing over it.
        pending?.let { if (it != ui.browseGroup) commit(it) }
        val to = panelColumnAfter(col, key)
        if (to == col) return
        val g = ui.browseGroup ?: MainViewModel.GROUP_ALL
        if (to == BrowseCol.Categories) {
            pending = null
            col = to
        } else if (d.resolveGroup(g).isNotEmpty()) {
            col = to
            enterTok++
        }
    }

    // Opening (and entering the channel column from the categories): focus + scroll the browsed row.
    LaunchedEffect(enterTok, ui.browseFocusToken) { focusChannel(open = true) }
    // The categories take the channels' place: focus the one that is open.
    LaunchedEffect(col) {
        if (col != BrowseCol.Categories) return@LaunchedEffect
        val i = cats.indexOfFirst { it.id == ui.browseGroup }.coerceAtLeast(0)
        catIdx = i
        catState.scrollToItem((i - 3).coerceAtLeast(0))
        repeat(4) {
            withFrameNanos { }
            if (runCatching { catReq[cats[i].id]?.requestFocus() ?: false }.getOrDefault(false)) return@LaunchedEffect
        }
    }

    val onChanFocus = remember(ui) { { i: Int -> ui.browseIndex = i; col = BrowseCol.Channels } }
    val onChanClick = remember(bGroup) { { i: Int -> act.tune(bGroup, i) } }
    val onChanHold = remember(ui) { { ui.openOptions() } }
    val onCatFocus = remember(cats) { { id: String -> col = BrowseCol.Categories; pending = id; catIdx = cats.indexOfFirst { it.id == id } } }
    // Remembered for skippable rows, but always calls this composition's commit/route (not the first one's).
    val catClick = rememberUpdatedState { id: String -> if (id != ui.browseGroup) commit(id); route(PanelKey.Ok) }
    val onCatClick = remember { { id: String -> catClick.value(id) } }

    Column(
        modifier.width(PanelWidth).fillMaxHeight().background(PanelGround)
            .padding(start = 36.dp, end = 12.dp, top = 27.dp, bottom = 27.dp),
    ) {
        Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.Bottom) {
            JText(if (col == BrowseCol.Categories) stringResource(R.string.settings_categories) else groupLabel(bGroup), 24.sp, weight = FontWeight.Bold,
                modifier = Modifier.weight(1f, fill = false))
            if (col == BrowseCol.Channels) Text(
                list.size.toString(), style = textStyle(14.sp).copy(fontFeatureSettings = "tnum"), color = c.tx.copy(alpha = 0.8f), maxLines = 1,
                modifier = Modifier.padding(start = 10.dp, bottom = 4.dp),
            )
        }
        Spacer(Modifier.height(10.dp))

        Box(Modifier.fillMaxWidth().weight(1f)) {
            if (col == BrowseCol.Categories) LazyColumn(
                state = catState,
                modifier = Modifier.fillMaxSize().onPreviewKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (ev.key) {
                        // Native focus moves between rows; the ends are swallowed so focus can't escape sideways.
                        Key.DirectionUp -> catIdx <= 0
                        Key.DirectionDown -> catIdx >= cats.lastIndex
                        Key.DirectionLeft -> true
                        Key.DirectionRight -> { route(PanelKey.Right); true }
                        else -> false
                    }
                },
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(cats, key = { _, it -> it.id }, contentType = { _, _ -> "cat" }) { _, item ->
                    com.fenyx.jtv.ui.stage.SectionTab(
                        groupLabel(item.id), item.id == bGroup, { onCatClick(item.id) },
                        Modifier.focusRequester(catReq.focusFor(item.id)).onFocusChanged { if (it.hasFocus) onCatFocus(item.id) },
                        count = item.count,
                    )
                }
            }
            else LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().onPreviewKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (ev.key) {
                        Key.DirectionUp, Key.DirectionDown -> {
                            if (list.isNotEmpty()) {
                                ui.browseIndex = stepIndex(
                                    ui.browseIndex, if (ev.key == Key.DirectionUp) -1 else 1, list.size, ev.nativeKeyEvent.repeatCount,
                                )
                                stepJob.job?.cancel()
                                stepJob.job = scope.launch { focusChannel(open = false) }
                            }
                            true
                        }
                        Key.DirectionLeft -> { route(PanelKey.Left); true }
                        Key.DirectionRight -> true
                        else -> false
                    }
                },
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(list, key = { _, ch -> ch.id }, contentType = { _, _ -> "row" }) { i, ch ->
                    com.fenyx.jtv.ui.stage.StageListRow(
                        channel = ch, number = if (positional) i + 1 else ch.shownNo, program = rememberNowNext(d.epg, ch.id)?.now, now = LocalNow.current,
                        isFavorite = false, isMoving = false, onClick = { onChanClick(i) }, onLongClick = onChanHold,
                        modifier = Modifier.focusRequester(chanReq.focusFor(i)).onFocusChanged { if (it.hasFocus) onChanFocus(i) },
                        playing = ch.id == playingId, narrow = true,
                    )
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        PanelHint(col)
    }
}

// ───────────────────────── Pieces ─────────────────────────

@Composable
private fun PanelHint(col: BrowseCol) {
    val c = Jtv.colors
    val items = if (col == BrowseCol.Categories) listOf(stringResource(R.string.player_key_ok_right) to stringResource(R.string.player_hint_channels))
    else listOf(
        stringResource(R.string.player_key_left) to stringResource(R.string.player_hint_categories),
        stringResource(R.string.player_key_ok) to stringResource(R.string.player_hint_watch),
        stringResource(R.string.player_key_hold_ok) to stringResource(R.string.player_hint_options),
    )
    KeyHint(items, Modifier.padding(start = 12.dp), keyColor = c.tx, color = c.tx.copy(alpha = 0.8f))
}
