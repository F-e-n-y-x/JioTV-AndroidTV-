package com.fenyx.jtv.ui.guide

import com.fenyx.jtv.ui.stage.FocusOnShow
import com.fenyx.jtv.ui.stage.StagePanel
import com.fenyx.jtv.ui.stage.PanelButtons
import com.fenyx.jtv.ui.stage.StageIntro
import com.fenyx.jtv.ui.stage.StageShape
import com.fenyx.jtv.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import com.fenyx.jtv.ui.player.shownNumber
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.fenyx.jtv.data.Catchup
import com.fenyx.jtv.data.CatchupRequest
import com.fenyx.jtv.data.Channel
import com.fenyx.jtv.data.EpgProgram
import com.fenyx.jtv.data.SettingsManager
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.theme.FormFactor
import com.fenyx.jtv.ui.components.JText
import com.fenyx.jtv.ui.components.JtvButton
import com.fenyx.jtv.ui.components.KeyHint
import com.fenyx.jtv.ui.components.formatDay
import com.fenyx.jtv.ui.components.formatTime
import com.fenyx.jtv.ui.components.numberStyle
import com.fenyx.jtv.ui.components.rememberMinuteClock
import com.fenyx.jtv.ui.components.textStyle
import com.fenyx.jtv.ui.stage.fadeLastWord
import com.fenyx.jtv.ui.stage.stageGround
import com.fenyx.jtv.ui.main.ofSource
import com.fenyx.jtv.ui.main.MainViewModel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.util.Calendar

private const val MIN = 60_000L
private const val HALF_HOUR = 30 * MIN
private const val DAY = 24 * 60 * MIN

/**
 * How far the guide may travel back from now: a day, or Jio's 7-day catch-up window when the list has
 * catch-up channels (their earlier days are fetched as the window reaches them).
 */
private const val MAX_BACK = DAY
private const val MAX_AHEAD = 7 * DAY

/**
 * Programme guide ("Guide" in the v2 Everyday design, mockup D-tv-guide).
 *
 * Layout: title + day/category + clock, the focused programme line, a time ruler with an amber "now"
 * pill, then a grid: frozen channel column on the left, programmes laid out proportional to their
 * duration inside a sliding time window.
 *
 * Focus on TV is *virtual*: the whole grid is one focusable and a (row, anchor time) pair says which
 * cell is focused. That keeps the grid cheap on weak boxes (no focus node per cell) and makes Up/Down
 * keep the same point in time, like every broadcaster guide. Touch/mouse: drag the timeline sideways,
 * tap a programme for its details, tap a channel to watch it.
 *
 * @param onPlay called with the channel's index (see [com.fenyx.jtv.ui.main.playIndex]) and the category
 *   (null for all channels) so the player zaps inside the same list.
 */
@Composable
fun GuideScreen(
    viewModel: MainViewModel,
    onPlay: (displayIndex: Int, group: String?) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    onTab: ((com.fenyx.jtv.ui.main.PhoneTab) -> Unit)? = null,
    /** Replay a past (or the airing) programme from its start: Jio catch-up. */
    onReplay: (displayIndex: Int, group: String?, request: CatchupRequest) -> Unit = { _, _, _ -> },
) {
    val context = LocalContext.current
    val settings = remember { SettingsManager(context) }
    val scope = rememberCoroutineScope()
    val c = Jtv.colors
    val form = Jtv.form
    val isTv = form == FormFactor.Tv
    val isPhone = form == FormFactor.Phone

    val epgMode by settings.epgModeFlow.collectAsState(initial = null)
    val allChannels by viewModel.displayChannels.collectAsState()
    val groups by viewModel.groups.collectAsState()
    val favoriteOrder by viewModel.favoriteOrder.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val now = rememberMinuteClock()

    LaunchedEffect(Unit) { viewModel.fetchChannels() }

    // ── Categories ──
    var category by rememberSaveable { mutableStateOf(MainViewModel.GROUP_ALL) }
    val catPrefs by viewModel.categoryPrefs.collectAsState()
    val playlistGuides by com.fenyx.jtv.data.CustomPlaylist.guides.collectAsState()
    // Sources, as on Live TV: JioTV, then own playlists; a playlist only when it has a guide of its own (#82).
    val playlists by settings.playlistsFlow.collectAsState(initial = emptyList())
    val homeSource by viewModel.pickedSource.collectAsState()
    val jioOn by settings.jioEnabledFlow.collectAsState(initial = true)
    val jioName = stringResource(if (jioOn) R.string.playlist_jiotv else R.string.playlist_jiotvplus)
    val sources = remember(groups, playlists, playlistGuides.keys, jioName) {
        com.fenyx.jtv.ui.main.homeSources(groups, playlists).filter { it.isEmpty() || it in playlistGuides }
            .map { id -> id to (playlists.firstOrNull { it.id == id }?.name ?: jioName) }
    }
    val source = com.fenyx.jtv.ui.main.shownSource(homeSource, MainViewModel.GROUP_ALL, sources.map { it.first })
    val categories = remember(groups, favoriteOrder, allChannels, catPrefs, source) {
        val own = com.fenyx.jtv.ui.main.groupsOf(source, groups)
        val here = allChannels.ofSource(source)
        buildList {
            add(MainViewModel.GROUP_ALL)
            // Only the channels Jio lets you replay (about 6 in 10), so they're easy to find.
            if (here.any { it.isCatchup }) add(GROUP_REPLAY)
            val favs = favoriteOrder.toHashSet()
            if (here.any { it.id in favs }) add(MainViewModel.GROUP_FAVORITES)
            addAll(own.filter { g -> g != MainViewModel.GROUP_HD || here.any { com.fenyx.jtv.ui.main.isHdName(it.name) } })
        }.let { catPrefs.arrange(it, MainViewModel.GROUP_ALL) }
    }
    LaunchedEffect(categories) { if (category !in categories) category = MainViewModel.GROUP_ALL }
    val channels = remember(category, allChannels, favoriteOrder, source) {
        if (category == GROUP_REPLAY) viewModel.getChannelsByGroup(MainViewModel.GROUP_ALL).ofSource(source).filter { it.isCatchup }.distinctBy { it.id }
        else viewModel.getChannelsByGroup(category).ofSource(source).distinctBy { it.id }
    }
    val playGroup = category.takeIf { it != MainViewModel.GROUP_ALL && it != GROUP_REPLAY }
    val indexOf = { id: String -> com.fenyx.jtv.ui.main.playIndex(id, playGroup, viewModel.getChannelsByGroup(playGroup), allChannels) }
    val maxBack = remember(channels) { if (channels.any { it.isCatchup }) Catchup.WINDOW_MS else MAX_BACK }
    // "Replay earlier shows" from a channel's options: open on that channel (see below).
    val focusChannelId by viewModel.guideFocusChannel.collectAsState()

    // ── Time window + virtual focus ──
    var viewStart by rememberSaveable { mutableLongStateOf(initialWindowStart(System.currentTimeMillis())) }
    var anchor by rememberSaveable { mutableLongStateOf(System.currentTimeMillis()) }
    var focusRow by rememberSaveable { mutableIntStateOf(0) }
    var gridFocused by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf<DetailsRequest?>(null) }
    LaunchedEffect(channels.size) { if (focusRow >= channels.size) focusRow = (channels.size - 1).coerceAtLeast(0) }

    val epgData by viewModel.epgData.collectAsState()
    val listState = rememberLazyListState()
    val gridFocus = remember { FocusRequester() }
    val chipFocus = remember { FocusRequester() }

    val gutter = com.fenyx.jtv.ui.stage.pageGutter
    val topPad = if (isTv) 27.dp else 8.dp

    // In Favourites the numbers are positions 1, 2, 3, as on Home and in the player (issue #7).
    val favNumbers = remember(category, channels) {
        if (category == MainViewModel.GROUP_FAVORITES) com.fenyx.jtv.ui.player.positions(channels) else emptyMap()
    }
    // Stage: the selected show's picture behind the guide (not on a phone).
    val picked = if (isPhone || epgMode != true) null else channels.getOrNull(focusRow)
    val pickedShow = picked?.let { ch -> epgData[ch.id]?.let { programAt(it, anchor) } }
    CompositionLocalProvider(com.fenyx.jtv.ui.player.LocalFavNumbers provides favNumbers) {
    Box(modifier.fillMaxSize().stageGround()) {
    if (picked != null) com.fenyx.jtv.ui.stage.StageArt(
        pickedShow?.posterUrl, picked.logoUrl,
        Modifier.align(Alignment.TopEnd).size(302.dp, 170.dp), darkTop = true,
    )
    Column(
        Modifier
            .fillMaxSize()
            // The last row runs off the bottom edge, like the channels on Live TV.
            .padding(start = gutter, end = gutter, top = topPad),
    ) {
        // ── Header: title · day · category · clock ──
        Row(Modifier.fillMaxWidth(), verticalAlignment = if (isTv) Alignment.CenterVertically else Alignment.Top) {
            if (isTv && onTab != null) {
                com.fenyx.jtv.ui.main.TvTabs(com.fenyx.jtv.ui.main.PhoneTab.Guide, onTab)
                Spacer(Modifier.weight(1f))
            } else Column(Modifier.weight(1f)) {
                com.fenyx.jtv.ui.stage.StageTitle(stringResource(R.string.guide_title))
            }
            // Phones show the time in the status bar.
            if (Jtv.form != com.fenyx.jtv.theme.FormFactor.Phone) com.fenyx.jtv.ui.stage.StageClock(now, onArt = pickedShow?.posterUrl != null)
        }

        if (epgMode == null) return@Column // setting still loading; draw nothing rather than flash
        if (epgMode == false) {
            GuideOff(
                onTurnOn = { scope.launch { settings.setEpgMode(true) } },
                onOpenSettings = onOpenSettings,
            )
            return@Column
        }

        if (!isPhone) FocusLine(picked, pickedShow, now, day = dayLabel(anchor, now))
        Spacer(Modifier.height(if (isTv) 4.dp else 8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
        CategoryChips(
            modifier = Modifier.weight(1f),
            categories = categories,
            sources = sources.takeIf { it.size > 1 }.orEmpty(),
            source = source,
            onSource = {
                if (it != source) {
                    viewModel.pickSource(it)
                    category = MainViewModel.GROUP_ALL
                    focusRow = 0
                    scope.launch { listState.scrollToItem(0) }
                }
            },
            selected = category,
            onSelect = {
                if (it != category) {
                    category = it
                    focusRow = 0
                    scope.launch { listState.scrollToItem(0) }
                }
            },
            selectedFocus = chipFocus,
            downTarget = gridFocus,
        )
        if (isTv) KeyHint(listOf(stringResource(R.string.nav_key_hold_ok) to stringResource(R.string.nav_hint_details)),
            Modifier.padding(start = 16.dp), keyColor = c.tx.copy(alpha = 0.8f), color = c.tx.copy(alpha = 0.6f))
        }

        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
            val frozen = if (isPhone) 104.dp else 236.dp
            val timelineDp = (maxWidth - frozen).coerceAtLeast(120.dp)
            val span = remember(timelineDp, isTv) { windowSpan(timelineDp, isTv) }
            val density = LocalDensity.current
            val timelinePx = with(density) { timelineDp.toPx() }
            val pxPerMs = timelinePx / span
            val rowH = if (isTv) 50.dp else 64.dp

            fun clampStart(t: Long): Long = t.coerceIn(now - maxBack, now + MAX_AHEAD - span)

            // Keep the anchor inside the window when the window is dragged (touch) or paged.
            fun showTime(t: Long) {
                var vs = viewStart
                val margin = span / 6
                while (t >= vs + span - margin) vs += HALF_HOUR
                while (t < vs + margin / 2 && t < vs) vs -= HALF_HOUR
                viewStart = clampStart(vs)
            }

            val rowPrograms: (Int) -> List<EpgProgram> = { r -> channels.getOrNull(r)?.let { epgData[it.id] } ?: emptyList() }
            val focusedChannel = channels.getOrNull(focusRow)
            val focusedProg = focusedChannel?.let { programAt(rowPrograms(focusRow), anchor) }

            fun activate(row: Int, prog: EpgProgram?) {
                val ch = channels.getOrNull(row) ?: return
                val t = System.currentTimeMillis()
                when {
                    // Future shows can't be watched yet: their details (with a "watch channel" button).
                    prog != null && prog.startMs > t -> details = DetailsRequest(row, prog)
                    // A finished show: replay it from Jio's catch-up, or explain that it can't be.
                    prog != null && prog.stopMs <= t -> {
                        val req = Catchup.request(ch, prog, t)
                        if (req != null) onReplay(indexOf(ch.id) ?: return, playGroup, req)
                        else details = DetailsRequest(row, prog)
                    }
                    // On now (or the channel itself): live. "Watch from start" is in the details.
                    else -> onPlay(indexOf(ch.id) ?: return, playGroup)
                }
            }

            // "Replay earlier shows": all channels, that channel's row, the window ending a little after now.
            LaunchedEffect(focusChannelId, channels) {
                val id = focusChannelId ?: return@LaunchedEffect
                if (allChannels.isEmpty()) return@LaunchedEffect
                if (channels.none { it.id == id } && category != MainViewModel.GROUP_ALL) {
                    category = MainViewModel.GROUP_ALL
                    return@LaunchedEffect // runs again with the full list
                }
                val row = channels.indexOfFirst { it.id == id }
                viewModel.consumeGuideFocus()
                if (row < 0) return@LaunchedEffect
                focusRow = row
                val t = System.currentTimeMillis()
                viewStart = clampStart(t - span + span / 4)
                // Focus the show before the one on now (the most recent finished one), else now.
                val progs = epgData[id].orEmpty()
                val prev = progs.lastOrNull { it.stopMs <= t && it.stopMs > viewStart }
                anchor = prev?.startMs?.coerceAtLeast(viewStart) ?: t
                listState.scrollToItem((row - 1).coerceAtLeast(0))
                if (isTv) runCatching { gridFocus.requestFocus() }
            }

            Column(Modifier.fillMaxSize()) {
                // ── Time ruler ──
                TimeRuler(viewStart, span, now, frozen, timelineDp)

                if (channels.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        JText(
                            when {
                                isLoading -> stringResource(R.string.guide_loading_channels)
                                allChannels.isEmpty() -> stringResource(R.string.home_no_channels_found) // load ended empty: not "loading" forever
                                else -> stringResource(R.string.guide_no_channels_in_category)
                            },
                            20.sp, color = c.t2,
                        )
                    }
                    return@Column
                }

                // Fetch the native guide only for rows on screen (the view model caps parallel requests).
                LaunchedEffect(listState, channels) {
                    snapshotFlow { listState.layoutInfo.visibleItemsInfo.map { it.key } }
                        .distinctUntilChanged()
                        .collectLatest { keys ->
                            kotlinx.coroutines.delay(120)
                            keys.forEach { (it as? String)?.let(viewModel::fetchNativeEpgIfMissing) }
                        }
                }
                // Catch-up channels on screen: fetch the earlier guide days the window has reached
                // (Jio's getepg offset -1 … -6), once each.
                LaunchedEffect(listState, channels) {
                    val byId = channels.associateBy { it.id }
                    snapshotFlow {
                        listState.layoutInfo.visibleItemsInfo.map { it.key } to Catchup.dayOffset(viewStart, System.currentTimeMillis())
                    }
                        .distinctUntilChanged()
                        .collectLatest { (keys, oldest) ->
                            if (oldest >= 0) return@collectLatest
                            kotlinx.coroutines.delay(250)
                            keys.forEach { k ->
                                val ch = (k as? String)?.let(byId::get) ?: return@forEach
                                if (ch.isCatchup) for (off in -1 downTo oldest) viewModel.fetchPastEpgIfMissing(ch.id, off)
                            }
                        }
                }

                // Keep the focused row on screen with one row of context (TV / keyboard).
                LaunchedEffect(focusRow, channels) {
                    val info = listState.layoutInfo
                    val vis = info.visibleItemsInfo
                    if (vis.isEmpty()) return@LaunchedEffect
                    val first = vis.first().index
                    val lastFull = vis.lastOrNull { it.offset + it.size <= info.viewportEndOffset }?.index ?: first
                    val count = (lastFull - first + 1).coerceAtLeast(1)
                    val target = when {
                        focusRow < first + 1 -> (focusRow - 1).coerceAtLeast(0)
                        focusRow > lastFull - 1 -> (focusRow - count + 2).coerceAtLeast(0)
                        else -> -1
                    }
                    if (target >= 0 && target != first) listState.scrollToItem(target)
                }

                var okLongFired by remember { mutableStateOf(false) }
                val nowLineColor = c.acc.copy(alpha = 0.35f)
                val nowX = (now - viewStart) * pxPerMs
                val frozenPx = with(density) { frozen.toPx() }
                val dragState = rememberDraggableState { delta ->
                    viewStart = clampStart(viewStart - (delta / pxPerMs).toLong())
                }

                Box(
                    Modifier
                        .fillMaxSize()
                        .clipToBounds()
                        // Now-line drawn OVER the cells (owner's choice), kept at low opacity so names stay readable.
                        .drawWithContent {
                            drawContent()
                            if (nowX in 0f..timelinePx) {
                                val w = 2.dp.toPx()
                                drawRect(nowLineColor, Offset(frozenPx + nowX - w / 2, 0f), Size(w, size.height))
                            }
                        }
                        .draggable(dragState, Orientation.Horizontal)
                        .focusRequester(gridFocus)
                        .onFocusChanged { gridFocused = it.hasFocus }
                        .onPreviewKeyEvent { e ->
                            val down = e.type == KeyEventType.KeyDown
                            val repeat = e.nativeKeyEvent.repeatCount
                            when (e.key) {
                                Key.DirectionRight -> {
                                    if (!down) return@onPreviewKeyEvent true
                                    val progs = rowPrograms(focusRow)
                                    val cur = programAt(progs, anchor)
                                    val next = progs.firstOrNull { it.startMs >= (cur?.stopMs ?: (anchor + 1)) && it.stopMs > anchor }
                                    val t = next?.startMs?.coerceAtLeast(viewStart) ?: (anchor + HALF_HOUR)
                                    if (t <= now + MAX_AHEAD - MIN) { anchor = t; showTime(t) }
                                    true
                                }
                                Key.DirectionLeft -> {
                                    if (!down) return@onPreviewKeyEvent true
                                    val progs = rowPrograms(focusRow)
                                    val cur = programAt(progs, anchor)
                                    val edge = cur?.startMs ?: anchor
                                    val prev = progs.lastOrNull { it.stopMs <= edge }
                                    if (prev != null) {
                                        // Page the window back until the previous show is comfortably visible.
                                        var vs = viewStart
                                        while (prev.stopMs <= vs + span / 6 && vs > prev.startMs) vs -= HALF_HOUR
                                        viewStart = clampStart(vs)
                                        anchor = prev.startMs.coerceAtLeast(viewStart)
                                    } else if (anchor - HALF_HOUR >= now - maxBack) {
                                        anchor -= HALF_HOUR
                                        if (anchor < viewStart) viewStart = clampStart(viewStart - HALF_HOUR)
                                    }
                                    true
                                }
                                Key.DirectionDown -> {
                                    if (down && focusRow < channels.size - 1) focusRow++
                                    true
                                }
                                Key.DirectionUp -> {
                                    if (down) {
                                        if (focusRow > 0) focusRow--
                                        else runCatching { chipFocus.requestFocus() }
                                    }
                                    true
                                }
                                Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> {
                                    // Tap = watch; hold = details.
                                    if (down) {
                                        if (repeat == 0) okLongFired = false
                                        else if (!okLongFired) {
                                            okLongFired = true
                                            details = DetailsRequest(focusRow, programAt(rowPrograms(focusRow), anchor))
                                        }
                                    } else {
                                        if (!okLongFired) activate(focusRow, programAt(rowPrograms(focusRow), anchor))
                                        okLongFired = false
                                    }
                                    true
                                }
                                Key.Menu -> {
                                    if (down) details = DetailsRequest(focusRow, programAt(rowPrograms(focusRow), anchor))
                                    true
                                }
                                else -> false
                            }
                        }
                        .focusable(),
                ) {
                    LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                        itemsIndexed(channels, key = { _, ch -> ch.id }, contentType = { _, _ -> "guide-row" }) { row, ch ->
                            val progs = epgData[ch.id]
                            val isRowFocused = row == focusRow
                            GuideRow(
                                channel = ch,
                                programs = progs,
                                viewStart = viewStart,
                                span = span,
                                now = now,
                                pxPerMs = pxPerMs,
                                focusedStart = if (isRowFocused && (gridFocused || (!isTv && !isPhone))) (programAt(progs ?: emptyList(), anchor)?.startMs ?: NO_PROG) else null,
                                rowFocused = isRowFocused,
                                frozen = frozen,
                                rowHeight = rowH,
                                compact = isPhone,
                                onTapChannel = {
                                    focusRow = row
                                    activate(row, null)
                                },
                                onTapTime = { t, long ->
                                    focusRow = row
                                    val p = programAt(progs ?: emptyList(), t)
                                    anchor = p?.startMs?.coerceAtLeast(viewStart) ?: t
                                    // Tap on a finished show that Jio can replay: replay it. Otherwise
                                    // (and on long-press) its details.
                                    val req = if (!long && p != null && p.stopMs <= System.currentTimeMillis()) Catchup.request(ch, p) else null
                                    val idx = indexOf(ch.id)
                                    if (req != null && idx != null) onReplay(idx, playGroup, req)
                                    else details = DetailsRequest(row, p)
                                },
                            )
                        }
                    }
                }

                LaunchedEffect(Unit) { if (isTv) runCatching { gridFocus.requestFocus() } }
            }
        }
    }

    }

    // Back on the grid after the details dialog closes (TV): focus doesn't always return by itself.
    var detailsWasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(details == null) {
        if (details != null) detailsWasOpen = true
        else if (detailsWasOpen && isTv) runCatching { gridFocus.requestFocus() }
    }

    details?.let { req ->
        val ch = channels.getOrNull(req.row)
        if (ch == null) { details = null; return@let }
        GuideDetails(
            channel = ch,
            prog = req.prog,
            now = now,
            onWatch = {
                details = null
                indexOf(ch.id)?.let { onPlay(it, playGroup) }
            },
            // On now: from its start up to a minute ago (Jio has no recording of the future yet).
            onWatchFromStart = req.prog?.let { p ->
                val t = com.fenyx.jtv.data.JioClock.nowMs()
                if (t < p.stopMs) Catchup.startOver(ch, p, t) else Catchup.request(ch, p, now)
            }?.let { cu ->
                {
                    details = null
                    indexOf(ch.id)?.let { onReplay(it, playGroup, cu) }
                }
            },
            onClose = { details = null },
        )
    }
    }
}

private const val NO_PROG = Long.MIN_VALUE

private data class DetailsRequest(val row: Int, val prog: EpgProgram?)

/** Programme covering [t], or null for a gap / no guide data. */
private fun programAt(programs: List<EpgProgram>, t: Long): EpgProgram? =
    programs.firstOrNull { it.startMs <= t && t < it.stopMs }

/** Window opens 30 min before now (rounded to 5 min), like the mockup: you see what just started. */
private fun initialWindowStart(now: Long): Long {
    val t = now - HALF_HOUR
    return t - t % (5 * MIN)
}

/** 2.5 h on a TV; narrower screens show less time so cells stay readable (≥ ~3 dp per minute). */
private fun windowSpan(timeline: Dp, isTv: Boolean): Long {
    val dpPerMin = if (isTv) 4.4f else 3.2f
    val minutes = (timeline.value / dpPerMin).toInt().coerceIn(60, 150)
    return (minutes - minutes % 15) * MIN
}

@Composable
private fun dayLabel(t: Long, now: Long): String {
    fun dayNo(ms: Long) = Calendar.getInstance().run { timeInMillis = ms; get(Calendar.YEAR) * 400 + get(Calendar.DAY_OF_YEAR) }
    return when (dayNo(t) - dayNo(now)) {
        0 -> stringResource(R.string.time_today)
        1 -> stringResource(R.string.time_tomorrow)
        -1 -> stringResource(R.string.time_yesterday)
        else -> formatDay(t)
    }
}

/** Guide-only pseudo category: channels with Jio catch-up. */
private const val GROUP_REPLAY = "__REPLAY__"

@Composable
private fun categoryLabel(group: String): String = when (group) {
    GROUP_REPLAY -> stringResource(R.string.guide_cat_replay)
    else -> com.fenyx.jtv.ui.main.groupLabel(group)
}

// ───────────────────────── Pieces ─────────────────────────

@Composable
private fun GuideOff(onTurnOn: () -> Unit, onOpenSettings: () -> Unit) {
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Column(Modifier.widthIn(max = 420.dp).padding(top = 32.dp)) {
        StageIntro(stringResource(R.string.guide_off_message), null)
        PanelButtons {
            JtvButton(stringResource(R.string.guide_turn_on), onTurnOn, Modifier.fillMaxWidth().focusRequester(first), primary = true)
            JtvButton(stringResource(R.string.guide_open_settings), onOpenSettings, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun CategoryChips(
    modifier: Modifier,
    categories: List<String>,
    sources: List<Pair<String, String>>,
    source: String,
    onSource: (String) -> Unit,
    selected: String,
    onSelect: (String) -> Unit,
    selectedFocus: FocusRequester,
    downTarget: FocusRequester,
) {
    val c = Jtv.colors
    val isTv = Jtv.isTv
    Row(
        modifier
            .offset(x = -com.fenyx.jtv.ui.stage.TabInset)
            .fadeLastWord()
            .horizontalScroll(rememberScrollState())
            .padding(end = 24.dp).padding(vertical = if (isTv) 2.dp else 0.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        sources.forEach { (id, name) ->
            com.fenyx.jtv.ui.stage.WordTab(name, id == source, { onSource(id) }, Modifier.focusProperties { down = downTarget }, outlined = true)
        }
        categories.forEach { cat ->
            val isSel = cat == selected
            com.fenyx.jtv.ui.stage.WordTab(
                categoryLabel(cat), isSel, { onSelect(cat) },
                Modifier.then(if (isSel) Modifier.focusRequester(selectedFocus) else Modifier).focusProperties { down = downTarget },
            )
        }
    }
}

/** The selected show, beside its picture: title, channel and times (or why it can't be replayed), what it's about. */
@Composable
private fun FocusLine(channel: Channel?, prog: EpgProgram?, now: Long, day: String) {
    val c = Jtv.colors
    val number = channel?.let { shownNumber(it) } ?: 0
    Column(Modifier.fillMaxWidth(0.56f).height(104.dp).padding(top = 8.dp)) {
        Text(
            prog?.title ?: if (channel != null) stringResource(R.string.guide_no_guide_for_channel) else "",
            style = textStyle(26.sp, FontWeight.Bold), color = c.tx, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
        if (channel != null) Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            JText((if (number > 0) "$number " else "") + channel.name, 15.sp, weight = FontWeight.SemiBold, modifier = Modifier.weight(1f, fill = false))
            if (prog != null) {
                Spacer(Modifier.width(16.dp))
                when {
                    prog.startMs <= now && now < prog.stopMs -> com.fenyx.jtv.ui.stage.ShowTime(prog, now, Modifier.width(280.dp), size = 15.sp)
                    prog.stopMs <= now -> JText(
                        "$day, ${formatTime(prog.startMs)}. " + stringResource(if (Catchup.isReplayable(channel, prog, now)) R.string.guide_ok_to_replay else R.string.guide_not_replayable),
                        15.sp,
                    )
                    else -> JText("$day, ${formatTime(prog.startMs)} – ${formatTime(prog.stopMs)}", 15.sp)
                }
            }
        }
        if (prog != null && prog.description.isNotBlank()) Text(
            prog.description, style = textStyle(14.sp), color = c.tx.copy(alpha = 0.76f), maxLines = 2,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp).weight(1f, fill = false),
        )
    }
}

@Composable
private fun TimeRuler(viewStart: Long, span: Long, now: Long, frozen: Dp, timeline: Dp) {
    val c = Jtv.colors
    val dpPerMs = timeline.value / span
    Row(Modifier.fillMaxWidth().height(30.dp)) {
        Box(Modifier.width(frozen).fillMaxHeight(), contentAlignment = Alignment.CenterStart) {
            if (!Jtv.isTv) Text(dayLabel(viewStart + HALF_HOUR, now), style = textStyle(14.sp), color = c.t2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.width(timeline).fillMaxHeight().clipToBounds()) {
            val nowX = (now - viewStart) * dpPerMs
            val showPill = now in viewStart until viewStart + span
            var k = viewStart - viewStart % HALF_HOUR
            if (k < viewStart) k += HALF_HOUR
            while (k < viewStart + span) {
                val x = (k - viewStart) * dpPerMs
                // Skip an hour that would sit under the now pill or be cut by the edge.
                if ((!showPill || x > nowX + 66f || x < nowX - 88f) && x < timeline.value - 60f) {
                    Text(
                        formatTime(k),
                        modifier = Modifier.offset(x = x.dp - 2.dp).align(Alignment.CenterStart),
                        style = textStyle(14.sp),
                        color = c.t2,
                        maxLines = 1,
                    )
                }
                k += HALF_HOUR
            }
            if (showPill) {
                Box(
                    Modifier
                        .offset(x = (nowX - 26f).coerceAtLeast(0f).dp)
                        .align(Alignment.CenterStart)
                        .clip(StageShape.Round)
                        .background(c.acc)
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(formatTime(now), style = numberStyle(14.sp), color = c.accTx, maxLines = 1)
                }
            }
        }
    }
}

@Composable
private fun GuideRow(
    channel: Channel,
    programs: List<EpgProgram>?,
    viewStart: Long,
    span: Long,
    now: Long,
    pxPerMs: Float,
    /** Start of the focused programme in this row, [NO_PROG] for a focused gap/empty row, null = not focused. */
    focusedStart: Long?,
    rowFocused: Boolean,
    frozen: Dp,
    rowHeight: Dp,
    compact: Boolean,
    onTapChannel: () -> Unit,
    onTapTime: (t: Long, long: Boolean) -> Unit,
) {
    val c = Jtv.colors
    val density = LocalDensity.current
    val viewEnd = viewStart + span
    val tapTime by rememberUpdatedState(onTapTime)
    val tapChannel by rememberUpdatedState(onTapChannel)
    val toTime by rememberUpdatedState { x: Float -> viewStart + (x / pxPerMs).toLong() }

    Row(Modifier.fillMaxWidth().height(rowHeight), verticalAlignment = Alignment.CenterVertically) {
        // ── Frozen channel column ──
        Row(
            Modifier
                .width(frozen)
                .fillMaxHeight()
                .pointerInput(Unit) { detectTapGestures(onTap = { tapChannel() }) },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 10.dp),
        ) {
            Text(
                shownNumber(channel).let { if (it > 0) it.toString() else "" },
                modifier = Modifier.width(if (compact) 40.dp else 42.dp),
                style = numberStyle(if (compact) 16.sp else 17.sp),
                color = c.tx,
                textAlign = if (compact) TextAlign.End else TextAlign.Start,
                maxLines = 1,
            )
            com.fenyx.jtv.ui.stage.BareLogo(channel.logoUrl, Modifier.size(if (compact) 48.dp else 40.dp, 28.dp), Alignment.Center)
            if (!compact) {
                JText(channel.name, 16.sp, color = if (rowFocused) c.tx else c.t2, weight = if (rowFocused) FontWeight.SemiBold else FontWeight.Normal,
                    modifier = Modifier.weight(1f, fill = false))
                // Channels Jio lets you replay carry the replay mark, so it's clear where catch-up exists.
                if (channel.isCatchup) androidx.tv.material3.Icon(
                    com.fenyx.jtv.ui.player.PlayerIcons.Replay, contentDescription = stringResource(R.string.guide_replay_available),
                    tint = c.t2, modifier = Modifier.padding(end = 10.dp).size(14.dp),
                )
            }
        }

        // ── Programme cells (absolute offsets, only inside the window) ──
        Box(
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .clipToBounds()
                .pointerInput(Unit) {
                    detectTapGestures(
                        onTap = { tapTime(toTime(it.x), false) },
                        onLongPress = { tapTime(toTime(it.x), true) },
                    )
                },
        ) {
            val visible = programs?.filter { it.stopMs > viewStart && it.startMs < viewEnd }.orEmpty()
            if (visible.isEmpty()) {
                val focused = focusedStart != null
                Cell(
                    title = if (programs.isNullOrEmpty()) stringResource(R.string.guide_no_guide_for_channel) else stringResource(R.string.guide_nothing_scheduled),
                    time = null,
                    xDp = 0.dp,
                    widthDp = with(density) { (span * pxPerMs).toDp() },
                    focused = focused,
                    onNow = false,
                    past = false,
                    muted = true,
                )
            } else {
                visible.forEach { p ->
                    val s = maxOf(p.startMs, viewStart)
                    val e = minOf(p.stopMs, viewEnd)
                    val x = with(density) { ((s - viewStart) * pxPerMs).toDp() }
                    val w = with(density) { ((e - s) * pxPerMs).toDp() }
                    val past = p.stopMs <= now
                    val replayable = past && Catchup.isReplayable(channel, p, now)
                    val isFocused = focusedStart != null && focusedStart == p.startMs
                    Cell(
                        title = p.title,
                        // The focused finished show that can't be replayed says so (dimmed cells don't).
                        time = if (isFocused && past && !replayable) stringResource(R.string.guide_not_replayable) else formatTime(p.startMs),
                        xDp = x,
                        widthDp = w,
                        focused = isFocused,
                        onNow = p.startMs <= now && now < p.stopMs,
                        // Finished shows Jio can replay stay at full strength, with a small replay mark.
                        past = past && !replayable,
                        muted = false,
                        replay = replayable,
                    )
                }
            }
        }
    }
}

@Composable
private fun Cell(
    title: String,
    time: String?,
    xDp: Dp,
    widthDp: Dp,
    focused: Boolean,
    onNow: Boolean,
    past: Boolean,
    muted: Boolean,
    /** Can be watched again (catch-up): a small replay mark before the time. */
    replay: Boolean = false,
) {
    val c = Jtv.colors
    val w = (widthDp - 3.dp).coerceAtLeast(2.dp)
    val bg = when {
        focused -> c.inv
        onNow -> c.tx.copy(alpha = 0.17f)
        else -> c.tx.copy(alpha = 0.08f)
    }
    val fg = if (focused) c.invTx else if (muted) c.t2 else c.tx
    Box(
        Modifier
            .offset(x = xDp)
            .width(w)
            .fillMaxHeight()
            .padding(vertical = 3.dp)
            .then(if (past && !focused) Modifier.alpha(0.5f) else Modifier)
            .clip(StageShape.Picture)
            .background(bg)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (w > 64.dp) { // narrower, only "L…" would fit
            Column {
                JText(title, 16.sp, color = fg, weight = if (muted) FontWeight.Normal else FontWeight.SemiBold)
                if (time != null) {
                    val tc = if (focused) c.invTx.copy(alpha = 0.75f) else c.t2
                    if (replay) Row(verticalAlignment = Alignment.CenterVertically) {
                        androidx.tv.material3.Icon(
                            com.fenyx.jtv.ui.player.PlayerIcons.Replay, contentDescription = stringResource(R.string.guide_can_be_replayed),
                            tint = if (focused) c.invTx else c.acc,
                            modifier = Modifier.padding(end = 4.dp).size(16.dp),
                        )
                        JText(time, 14.sp, color = tc)
                    } else JText(time, 14.sp, color = tc)
                }
            }
        }
    }
}

@Composable
private fun GuideDetails(
    channel: Channel,
    prog: EpgProgram?,
    now: Long,
    onWatch: () -> Unit,
    /** Non-null when Jio can replay [prog] from its start (catch-up). */
    onWatchFromStart: (() -> Unit)?,
    onClose: () -> Unit,
) {
    val c = Jtv.colors
    val first = remember { FocusRequester() }
    FocusOnShow(first)
    val name = shownNumber(channel).let { if (it > 0) "$it  " else "" } + channel.name
    val time = prog?.let { p ->
        stringResource(R.string.guide_detail_line, dayLabel(p.startMs, now), formatTime(p.startMs), formatTime(p.stopMs), when {
            p.stopMs <= now && onWatchFromStart == null -> stringResource(R.string.guide_not_replayable)
            p.stopMs <= now -> stringResource(R.string.guide_already_shown)
            p.startMs <= now -> stringResource(R.string.guide_on_now)
            else -> stringResource(R.string.time_starts_at, formatTime(p.startMs))
        })
    } ?: stringResource(R.string.guide_no_programme_info)
    StagePanel(onClose, prog?.title ?: channel.name, if (prog != null) "$name\n$time" else time) {
        if (prog != null && prog.description.isNotBlank()) Text(
            prog.description, style = textStyle(15.sp), color = c.t2,
            // A remote can't scroll plain text: keep the buttons on screen.
            maxLines = if (Jtv.isTv) 8 else 14, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
        )
        PanelButtons {
            val wide = Modifier.fillMaxWidth()
            val live = stringResource(if (prog == null || now in prog.startMs until prog.stopMs) R.string.guide_watch else R.string.guide_watch_live)
            val replay = @Composable { m: Modifier -> onWatchFromStart?.let { JtvButton(stringResource(R.string.guide_watch_from_start), it, m, primary = m !== wide) }; Unit }
            // A finished show: replaying it is the point of opening it.
            if (prog != null && prog.stopMs <= now && onWatchFromStart != null) {
                replay(wide.focusRequester(first))
                JtvButton(live, onWatch, wide)
            } else {
                JtvButton(live, onWatch, wide.focusRequester(first), primary = true)
                replay(wide)
            }
            if (!Jtv.isTv) JtvButton(stringResource(R.string.guide_close), onClose, wide)
        }
    }
}
