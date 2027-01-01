package com.fenyx.jtv.ui.main

import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.FocusDirection
import com.fenyx.jtv.data.shownNo
import com.fenyx.jtv.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed as gridItemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.Text
import com.fenyx.jtv.data.Channel
import com.fenyx.jtv.data.FavoriteOrder
import com.fenyx.jtv.data.Playlist
import com.fenyx.jtv.data.SettingsManager
import com.fenyx.jtv.theme.FormFactor
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.components.JtvButton
import com.fenyx.jtv.ui.stage.isWideForm
import com.fenyx.jtv.ui.stage.hang
import com.fenyx.jtv.ui.stage.StagePage
import com.fenyx.jtv.ui.stage.StageLine
import com.fenyx.jtv.ui.stage.StageIntro
import com.fenyx.jtv.ui.stage.SideColumn
import com.fenyx.jtv.ui.stage.FocusOnShow
import com.fenyx.jtv.ui.components.LocalNow
import com.fenyx.jtv.ui.components.nowNext
import com.fenyx.jtv.ui.components.rememberMinuteClock
import com.fenyx.jtv.ui.components.textStyle
import com.fenyx.jtv.ui.stage.Featured
import com.fenyx.jtv.ui.stage.NoFocusScroll
import com.fenyx.jtv.ui.stage.StageCard
import com.fenyx.jtv.ui.stage.StageHome
import com.fenyx.jtv.ui.stage.StagePhone
import com.fenyx.jtv.ui.stage.StageRow
import com.fenyx.jtv.ui.stage.StageTabs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** A category entry shown in the column (TV/tablet) or the chips (phone). */
private data class Category(val key: String, val label: String, val count: Int)

internal fun homeSourceIds(
    jioOn: Boolean,
    ottVisible: Boolean,
    groups: List<String>,
    playlists: List<com.fenyx.jtv.data.Playlist>,
): List<String> {
    val base = homeSources(groups, playlists)
    return if (jioOn && ottVisible && "" !in base) listOf("") + base else base
}

/**
 * v2 "Everyday" home (approved round-2 mockups D-tv-home, D-tablet-home, D-phone-home):
 * categories · channel list · preview on TV and wide tablets; chips · list · bottom bar on phones.
 * Live TV is the first screen; OK / tap plays; hold OK / long-press / the ⋮ button opens channel options.
 */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun MainScreen(
    onChannelClick: (Int, String?) -> Unit,
    onSettingsClick: () -> Unit,
    onSearchClick: () -> Unit = {},
    onGuideClick: () -> Unit = {},
    ottVisible: Boolean = false,
    onOttClick: () -> Unit = {},
    modifier: Modifier = Modifier,
    viewModel: MainViewModel = viewModel(),
) {
    val c = Jtv.colors
    val context = LocalContext.current
    val settingsManager = remember { SettingsManager(context) }

    val everyChannel by viewModel.displayChannels.collectAsState()
    val groups by viewModel.groups.collectAsState()
    val isLoading by viewModel.isLoading.collectAsState()
    val error by viewModel.error.collectAsState()
    val selectedGroup by viewModel.selectedGroup.collectAsState()
    val groupChannels by viewModel.filteredChannels.collectAsState()
    val favoriteChannels by viewModel.favoriteChannels.collectAsState()
    val epgMode by settingsManager.epgModeFlow.collectAsState(initial = false)
    val epgData by viewModel.epgData.collectAsState()
    // List or grid (null until the saved choice has loaded, so nothing flashes in the wrong view).
    val savedGrid by settingsManager.channelGridFlow.collectAsState(initial = null)
    val homeList by settingsManager.homeListFlow.collectAsState(initial = null)
    val gridPicked by settingsManager.channelGridPickedFlow.collectAsState(initial = null)
    val gridPref = savedGrid.takeIf { homeList != null && gridPicked != null }
    // Simple mode: no categories, just Favourites | All channels (All alone until there are favourites),
    // and its own list/grid choice in Settings (grid unless changed; no switch on the home screen).
    val simple = settingsManager.uiModeFlow.collectAsState(initial = null).value == SettingsManager.UI_SIMPLE
    val simpleGrid by settingsManager.simpleGridFlow.collectAsState(initial = true)
    // TVs choose with Home style, phones and tablets with Channel view.
    val screen = androidx.compose.ui.platform.LocalConfiguration.current
    val wide = isWideHome()
    val grid = showsGrid(Jtv.isTv, wide, homeList == true, simple, simpleGrid, gridPref.takeIf { gridPicked == true })
    val listHome = wide && !grid
    val scope = rememberCoroutineScope()
    com.fenyx.jtv.ui.settings.UpdatePrompt(viewModel)
    val lastChannelId by settingsManager.lastChannelIdFlow.collectAsState(initial = null)
    val remoteMap by settingsManager.remoteKeyMapFlow.collectAsState(initial = com.fenyx.jtv.data.RemoteKeys.Default)
    // Paired TVs on the same Wi-Fi, for "Play on <TV>" in the channel options.
    val playTargets by com.fenyx.jtv.sync.LanSync.playTargets.collectAsState()

    LaunchedEffect(Unit) { viewModel.fetchChannels() }
    // Once channels are there, quietly resolve the likely first picks (last channel, favourites).
    LaunchedEffect(everyChannel.isNotEmpty()) { if (everyChannel.isNotEmpty()) viewModel.warmLikelyChannels() }
    val now = rememberMinuteClock()

    val group = selectedGroup ?: MainViewModel.GROUP_ALL
    val isFavoritesGroup = group == MainViewModel.GROUP_FAVORITES

    val recentIds by viewModel.recentIds.collectAsState()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val catPrefs by viewModel.categoryPrefs.collectAsState()
    val allChannels by viewModel.allChannels.collectAsState()
    val favoriteOrder by viewModel.favoriteOrder.collectAsState()
    // ── Sources: JioTV (with JiotvPlus) and each own playlist. With more than one, the categories start with
    // them, and everything on the page, Favourites / Recent / All too, is about the chosen one only.
    val playlists by settingsManager.playlistsFlow.collectAsState(initial = emptyList())
    val jioOn by settingsManager.jioEnabledFlow.collectAsState(initial = true)
    val playlistCounts by com.fenyx.jtv.data.CustomPlaylist.counts.collectAsState()
    val playlistsLoading by viewModel.playlistsLoading.collectAsState()
    val sourceIds = remember(groups, playlists, jioOn, ottVisible) {
        homeSourceIds(jioOn, ottVisible, groups, playlists)
    }
    val pickedSource by viewModel.pickedSource.collectAsState()
    val source = shownSource(pickedSource, group, sourceIds)
    // A lambda, not a local fun: a `::selectSource` counts as unchanged, so the rows kept the one from start-up with its old [source].
    val selectSource: (String) -> Unit = { s -> if (s != source) viewModel.pickSource(s) }
    // null = there is only one, nothing to keep apart.
    val only = source.takeIf { sourceIds.size > 1 }
    val displayChannels = remember(everyChannel, only) { everyChannel.ofSource(only) }
    val filteredChannels = remember(groupChannels, only, group, simple) { groupChannels.ofSource(sourceIn(group, only, simple)) }
    val recentCount = remember(recentIds, displayChannels) { val ids = displayChannels.mapTo(HashSet()) { it.id }; recentIds.count { it in ids } }
    val favoritesList = remember(allChannels, everyChannel, favoriteOrder, only, simple) {
        FavoriteOrder.sortedFavorites(allChannels.ifEmpty { everyChannel }.ofSource(sourceIn(MainViewModel.GROUP_FAVORITES, only, simple)), favoriteOrder) { it.id }
    }
    val sourceCounts = remember(everyChannel) { everyChannel.groupingBy { it.source }.eachCount() }
    // A playlist with nothing on Home yet says why: still loading, or it couldn't be loaded.
    val jioName = stringResource(if (jioOn) R.string.playlist_jiotv else R.string.playlist_jiotvplus)
    val loadingLabel = stringResource(R.string.custom_playlist_loading)
    val failedLabel = stringResource(R.string.playlist_failed_short)
    val sources = remember(sourceIds, playlists, sourceCounts, playlistCounts, playlistsLoading, isLoading, jioName, loadingLabel, failedLabel) {
        sourceIds.map { id ->
            val p = playlists.firstOrNull { it.id == id }
            val name = p?.name ?: jioName
            val status = when {
                p == null || (sourceCounts[id] ?: 0) > 0 -> null
                playlistsLoading || isLoading || playlistCounts[id] == null -> loadingLabel
                else -> failedLabel
            }
            id to (if (status != null) "$name, $status" else name)
        }
    }
    val categories = remember(displayChannels, groups, favoritesList, recentCount, ctx, catPrefs, source, sources.size) {
        val counts = displayChannels.groupingBy { it.group }.eachCount()
        buildList<Category> {
            if (favoritesList.isNotEmpty()) add(Category(MainViewModel.GROUP_FAVORITES, ctx.getString(R.string.home_cat_favourites), favoritesList.size))
            if (recentCount > 0) add(Category(MainViewModel.GROUP_RECENT, ctx.getString(R.string.home_cat_recent), recentCount))
            add(Category(MainViewModel.GROUP_ALL, ctx.getString(R.string.home_cat_all_channels), displayChannels.size))
            groupsOf(only, groups)
                .forEach { g ->
                    val n = if (g == MainViewModel.GROUP_HD) displayChannels.count { isHdName(it.name) } else counts[g] ?: 0
                    if (n == 0 && isSharedCategory(g)) return@forEach
                    add(Category(g, Labels.groupRes(g)?.let(ctx::getString) ?: com.fenyx.jtv.data.CustomPlaylist.displayGroup(g), n))
                }
        }.let { list ->
            val byKey = list.associateBy { it.key }
            catPrefs.arrange(list.map { it.key }, MainViewModel.GROUP_ALL).mapNotNull { byKey[it] }
        }
    }
    val noFavourites = favoritesList.isEmpty() && allChannels.isNotEmpty()
    LaunchedEffect(simple, group, noFavourites) {
        val ok = group == MainViewModel.GROUP_ALL || (group == MainViewModel.GROUP_FAVORITES && !noFavourites)
        if (simple && !ok) viewModel.setSelectedGroup(if (noFavourites) MainViewModel.GROUP_ALL else MainViewModel.GROUP_FAVORITES)
    }
    val indexById = remember(everyChannel) { everyChannel.withIndex().associate { (i, ch) -> ch.id to i } }

    // ── Favourites reorder (issue #1): arrows move the lifted channel, OK saves, Back cancels ──
    var movingId by remember { mutableStateOf<String?>(null) }
    var workingOrder by remember { mutableStateOf<List<Channel>?>(null) }
    var menuChannel by remember { mutableStateOf<Channel?>(null) }
    val shown = workingOrder ?: filteredChannels
    fun cancelMove() { movingId = null; workingOrder = null }
    fun commitMove() { workingOrder?.let { l -> viewModel.saveFavoriteOrder(l.map { it.id }) }; cancelMove() }
    LaunchedEffect(group) { if (!isFavoritesGroup) cancelMove() }
    androidx.activity.compose.BackHandler(enabled = movingId != null) { cancelMove() }

    fun play(ch: Channel) {
        if (movingId != null) {
            val list = workingOrder ?: return
            val from = list.indexOfFirst { it.id == movingId }
            val to = list.indexOfFirst { it.id == ch.id }
            if (from >= 0 && to >= 0) workingOrder = FavoriteOrder.move(list, from, to)
            commitMove(); return
        }
        val targetIndex = if (isFavoritesGroup) {
            // The player counts in the whole list of favourites (see playIndex).
            viewModel.getChannelsByGroup(group).indexOfFirst { it.id == ch.id }.coerceAtLeast(0)
        } else {
            indexById[ch.id] ?: 0
        }
        onChannelClick(targetIndex, selectedGroup)
    }

    fun actionsFor(ch: Channel): List<ChannelAction> = buildList {
        val isFav = favoriteChannels.contains(ch.id)
        add(ChannelAction(ctx.getString(R.string.home_watch)) { play(ch) })
        // Catch-up: the guide, on this channel, a little back in time (Jio keeps 7 days).
        if (ch.isCatchup) add(ChannelAction(ctx.getString(R.string.home_action_replay_earlier), ctx.getString(R.string.home_action_replay_earlier_note)) {
            viewModel.requestGuideFocus(ch.id)
            onGuideClick()
        })
        add(
            if (isFav) ChannelAction(ctx.getString(R.string.home_action_remove_favourite), confirm = ctx.getString(R.string.home_confirm_remove_favourite, ch.name)) { viewModel.toggleFavorite(ch.id) }
            else ChannelAction(ctx.getString(R.string.home_action_add_favourite)) { viewModel.toggleFavorite(ch.id) }
        )
        // Playlist channel ids only mean something on this TV (its own playlists and number blocks).
        if (ch.source.isEmpty()) playTargets.forEach { tv ->
            add(ChannelAction(ctx.getString(R.string.home_action_play_on, tv.name)) { com.fenyx.jtv.sync.LanSync.playOn(tv.id, ch.id) })
        }
        if (isFavoritesGroup && filteredChannels.size > 1) {
            val i = filteredChannels.indexOfFirst { it.id == ch.id }
            add(ChannelAction(ctx.getString(R.string.home_action_move), ctx.getString(if (grid) R.string.home_action_move_note_grid else R.string.home_action_move_note)) {
                workingOrder = filteredChannels; movingId = ch.id
            })
            if (i > 0) add(ChannelAction(ctx.getString(R.string.home_action_move_top)) {
                viewModel.saveFavoriteOrder(FavoriteOrder.move(filteredChannels, i, 0).map { it.id })
            })
            if (i in 0 until filteredChannels.lastIndex) add(ChannelAction(ctx.getString(R.string.home_action_move_bottom)) {
                viewModel.saveFavoriteOrder(FavoriteOrder.move(filteredChannels, i, filteredChannels.lastIndex).map { it.id })
            })
            add(ChannelAction(ctx.getString(R.string.home_action_group_by_category), ctx.getString(R.string.home_action_group_by_category_note)) {
                viewModel.groupFavoritesByCategory()
            })
        }
    }
    menuChannel?.let { ch -> ChannelActionsDialog(ch, actionsFor(ch)) { menuChannel = null } }
    var confirmUnfav by remember { mutableStateOf<Channel?>(null) }
    confirmUnfav?.let { ch ->
        ChannelActionsDialog(
            ch, emptyList(),
            startWith = ChannelAction(ctx.getString(R.string.home_action_remove), confirm = ctx.getString(R.string.home_confirm_remove_favourite, ch.name)) { viewModel.toggleFavorite(ch.id) },
        ) { confirmUnfav = null }
    }

    // ── Number entry (0–9 tunes the real Jio channel number) ──
    var digits by remember { mutableStateOf("") }
    LaunchedEffect(digits) {
        if (digits.isEmpty()) return@LaunchedEffect
        // Wait for another digit only while a longer number in the list could still match (15 → 150, 1500…).
        val reachable = (shown.asSequence() + displayChannels.asSequence()).map { it.shownNo } +
            (if (isFavoritesGroup) (1..shown.size).asSequence() else emptySequence())
        if (numberEntryCanGrow(digits, reachable.asIterable())) delay(settingsManager.numberWaitMsFlow.first().toLong())
        val n = digits.toIntOrNull()
        digits = ""
        // In Favourites the numbers are positions (1, 2, 3…), so 2 is the second favourite (#7).
        val target = (if (isFavoritesGroup && n != null) shown.getOrNull(n - 1) else null)
            // The chosen source only: a playlist's 5 is not Jio's 5.
            ?: shown.firstOrNull { it.shownNo == n } ?: displayChannels.firstOrNull { it.shownNo == n }
            ?: return@LaunchedEffect
        // Index inside the shown list's own contract (favourites/global index their own list); else display index, no group.
        val inGroup = if (shown.any { it.id == target.id }) playIndex(target.id, group, viewModel.getChannelsByGroup(group), everyChannel) else null
        if (inGroup != null) onChannelClick(inGroup, selectedGroup)
        else indexById[target.id]?.let { onChannelClick(it, null) }
    }

    val listState = rememberLazyListState()
    val gridState = rememberLazyGridState()
    // Columns of the grid as laid out (0 until it has been measured once).
    var gridCols by remember { mutableIntStateOf(0) }
    var focusedId by remember { mutableStateOf<String?>(null) }
    // Stage: the picture steps aside once the user goes down into the grid, and is back on its first row.
    // Coming back from the player lands on the channel with its picture, whatever row it is in.
    var inGrid by remember { mutableStateOf(false) }
    var gridFocused by remember { mutableStateOf(false) }
    // Below the first row, also on a page that reopened deep in the list: Back goes to the top before it leaves.
    var belowTop by remember { mutableStateOf(false) }
    val lastRow = remember { intArrayOf(-1) }
    fun onCardFocus(i: Int) {
        val row = i / gridCols.coerceAtLeast(1)
        belowTop = row > 0
        if (row == 0) inGrid = false else if (lastRow[0] != -1 && lastRow[0] != row) inGrid = true
        lastRow[0] = row
    }
    // Another category picked from the tabs: start at its first channel.
    val shownGroup = remember { arrayOf(group) }
    LaunchedEffect(group) {
        if (shownGroup[0] == group) return@LaunchedEffect
        shownGroup[0] = group
        if (wide && !gridFocused) { focusedId = null; inGrid = false; lastRow[0] = -1; if (listHome) listState.scrollToItem(0) else gridState.scrollToItem(0) }
    }
    // Stage grid: Up/Down are worked out here instead of by focus search, which picks the wrong column when the
    // next row isn't laid out yet. The row you are on sits second, with the row above and the rows below in view.
    val cardFocus = remember { HashMap<String, FocusRequester>() }
    val stepJob = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    val stepGoal = remember { intArrayOf(-1) }
    val lowRam = remember { (context.getSystemService(android.content.Context.ACTIVITY_SERVICE) as? android.app.ActivityManager)?.isLowRamDevice == true }
    fun stepRow(key: GridKey): Boolean {
        val from = stepGoal[0].takeIf { it in shown.indices } ?: shown.indexOfFirst { it.id == focusedId }
        if (from < 0) return false
        val cols = gridCols.coerceAtLeast(1)
        val to = gridMoveTarget(from, key, cols, shown.size)
        if (to == from) return key == GridKey.Down // Up from the first row goes on to the categories
        stepGoal[0] = to
        stepJob[0]?.cancel()
        stepJob[0] = scope.launch {
            val id = shown[to].id
            val top = (to / cols - 1).coerceAtLeast(0) * cols
            if (id !in cardFocus) { gridState.scrollToItem(top); androidx.compose.runtime.withFrameNanos { } }
            cardFocus[id]?.let { f -> runCatching { f.requestFocus() } }
            stepGoal[0] = -1
            androidx.compose.runtime.withFrameNanos { }
            if (lowRam) gridState.scrollToItem(top) else gridState.animateScrollToItem(top)
        }
        return true
    }
    // Back from down in the grid: up to the first row, where the categories and sections are one step away.
    androidx.activity.compose.BackHandler(enabled = wide && Jtv.isTv && belowTop && gridFocused && movingId == null) {
        stepJob[0]?.cancel(); stepGoal[0] = -1
        stepJob[0] = scope.launch {
            if (listHome) listState.scrollToItem(0) else gridState.scrollToItem(0)
            androidx.compose.runtime.withFrameNanos { }
            shown.firstOrNull()?.let { cardFocus[it.id] }?.let { f -> runCatching { f.requestFocus() } }
        }
    }
    // Set when the user flips List/Grid: the channel they were on gets scrolled into view and is the one
    // focus lands on when they press Down into the new view. Cleared as soon as a channel takes focus.
    var restoreId by remember { mutableStateOf<String?>(null) }
    // True while the channel that owns [targetFocus] is composed (focusing an unattached one would crash).
    val targetAttached = remember { booleanArrayOf(false) }

    // Initial focus: the channel that was playing (back from the player), else the first channel.
    val targetFocus = remember { FocusRequester() }
    val focusTargetId = remember(shown, lastChannelId, restoreId) {
        if (movingId != null) movingId
        else restoreId?.takeIf { id -> shown.any { it.id == id } } ?: shown.firstOrNull { it.id == lastChannelId }?.id ?: shown.firstOrNull()?.id
    }
    var initialFocusDone by remember { mutableStateOf(false) }
    // Touch devices get no initial focus highlight (a focus ring there reads as "selected").
    val requestInitialFocus = Jtv.isTv
    LaunchedEffect(focusTargetId, gridPref, gridCols) {
        if (!requestInitialFocus || initialFocusDone || focusTargetId == null || movingId != null || gridPref == null) return@LaunchedEffect
        if (grid && gridCols == 0) return@LaunchedEffect // wait for the grid's first measure
        val idx = shown.indexOfFirst { it.id == focusTargetId }
        if (wide && grid) gridState.scrollToItem(idx.coerceAtLeast(0) / gridCols * gridCols)
        else if (grid) gridState.scrollToItem(gridScrollTarget(idx.coerceAtLeast(0), gridCols))
        else if (idx > 2) listState.scrollToItem(idx - 2)
        androidx.compose.runtime.withFrameNanos { }
        runCatching { targetFocus.requestFocus() }
        initialFocusDone = true
    }
    // After a List/Grid flip, bring the channel you were on into view in the new layout.
    LaunchedEffect(grid, gridCols) {
        val id = restoreId ?: return@LaunchedEffect
        if (grid && gridCols == 0) return@LaunchedEffect
        val idx = shown.indexOfFirst { it.id == id }
        if (idx < 0) return@LaunchedEffect
        if (grid) gridState.scrollToItem(gridScrollTarget(idx, gridCols)) else listState.scrollToItem((idx - 2).coerceAtLeast(0))
    }
    // Keep the moving row visible and focused after every step.
    LaunchedEffect(workingOrder) {
        val id = movingId ?: return@LaunchedEffect
        val idx = shown.indexOfFirst { it.id == id }
        if (idx < 0) return@LaunchedEffect
        if (grid) {
            val vis = gridState.layoutInfo.visibleItemsInfo.map { it.index }
            val cols = gridCols.coerceAtLeast(1)
            if (vis.size < cols || idx < vis.first() + cols || idx > vis.last() - cols) gridState.scrollToItem(gridScrollTarget(idx, cols))
        } else {
            val vis = listState.layoutInfo.visibleItemsInfo.map { it.index }
            if (vis.size < 3 || idx <= vis.first() || idx >= vis.last()) listState.scrollToItem((idx - 2).coerceAtLeast(0))
        }
        androidx.compose.runtime.withFrameNanos { }
        runCatching { targetFocus.requestFocus() }
    }

    val keys = Modifier.onPreviewKeyEvent { e ->
        // Remote buttons: the keys mapped to Programme guide / Search open them from here too.
        if (movingId == null) {
            val n = e.nativeKeyEvent
            when (remoteMap.actionFor(n.keyCode, n.scanCode, hold = false)) {
                com.fenyx.jtv.data.RemoteAction.Guide -> {
                    if (e.type == KeyEventType.KeyDown && n.repeatCount == 0) onGuideClick()
                    return@onPreviewKeyEvent true
                }
                com.fenyx.jtv.data.RemoteAction.Search -> {
                    if (e.type == KeyEventType.KeyDown && n.repeatCount == 0) { viewModel.requestVoiceSearch(); onSearchClick() }
                    return@onPreviewKeyEvent true
                }
                else -> {}
            }
        }
        val code = e.nativeKeyEvent.keyCode
        val digit = when (code) {
            in android.view.KeyEvent.KEYCODE_0..android.view.KeyEvent.KEYCODE_9 -> code - android.view.KeyEvent.KEYCODE_0
            in android.view.KeyEvent.KEYCODE_NUMPAD_0..android.view.KeyEvent.KEYCODE_NUMPAD_9 -> code - android.view.KeyEvent.KEYCODE_NUMPAD_0
            else -> -1
        }
        if (digit >= 0 && movingId == null) {
            if (e.type == KeyEventType.KeyDown && digits.length < 4) digits += digit
            return@onPreviewKeyEvent true
        }
        val id = movingId ?: return@onPreviewKeyEvent false
        val list = workingOrder ?: return@onPreviewKeyEvent false
        if (e.key == Key.Enter || e.key == Key.DirectionCenter || e.key == Key.NumPadEnter) {
            if (e.type == KeyEventType.KeyUp) commitMove()
            return@onPreviewKeyEvent true
        }
        if (e.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        val step = when (e.key) {
            Key.DirectionUp -> GridKey.Up
            Key.DirectionDown -> GridKey.Down
            Key.DirectionLeft -> GridKey.Left
            Key.DirectionRight -> GridKey.Right
            else -> return@onPreviewKeyEvent false
        }
        // List: Up/Down one place (Left/Right do nothing). Grid: Left/Right one place, Up/Down a whole row.
        val from = list.indexOfFirst { it.id == id }
        val to = gridMoveTarget(from, step, if (grid) gridCols.coerceAtLeast(1) else 1, list.size)
        if (from >= 0 && to != from) workingOrder = FavoriteOrder.move(list, from, to)
        true
    }

    // Home's own "add a playlist" (JioTV off, nothing to show): 1 = on this TV, 2 = from phone or PC.
    var addSource by remember { mutableIntStateOf(0) }
    when (addSource) {
        1 -> com.fenyx.jtv.ui.settings.PlaylistDialog(
            initial = null, block = com.fenyx.jtv.data.Playlist.freeBlock(playlists) ?: 0,
            onSave = { p -> scope.launch { settingsManager.setPlaylists(settingsManager.playlistsFlow.first() + p) }; addSource = 0 },
            onDismiss = { addSource = 0 },
        )
        2 -> com.fenyx.jtv.ui.settings.WebSetupDialog(onDismiss = { addSource = 0 })
    }

    // The list is sorted and filtered off the main thread: channels are here, this category's aren't yet.
    // Without this the page flashed "No channels in this category" at every start.
    val listPending = allChannels.isNotEmpty() && (displayChannels.isEmpty() || (categories.firstOrNull { it.key == group }?.count ?: 0) > 0)
    val listContent: @Composable () -> Unit = {
        when {
            gridPref == null -> {}
            (isLoading || listPending) && shown.isEmpty() -> CenterMessage { CircularProgressIndicator(color = c.acc) ; Spacer(Modifier.height(14.dp)); Text(stringResource(R.string.home_loading_channels), style = textStyle(16.sp), color = c.t2) }
            error != null && shown.isEmpty() -> CenterMessage {
                Text(error ?: "", style = textStyle(17.sp), color = c.tx, textAlign = TextAlign.Center)
                Spacer(Modifier.height(16.dp))
                JtvButton(stringResource(R.string.common_try_again), onClick = { viewModel.retry() }, primary = true)
            }
            shown.isEmpty() -> CenterMessage { Text(stringResource(R.string.home_no_channels_in_category), style = textStyle(16.sp), color = c.t2) }
            grid -> BoxWithConstraints(Modifier.fillMaxSize()) {
                // Cards carry 6 dp of their own room for the focus ring, so the visible gap is 16 dp.
                val cols = if (Jtv.isTv) 5 else gridColumns(maxWidth.value, 156f, 4f, 2, 6)
                LaunchedEffect(cols) { gridCols = cols }
                LazyVerticalGrid(
                    columns = GridCells.Fixed(cols),
                    state = gridState,
                    modifier = Modifier.fillMaxSize().onFocusChanged { gridFocused = it.hasFocus }
                        .then(if (!wide) Modifier.focusRestorer { if (restoreId != null && targetAttached[0]) targetFocus else FocusRequester.Default }
                        else Modifier.onPreviewKeyEvent { e ->
                            val up = e.key == Key.DirectionUp
                            if (movingId != null || e.type != KeyEventType.KeyDown || (!up && e.key != Key.DirectionDown)) false
                            else stepRow(if (up) GridKey.Up else GridKey.Down)
                        }.focusProperties {
                            // Down from the categories: the card you were on, else the first one.
                            onEnter = {
                                if (requestedFocusDirection == FocusDirection.Down)
                                    (cardFocus[focusedId] ?: shown.firstOrNull()?.let { cardFocus[it.id] })?.requestFocus()
                            }
                        }).focusGroup(),
                    // On a phone the list's own edge is 6 dp out; the cards line up with the words above them.
                    contentPadding = if (wide) PaddingValues(bottom = 24.dp) else PaddingValues(start = 4.dp, end = 4.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    gridItemsIndexed(shown, key = { _, ch -> ch.id }, contentType = { _, _ -> "card" }) { i, ch ->
                        // The show's picture comes from Jio's guide: one small request per card, once the list rests.
                        LaunchedEffect(ch.id, epgMode) { if (epgMode) { delay(200); viewModel.fetchNativeEpgIfMissing(ch.id) } }
                        val nowProg by remember(ch.id, now) { androidx.compose.runtime.derivedStateOf { epgData[ch.id]?.firstOrNull { it.startMs <= now && now < it.stopMs } } }
                        if (ch.id == focusTargetId) TrackAttached(targetAttached)
                        val own = remember(ch.id) { FocusRequester() }
                        androidx.compose.runtime.DisposableEffect(ch.id) {
                            cardFocus[ch.id] = own
                            onDispose { if (cardFocus[ch.id] === own) cardFocus.remove(ch.id) }
                        }
                        StageCard(
                            channel = ch, art = nowProg?.posterUrl,
                            isFavorite = !isFavoritesGroup && favoriteChannels.contains(ch.id),
                            isMoving = ch.id == movingId,
                            number = if (isFavoritesGroup) i + 1 else ch.shownNo,
                            onClick = { play(ch) },
                            onLongClick = { if (movingId == null) menuChannel = ch },
                            modifier = Modifier.focusRequester(own)
                                .then(if (ch.id == focusTargetId) Modifier.focusRequester(targetFocus) else Modifier)
                                .onFocusChanged { if (it.isFocused) { onCardFocus(i); focusedId = ch.id; restoreId = null; viewModel.prefetchSoon(ch.id) } }
                                .then(if (movingId != null) Modifier.animateItem() else Modifier),
                        )
                    }
                }
            }
            else -> LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().onFocusChanged { gridFocused = it.hasFocus }.focusRestorer { if (restoreId != null && targetAttached[0]) targetFocus else FocusRequester.Default }.focusGroup(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                contentPadding = PaddingValues(vertical = 4.dp),
            ) {
                itemsIndexed(shown, key = { _, ch -> ch.id }, contentType = { _, _ -> "row" }) { i, ch ->
                    LaunchedEffect(ch.id, epgMode) { if (epgMode) { delay(200); viewModel.fetchNativeEpgIfMissing(ch.id) } }
                    val nowProg by remember(ch.id, now) { androidx.compose.runtime.derivedStateOf { epgData[ch.id]?.firstOrNull { it.startMs <= now && now < it.stopMs } } }
                    if (ch.id == focusTargetId) TrackAttached(targetAttached)
                    if (listHome) {
                        val own = remember(ch.id) { FocusRequester() }
                        androidx.compose.runtime.DisposableEffect(ch.id) {
                            cardFocus[ch.id] = own
                            onDispose { if (cardFocus[ch.id] === own) cardFocus.remove(ch.id) }
                        }
                        com.fenyx.jtv.ui.stage.StageListRow(
                            channel = ch, program = nowProg, now = now,
                            isFavorite = !isFavoritesGroup && favoriteChannels.contains(ch.id),
                            isMoving = ch.id == movingId,
                            number = if (isFavoritesGroup) i + 1 else ch.shownNo,
                            // A phone held sideways: the show under the name, or names are cut short.
                            narrow = !Jtv.isTv && screen.screenWidthDp < 840,
                            onClick = { play(ch) },
                            onLongClick = { if (movingId == null) menuChannel = ch },
                            modifier = Modifier.focusRequester(own)
                                .then(if (ch.id == focusTargetId) Modifier.focusRequester(targetFocus) else Modifier)
                                .onFocusChanged { if (it.isFocused) { onCardFocus(i); focusedId = ch.id; restoreId = null; viewModel.prefetchSoon(ch.id) } }
                                .then(if (movingId != null) Modifier.animateItem() else Modifier),
                        )
                    } else StageRow(
                        channel = ch, program = nowProg, now = now,
                        isFavorite = !isFavoritesGroup && favoriteChannels.contains(ch.id),
                        isMoving = ch.id == movingId,
                        number = if (isFavoritesGroup) i + 1 else ch.shownNo,
                        onClick = { play(ch) },
                        onLongClick = { if (movingId == null) menuChannel = ch },
                        modifier = Modifier
                            .then(if (ch.id == focusTargetId) Modifier.focusRequester(targetFocus) else Modifier)
                            .onFocusChanged { if (it.isFocused) { focusedId = ch.id; restoreId = null; viewModel.prefetchSoon(ch.id) } }
                            .then(if (movingId != null) Modifier.animateItem() else Modifier),
                    )
                }
            }
        }
    }


    val tabs = remember(categories, simple) {
        categories.filter { !simple || it.key == MainViewModel.GROUP_FAVORITES || it.key == MainViewModel.GROUP_ALL }
            .map { com.fenyx.jtv.ui.stage.StageTab(it.key, it.label) }
    }
    val tabRow: @Composable (Modifier, PaddingValues) -> Unit = { m, pad ->
        StageTabs(
            tabs, group, { viewModel.setSelectedGroup(it) }, selectOnFocus = Jtv.isTv && movingId == null, m, pad,
            sources = sources, source = source, onSource = selectSource,
        )
    }
    // Touch has no focus: the picture is about the channel watched last, if it is in this list.
    // Read by the picture and the text beside it only: guide data arrives several times a second while the list
    // moves, and reading it here redrew the whole page each time.
    val tv = Jtv.isTv
    val featured = remember(shown, lastChannelId, isFavoritesGroup, now, tv) {
        androidx.compose.runtime.derivedStateOf(androidx.compose.runtime.structuralEqualityPolicy()) {
            val want = if (tv) focusedId else lastChannelId
            val i = shown.indexOfFirst { it.id == want }.coerceAtLeast(0)
            shown.getOrNull(i)?.let { ch -> Featured(ch, if (isFavoritesGroup) i + 1 else ch.shownNo, epgData[ch.id]?.let { nowNext(it, now) }) }
        }
    }
    LaunchedEffect(featured) {
        androidx.compose.runtime.snapshotFlow { featured.value?.channel?.id }.collectLatest { id -> if (id != null) { delay(100); viewModel.fetchNativeEpgIfMissing(id) } }
    }
    // Only a long list folds the picture away: a short one would fit again, scroll back and flicker.
    val scrolled by remember { androidx.compose.runtime.derivedStateOf { (if (grid) gridState.firstVisibleItemIndex else listState.firstVisibleItemIndex) > 0 } }
    val folded = scrolled && shown.size > 20

    CompositionLocalProvider(LocalNow provides now) {
        Box(modifier.fillMaxSize().background(c.bg).then(keys)) {
            val goTo: (PhoneTab) -> Unit = { t ->
                when (t) { PhoneTab.Guide -> onGuideClick(); PhoneTab.Ott -> onOttClick(); PhoneTab.Search -> onSearchClick(); PhoneTab.Settings -> onSettingsClick(); else -> {} }
            }
            // JioTV off and no playlist channels: how to add one (or turn JioTV back on).
            if (gridPref != null && !jioOn && displayChannels.isEmpty() && !isLoading) NoSources(
                goTo, onAdd = { addSource = 1 }, onWeb = { addSource = 2 },
                onJio = { scope.launch { settingsManager.setSetupMode(null); settingsManager.setJioEnabled(true) } },
            ) else if (wide) {
                val movingIndex = movingId?.let { id -> shown.indexOfFirst { it.id == id } } ?: -1
                val moving = if (movingIndex >= 0) stringResource(R.string.home_moving, shown[movingIndex].name, movingIndex + 1, shown.size) else null
                val hints = if (movingId != null) listOf(
                    stringResource(R.string.nav_key_ok) to stringResource(R.string.nav_hint_save),
                    stringResource(R.string.nav_key_back) to stringResource(R.string.nav_hint_cancel),
                ) else listOf(stringResource(R.string.nav_key_hold_ok) to stringResource(R.string.nav_hint_options))
                if (listHome) com.fenyx.jtv.ui.stage.StageListHome(tabRow, moving, hints, goTo) { m -> Box(m) { listContent() } }
                else StageHome(
                    featured = featured,
                    expanded = screen.screenHeightDp >= 480 && (isLoading || shown.isNotEmpty()) && movingId == null && !(if (Jtv.isTv) inGrid else folded),
                    animate = !lowRam,
                    tabs = tabRow,
                    moving = moving,
                    hints = hints,
                    onTab = goTo,
                    grid = { m -> Box(m) { NoFocusScroll { listContent() } } },
                )
            } else {
                StagePhone(
                    featured = featured, canFold = shown.size > 20, forceFold = movingId != null, tabs = tabRow,
                    onWatch = { featured.value?.channel?.let(::play) },
                    list = { m -> Box(m) { listContent() } },
                )
            }
            if (digits.isNotEmpty()) {
                com.fenyx.jtv.theme.JtvDarkOnly {
                    com.fenyx.jtv.ui.player.NumberEntry(
                        digits, displayChannels.firstOrNull { it.shownNo == digits.toIntOrNull() }, null,
                        Modifier.align(Alignment.TopEnd).padding(top = 27.dp, end = 48.dp),
                    )
                }
            }
        }
    }
}

/** TV, large tablet or a phone held sideways: the wide Live TV page. */
@Composable
internal fun isWideHome(): Boolean {
    val screen = androidx.compose.ui.platform.LocalConfiguration.current
    val rail = Jtv.form == FormFactor.Tablet || Jtv.isPhoneLandscape
    return Jtv.isTv || screen.screenWidthDp - (if (rail) TabletRailWidth.value.toInt() else 0) >= 840 ||
        // A screen this low (phone held sideways) has no room for a picture above the list.
        (rail && screen.screenHeightDp < 480)
}

/** Marks that the composable it sits in is on screen (see targetAttached in MainScreen). */
@Composable
private fun TrackAttached(flag: BooleanArray) {
    DisposableEffect(Unit) { flag[0] = true; onDispose { flag[0] = false } }
}

/** Live TV with nothing to show yet: what to do about it on the left, the ways on the right (as at first start). */
@Composable
private fun NoSources(onTab: (PhoneTab) -> Unit, onAdd: () -> Unit, onWeb: () -> Unit, onJio: () -> Unit) {
    val first = remember { FocusRequester() }
    FocusOnShow(first)
    StagePage(Modifier, PhoneTab.Live, onTab, stringResource(R.string.nav_live_tv)) {
        val intro: @Composable (Modifier) -> Unit = { StageIntro(stringResource(R.string.home_no_sources_title), stringResource(R.string.home_no_sources_desc), it) }
        val ways: @Composable (Modifier) -> Unit = { m ->
            Column(m) {
                StageLine(stringResource(R.string.playlist_add), onAdd, Modifier.focusRequester(first), hint = stringResource(R.string.playlist_add_desc))
                StageLine(stringResource(R.string.playlist_web), onWeb, hint = stringResource(R.string.playlist_web_desc))
                StageLine(stringResource(R.string.home_turn_on_jiotv), onJio)
            }
        }
        if (isWideForm) Row(Modifier.fillMaxWidth()) {
            intro(Modifier.width(SideColumn - 40.dp).padding(top = 6.dp))
            Spacer(Modifier.width(40.dp))
            ways(Modifier.weight(1f).hang())
        } else {
            intro(Modifier.padding(bottom = 16.dp))
            ways(Modifier.fillMaxWidth().hang())
        }
    }
}

@Composable
private fun CenterMessage(content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) { content() }
    }
}
