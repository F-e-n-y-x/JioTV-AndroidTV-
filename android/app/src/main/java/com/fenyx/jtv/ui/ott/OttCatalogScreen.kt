package com.fenyx.jtv.ui.ott

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import com.fenyx.jtv.R
import com.fenyx.jtv.data.OttCatalogItem
import com.fenyx.jtv.data.OttEntitlementStatus
import com.fenyx.jtv.data.OttFilterGroup
import com.fenyx.jtv.data.OttProvider
import com.fenyx.jtv.data.OttRepository
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.components.JtvClickable
import com.fenyx.jtv.ui.components.rememberMinuteClock
import com.fenyx.jtv.ui.components.textStyle
import com.fenyx.jtv.ui.main.PhoneTab
import com.fenyx.jtv.ui.main.TvTabs
import com.fenyx.jtv.ui.stage.NoFocusScroll
import com.fenyx.jtv.ui.stage.PlateColor
import com.fenyx.jtv.ui.stage.RingRoom
import com.fenyx.jtv.ui.stage.StageArt
import com.fenyx.jtv.ui.stage.StageClock
import com.fenyx.jtv.ui.stage.StageHeading
import com.fenyx.jtv.ui.stage.StageLine
import com.fenyx.jtv.ui.stage.StagePanel
import com.fenyx.jtv.ui.stage.StagePhoneFrame
import com.fenyx.jtv.ui.stage.StageShape
import com.fenyx.jtv.ui.stage.StageTitle
import com.fenyx.jtv.ui.stage.TabInset
import com.fenyx.jtv.ui.stage.WordTab
import com.fenyx.jtv.ui.stage.cardRequest
import com.fenyx.jtv.ui.stage.fadeLastWord
import com.fenyx.jtv.ui.stage.isWideForm
import com.fenyx.jtv.ui.stage.pageGutter
import com.fenyx.jtv.ui.stage.stageGround
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

// OTT, built like Live TV: one video's picture on top (TV: the one under focus), a line of words (services,
// categories, filters), then rows of 16:9 pictures.

private enum class OttZone { Tabs, Words, Content }

/** The picture to show: the wide one. Some services' tall pictures are only the wide one padded with blur. */
private val OttCatalogItem.art: String? get() = landscapeImageUrl?.takeIf { it.isNotBlank() } ?: imageUrl?.takeIf { it.isNotBlank() }

/** "2026, U/A 13+, 12 min": only what is known. */
private val OttCatalogItem.facts: String
    get() = listOfNotNull(releaseYear, contentRating, durationText).filter { it.isNotBlank() }.joinToString(", ")

@Composable
fun OttCatalogScreen(
    onTab: (PhoneTab) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onPlayItem: (OttCatalogItem) -> Unit = {},
    ottViewModel: OttViewModel = viewModel(),
) {
    val state by ottViewModel.state.collectAsState()
    val isAvailable by ottViewModel.isAvailable.collectAsState()
    val tv = Jtv.isTv
    val wide = isWideForm
    val scope = rememberCoroutineScope()

    var filterPanel by remember { mutableStateOf<OttFilterGroup?>(null) }
    var zone by remember { mutableStateOf(OttZone.Tabs) }
    val tabFocus = remember { FocusRequester() }
    val wordFocus = remember { FocusRequester() }
    val firstFocus = remember { FocusRequester() }
    val restoreFocus = remember { FocusRequester() }
    // The same video can stand in two rows: Back returns to the row it was opened from.
    var focusedSection by rememberSaveable { mutableStateOf<String?>(null) }
    var focusedItem by remember { mutableStateOf<OttCatalogItem?>(null) }

    val viewAll = state.viewAllSection
    // A row with nothing in it is left out.
    val sections = remember(state.sections) { state.sections.filter { it.status != OttSectionStatus.EMPTY } }
    val contextKey = Pair(state.selectedProvider?.contentProviderId, state.selectedCategory?.key)
    val listState = rememberSaveable(contextKey, saver = LazyListState.Saver) { LazyListState(state.scrollIndex, state.scrollOffset) }
    val gridState = rememberSaveable(contextKey, viewAll?.id, saver = LazyGridState.Saver) { LazyGridState() }
    val loading = (state.isLoadingProviders && state.providers.isEmpty()) || state.isLoadingCatalog
    // One group only (FanCode: Sport): its videos fill the page instead of a single row over nothing.
    val single = if (viewAll == null && !state.hasMoreSections) sections.singleOrNull()?.takeIf { it.status == OttSectionStatus.LOADED } else null
    val showGrid = viewAll != null || state.sections.isEmpty() || single != null
    val gridItems = single?.items ?: state.items

    // Where the rows stood, for coming back to this tab. Kept when a scroll ends, not on every frame of it.
    LaunchedEffect(listState, showGrid) {
        if (showGrid) return@LaunchedEffect
        snapshotFlow { listState.isScrollInProgress }.distinctUntilChanged().collect { moving ->
            if (!moving) ottViewModel.updateScrollPosition(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        }
    }
    DisposableEffect(Unit) {
        OttRepository.logUiEvent("stage=ott_screen_enter")
        onDispose { OttRepository.logUiEvent("stage=ott_screen_exit") }
    }
    LaunchedEffect(isAvailable) { if (isAvailable) ottViewModel.loadProvidersIfNeeded() }

    // Rows load as they come near: up to the one after the last on screen.
    LaunchedEffect(listState, state.sections) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.key }.distinctUntilChanged().collect { last ->
            val at = state.sections.indexOfFirst { it.id == last }
            if (at < 0) return@collect
            state.sections.take(at + 2).firstOrNull { it.status == OttSectionStatus.NOT_LOADED }?.let { ottViewModel.ensureSectionLoaded(it.id) }
        }
    }
    LaunchedEffect(gridState, state.items.size, state.hasMore, state.isLoadingMore, viewAll, single != null) {
        if (single != null) return@LaunchedEffect
        snapshotFlow {
            val layout = gridState.layoutInfo
            val last = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
            layout.totalItemsCount > 0 && last >= layout.totalItemsCount - 6
        }.distinctUntilChanged().collect { nearEnd ->
            if (nearEnd && state.hasMore && !state.isLoadingMore && !state.isLoadingCatalog) ottViewModel.loadNextPage()
        }
    }

    // TV: the section's word first, then the videos as soon as they are there, unless a key was pressed meanwhile.
    var touched by remember { mutableStateOf(false) }
    val hasCards = if (showGrid) gridItems.isNotEmpty() else sections.firstOrNull()?.items?.isNotEmpty() == true
    suspend fun focusContent() {
        withFrameNanos { }
        // Only what is on screen can take the focus: go to the video's row first.
        val key = state.lastFocusedItemKey
        val at = if (showGrid) gridItems.indexOfFirst { OttController.itemKey(it) == key } else sections.indexOfFirst { it.id == focusedSection }
        if (at >= 0) {
            if (showGrid) gridState.scrollToItem(at) else listState.scrollToItem(at)
            repeat(3) {
                withFrameNanos { }
                if (runCatching { restoreFocus.requestFocus(FocusDirection.Enter) }.getOrDefault(false)) return
            }
        }
        runCatching { firstFocus.requestFocus() }
    }
    if (tv) {
        LaunchedEffect(Unit) { if (state.selectedItem == null && !hasCards) { withFrameNanos { }; runCatching { tabFocus.requestFocus() } } }
        LaunchedEffect(hasCards) { if (hasCards && !touched && state.selectedItem == null) focusContent() }
    }
    // Back from the details or from "View all": to the video it was left on.
    var wasAway by remember { mutableStateOf(false) }
    LaunchedEffect(state.selectedItem, viewAll) {
        val away = state.selectedItem != null
        if (tv && (wasAway || viewAll != null) && !away) focusContent()
        wasAway = away || viewAll != null
    }

    BackHandler {
        when {
            filterPanel != null -> filterPanel = null
            state.selectedItem != null -> ottViewModel.closeDetails()
            viewAll != null -> ottViewModel.closeViewAll()
            tv && zone == OttZone.Content && runCatching { wordFocus.requestFocus(FocusDirection.Enter) }.getOrDefault(false) -> {}
            tv && zone != OttZone.Tabs && runCatching { tabFocus.requestFocus(FocusDirection.Enter) }.getOrDefault(false) -> {}
            else -> onBack()
        }
    }

    val open: (OttCatalogItem) -> Unit = { ottViewModel.openDetails(it) }
    // What the big picture is about: the focused video on a TV, else the first one of the page.
    val shownItem = if (viewAll != null || loading) null
        else focusedItem?.takeIf { f -> tv && (sections.any { s -> f in s.items } || (showGrid && f in gridItems)) }
            ?: if (showGrid) gridItems.firstOrNull() else sections.firstOrNull { it.items.isNotEmpty() }?.items?.first()
    // Running along a row must not load every picture on the way.
    var featured by remember { mutableStateOf(shownItem) }
    LaunchedEffect(shownItem) { if (featured != null && shownItem != null) delay(120); featured = shownItem }

    val words: @Composable (Modifier, PaddingValues) -> Unit = { m, pad ->
        OttWords(state, wordFocus, m.onFocusChanged { if (it.hasFocus) zone = OttZone.Words }, pad,
            onProvider = { ottViewModel.selectProvider(it) }, onCategory = { ottViewModel.selectCategory(it) }, onFilter = { filterPanel = it })
    }
    val content: @Composable (Modifier) -> Unit = { m ->
        Box(m.onFocusChanged { if (it.hasFocus) zone = OttZone.Content }) {
            val err = state.error
            when {
                loading -> LoadingRows(stringResource(if (state.providers.isEmpty()) R.string.ott_loading_providers else R.string.ott_loading_catalogue))
                err != null && state.sections.isEmpty() && state.items.isEmpty() -> formatOttError(err).let { (t, s) -> OttMessage(t, s, firstFocus) { ottViewModel.retry() } }
                state.providers.isEmpty() -> OttMessage(stringResource(R.string.ott_no_providers_title), stringResource(R.string.ott_no_providers_subtitle), firstFocus) { ottViewModel.retry() }
                sections.isEmpty() && state.items.isEmpty() -> OttMessage(
                    if (state.unsupportedCount > 0) pluralStringResource(R.plurals.ott_no_supported_items, state.unsupportedCount, state.unsupportedCount) else stringResource(R.string.ott_no_items_title),
                    stringResource(R.string.ott_no_items_subtitle), firstFocus,
                ) { ottViewModel.retry() }
                // A phone shows the first one big already.
                showGrid -> OttGrid(if (!wide && viewAll == null) gridItems.drop(1) else gridItems, state.isLoadingMore, state.lastFocusedItemKey, single?.takeIf { it.hasMore }?.let { sec -> { ottViewModel.openViewAll(sec) } }, gridState, firstFocus, restoreFocus, onFocused = { i, it ->
                    focusedItem = it; ottViewModel.markFocusedItem(it)
                    // A whole row at a time, so none is cut through under the picture.
                    val seen = gridState.layoutInfo.visibleItemsInfo
                    val top = seen.firstOrNull { v -> v.index == gridState.firstVisibleItemIndex }?.row
                    if (tv && seen.firstOrNull { v -> v.index == i }?.row.let { row -> row == null || row != top || gridState.firstVisibleItemScrollOffset > 0 })
                        scope.launch { gridState.animateScrollToItem(i) }
                }, onOpen = open)
                else -> OttRows(
                    sections, listState, state.lastFocusedItemKey, focusedSection, firstFocus, restoreFocus,
                    onFocused = { i, s, item ->
                        focusedItem = item; focusedSection = s.id
                        ottViewModel.markFocusedItem(item)
                        // The row under focus stands right below the words, its title included.
                        if (tv && listState.firstVisibleItemIndex != i) scope.launch { listState.animateScrollToItem(i) }
                    },
                    onOpen = { s, item -> focusedSection = s.id; open(item) },
                    onAll = { ottViewModel.openViewAll(it) },
                    onRetry = { ottViewModel.retrySection(it.id) },
                )
            }
        }
    }

    Box(modifier.fillMaxSize().stageGround().onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown) touched = true; false }) {
        val item = state.selectedItem
        when {
            item != null -> OttDetails(
                item, state.selectedProvider,
                more = if (wide) emptyList() else (viewAll?.let { state.items } ?: sections.firstOrNull { it.id == focusedSection }?.items ?: gridItems).filter { it != item }.take(8), onOpen = open,
                onWatch = { onPlayItem(item) }, onBack = { ottViewModel.closeDetails() })
            viewAll != null && !tv -> Column(Modifier.fillMaxSize().then(if (wide) Modifier else Modifier.statusBarsPadding())) {
                Box(Modifier.padding(horizontal = pageGutter)) { StageTitle(viewAll.title.calm()) { ottViewModel.closeViewAll() } }
                content(Modifier.weight(1f).fillMaxWidth())
            }
            wide -> OttWide(
                featured, state.selectedProvider?.name, title = viewAll?.title?.calm(), infoHeight = (if (tv) 206.dp else 250.dp) + if (state.hasWords) 0.dp else 34.dp,
                tabs = { if (tv) TvTabs(PhoneTab.Ott, onTab, Modifier.onFocusChanged { if (it.hasFocus) zone = OttZone.Tabs }, selectedFocusRequester = tabFocus) },
                words = words, content = content,
            )
            else -> StagePhoneFrame(
                hasFeatured = featured != null, textHeight = 92.dp, canFold = sections.size > 2 || (showGrid && gridItems.size > 8), forceFold = false, tabs = words,
                onPicture = { featured?.let(open) },
                picture = { h -> featured?.let { PhoneFeatured(it, state.selectedProvider?.name, h) { onPlayItem(it) } } },
                list = content,
            )
        }
    }

    filterPanel?.let { group ->
        FilterPanel(group, state.selectedFilters[group.filterName], onDismiss = { filterPanel = null }) { key ->
            filterPanel = null
            ottViewModel.selectFilter(group.filterName, key)
        }
    }
}

// ───────────────────────── Page ─────────────────────────

/** TV, tablet and a phone held sideways (too low for the big picture: words and rows only). */
@Composable
private fun OttWide(
    featured: OttCatalogItem?, provider: String?, title: String?, infoHeight: Dp,
    tabs: @Composable () -> Unit,
    words: @Composable (Modifier, PaddingValues) -> Unit,
    content: @Composable (Modifier) -> Unit,
) {
    val c = Jtv.colors
    val tv = Jtv.isTv
    val side = pageGutter
    val big = LocalConfiguration.current.screenHeightDp >= 480
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (big && featured != null) {
            val w = min(maxWidth * 0.634f, 760.dp)
            StageArt(featured.art, null, Modifier.align(Alignment.TopEnd).size(w, w * 9f / 16f))
        }
        Column(Modifier.fillMaxSize().padding(top = if (tv) 27.dp else if (big) 16.dp else 8.dp)) {
            if (big) {
                Row(Modifier.fillMaxWidth().padding(horizontal = side), verticalAlignment = Alignment.CenterVertically) {
                    tabs()
                    Spacer(Modifier.weight(1f))
                    StageClock(rememberMinuteClock(), onArt = featured?.art != null)
                }
                Spacer(Modifier.height(12.dp))
                if (title == null) Box(Modifier.fillMaxWidth().height(infoHeight).padding(horizontal = side)) {
                    if (featured != null) OttInfo(featured, provider, Modifier.width(if (tv) 290.dp else 300.dp))
                }
            }
            if (title != null) Text(title, style = textStyle(24.sp, FontWeight.Bold), color = c.tx, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = side, vertical = 6.dp))
            else words(Modifier.fillMaxWidth(), PaddingValues(start = side - TabInset, end = side))
            Spacer(Modifier.height(4.dp))
            content(Modifier.weight(1f).fillMaxWidth())
        }
    }
}

/** Service, title, facts and what it is about, beside the picture. */
@Composable
private fun OttInfo(item: OttCatalogItem, provider: String?, modifier: Modifier) {
    val c = Jtv.colors
    Column(modifier) {
        if (!provider.isNullOrBlank()) {
            Text(provider, style = textStyle(15.sp, FontWeight.SemiBold), color = c.tx.copy(alpha = 0.76f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(6.dp))
        }
        Text(item.title, style = textStyle(26.sp, FontWeight.Bold).copy(lineHeight = 30.sp, letterSpacing = (-0.4).sp), color = c.tx, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (item.facts.isNotEmpty()) Text(item.facts, style = textStyle(14.sp, FontWeight.Medium), color = c.tx, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp))
        val about = item.description?.takeIf { it.isNotBlank() && it != item.title } ?: item.subtitle?.takeIf { it.isNotBlank() && it != item.title }
        if (about != null) Text(about, style = textStyle(14.sp), color = c.tx.copy(alpha = 0.76f), maxLines = 3, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp).weight(1f, fill = false))
    }
}

@Composable
private fun PhoneFeatured(item: OttCatalogItem, provider: String?, artHeight: Dp, onWatch: () -> Unit) {
    val c = Jtv.colors
    StageArt(item.art, null, Modifier.fillMaxWidth().height(artHeight), fullWidth = true)
    Row(Modifier.offset(y = artHeight + 2.dp).fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(item.title, style = textStyle(20.sp, FontWeight.Bold).copy(lineHeight = 24.sp), color = c.tx, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(listOf(provider.orEmpty(), item.facts).filter { it.isNotBlank() }.joinToString(", "), style = textStyle(15.sp), color = c.tx.copy(alpha = 0.8f),
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
        }
        if (item.isDirectlyPlayable) RoundButton(stringResource(R.string.ott_watch_now), onWatch, icon = Icons.Default.PlayArrow, main = true)
    }
}

/** Is there anything to choose in [OttWords]? One service, one category beside "All" or a filter with one value is no choice. */
private val OttUiState.hasWords get() = providers.size > 1 || categoryTabs.count { it.key != null } > 1 || filters.any { it.values.size > 1 }

/** Services (outlined, when there is a choice), categories, then filters: one line, like Live TV's. */
@Composable
private fun OttWords(
    state: OttUiState, selectedFocus: FocusRequester, modifier: Modifier, contentPadding: PaddingValues,
    onProvider: (OttProvider) -> Unit, onCategory: (OttCategoryTab) -> Unit, onFilter: (OttFilterGroup) -> Unit,
) {
    val providers = remember(state.providers) {
        state.providers.sortedByDescending { it.entitlementStatus == OttEntitlementStatus.CONFIRMED_ACTIVE || it.entitlementStatus == OttEntitlementStatus.ACCOUNT_PLAN_DETECTED }
    }
    val showProviders = providers.size > 1
    val categories = remember(state.categoryTabs) { if (state.categoryTabs.count { it.key != null } < 2) emptyList() else state.categoryTabs.sortedBy { it.key != null } }
    val filters = remember(state.filters) { state.filters.filter { it.values.size > 1 } }
    if (!state.hasWords) return
    val all = stringResource(R.string.ott_filter_all)
    val row = rememberLazyListState()
    val current = when {
        categories.isNotEmpty() -> (if (showProviders) providers.size else 0) + categories.indexOfFirst { it.key == state.selectedCategory?.key }.coerceAtLeast(0)
        showProviders -> providers.indexOfFirst { it.isSame(state.selectedProvider) }.coerceAtLeast(0)
        else -> 0
    }
    LazyRow(
        modifier.fadeLastWord()
            .focusProperties { onEnter = { if (requestedFocusDirection == FocusDirection.Up || requestedFocusDirection == FocusDirection.Down) runCatching { selectedFocus.requestFocus() } } }
            .focusGroup(),
        state = row, contentPadding = contentPadding, horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showProviders) itemsIndexed(providers, key = { _, p -> "p:${p.entitlementId}:${p.contentProviderId}" }) { i, p ->
            // Only what doesn't simply work gets a note.
            val note = if (p.isResolved) null else stringResource(if (p.isBrowsable) R.string.ott_provider_multiple else R.string.ott_provider_unavailable)
            WordTab(if (note == null) p.name else "${p.name}, $note", p.isSame(state.selectedProvider), { onProvider(p) },
                Modifier.padding(end = 4.dp).then(if (i == current) Modifier.focusRequester(selectedFocus) else Modifier), outlined = true)
        }
        val before = if (showProviders) providers.size else 0
        itemsIndexed(categories, key = { _, t -> "c:${t.filterName}:${t.key}" }) { i, t ->
            WordTab(if (t.key == null) stringResource(R.string.ott_all_content) else t.label, t.key == state.selectedCategory?.key, { onCategory(t) },
                if (before + i == current) Modifier.focusRequester(selectedFocus) else Modifier)
        }
        itemsIndexed(filters, key = { _, f -> "f:${f.filterName}" }) { i, f ->
            val picked = f.values.firstOrNull { it.key == state.selectedFilters[f.filterName] }?.label
            WordTab(stringResource(R.string.ott_filter_chip, f.label, picked ?: all), picked != null, { onFilter(f) },
                Modifier.padding(start = 4.dp).then(if (before + categories.size + i == current) Modifier.focusRequester(selectedFocus) else Modifier), outlined = true)
        }
    }
}

/** Services shout some names ("SPORT"); short ones may be initials (UFC). */
private fun String.calm() = if (length > 4 && this == uppercase()) lowercase().replaceFirstChar { it.uppercase() } else this

private val OttFilterGroup.label get() = filterName.replaceFirstChar { it.uppercase() }

private fun OttProvider.isSame(other: OttProvider?): Boolean {
    if (other == null) return false
    val a = contentProviderId?.takeIf { it.isNotBlank() }
    val b = other.contentProviderId?.takeIf { it.isNotBlank() }
    return if (a != null && b != null) a == b else entitlementId == other.entitlementId
}

// ───────────────────────── Rows and grid ─────────────────────────

private val cardWidth: Dp @Composable get() = if (Jtv.isTv) 180.dp else if (isWideForm) 212.dp else 224.dp

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun OttRows(
    sections: List<OttSection>, listState: LazyListState, lastKey: String?, lastSection: String?,
    firstFocus: FocusRequester, restoreFocus: FocusRequester,
    onFocused: (Int, OttSection, OttCatalogItem) -> Unit, onOpen: (OttSection, OttCatalogItem) -> Unit,
    onAll: (OttSection) -> Unit, onRetry: (OttSection) -> Unit,
) {
    // Up and down are scrolled by the page (a whole row at a time); along a row the usual way.
    val along = LocalBringIntoViewSpec.current
    val list: @Composable () -> Unit = {
        LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = if (Jtv.isTv) 27.dp else 16.dp), verticalArrangement = Arrangement.spacedBy(if (Jtv.isTv) 4.dp else 10.dp)) {
            itemsIndexed(sections, key = { _, s -> s.id }, contentType = { _, _ -> "row" }) { i, s ->
                CompositionLocalProvider(LocalBringIntoViewSpec provides along) {
                    OttRow(
                        s, lastKey.takeIf { s.id == lastSection }, if (i == 0) firstFocus else null, restoreFocus,
                        onFocused = { onFocused(i, s, it) }, onOpen = { onOpen(s, it) }, onAll = { onAll(s) }, onRetry = { onRetry(s) },
                    )
                }
            }
        }
    }
    StillOnTv(list)
}

/** On a TV the page scrolls itself, a row at a time. */
@Composable
private fun StillOnTv(content: @Composable () -> Unit) = if (Jtv.isTv) NoFocusScroll(content) else content()

@Composable
private fun OttRow(
    section: OttSection, lastKey: String?, firstFocus: FocusRequester?, restoreFocus: FocusRequester,
    onFocused: (OttCatalogItem) -> Unit, onOpen: (OttCatalogItem) -> Unit, onAll: () -> Unit, onRetry: () -> Unit,
) {
    val c = Jtv.colors
    val side = pageGutter
    val tv = Jtv.isTv
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().heightIn(min = if (tv) 28.dp else 44.dp).padding(start = side, end = side - TabInset), verticalAlignment = Alignment.CenterVertically) {
            Text(section.title.calm(), style = textStyle(17.sp, FontWeight.Bold), color = c.tx, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            // On a TV this stands at the end of the row, where the remote gets to it.
            if (!tv && section.hasMore) WordTab(stringResource(R.string.ott_view_all), false, onAll, size = 15.sp)
        }
        when (section.status) {
            OttSectionStatus.ERROR -> Row(Modifier.padding(horizontal = side), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.ott_section_error, section.title), style = textStyle(15.sp), color = c.t2)
                Spacer(Modifier.width(8.dp))
                WordTab(stringResource(R.string.ott_retry), false, onRetry, outlined = true)
            }
            OttSectionStatus.LOADED -> {
                // Returning to a video far along the row: it has to be on screen before it can take the focus.
                val at = section.items.indexOfFirst { OttController.itemKey(it) == lastKey }
                LazyRow(state = rememberLazyListState((at - 1).coerceAtLeast(0)), contentPadding = PaddingValues(horizontal = side - RingRoom)) {
                    itemsIndexed(section.items, key = { _, it -> OttController.itemKey(it) }, contentType = { _, _ -> "card" }) { i, item ->
                        OttCard(
                            item,
                            Modifier.width(cardWidth)
                                .then(if (i == 0 && firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier)
                                .then(if (i == at) Modifier.focusRequester(restoreFocus) else Modifier),
                            { onFocused(item) }, { onOpen(item) },
                        )
                    }
                    if (tv && section.hasMore) item(key = "all") {
                        Box(Modifier.padding(RingRoom).height((cardWidth - RingRoom * 2) * 9f / 16f), contentAlignment = Alignment.Center) {
                            WordTab(stringResource(R.string.ott_view_all), false, onAll, outlined = true)
                        }
                    }
                }
            }
            else -> SkeletonRow()
        }
    }
}

@Composable
private fun OttGrid(
    videos: List<OttCatalogItem>, loadingMore: Boolean, lastKey: String?,
    /** Opens the rest of a group shown in part. */
    onAll: (() -> Unit)?,
    gridState: LazyGridState, firstFocus: FocusRequester, restoreFocus: FocusRequester,
    onFocused: (Int, OttCatalogItem) -> Unit, onOpen: (OttCatalogItem) -> Unit,
) = StillOnTv {
    LazyVerticalGrid(
        GridCells.Adaptive(if (isWideForm) 180.dp else 160.dp), Modifier.fillMaxSize(), gridState,
        contentPadding = PaddingValues(start = pageGutter - RingRoom, end = pageGutter - RingRoom, bottom = 27.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        val firstKey = videos.firstOrNull()?.let { OttController.itemKey(it) }
        itemsIndexed(videos, key = { _, it -> OttController.itemKey(it) }, contentType = { _, _ -> "card" }) { i, item ->
            val key = OttController.itemKey(item)
            OttCard(
                item,
                Modifier.fillMaxWidth()
                    .then(if (key == firstKey) Modifier.focusRequester(firstFocus) else Modifier)
                    .then(if (key == lastKey) Modifier.focusRequester(restoreFocus) else Modifier),
                { onFocused(i, item) }, { onOpen(item) },
            )
        }
        if (onAll != null) item(key = "all", span = { GridItemSpan(maxLineSpan) }) {
            Box(Modifier.padding(horizontal = RingRoom, vertical = 8.dp)) { RoundButton(stringResource(R.string.ott_view_all), onAll) }
        }
        if (loadingMore) item(span = { GridItemSpan(maxLineSpan) }) {
            Box(Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(Modifier.size(26.dp), color = Jtv.colors.tx, strokeWidth = 2.dp)
            }
        }
    }
}

/** A video: its picture, title and length. Focus = a white ring, as on channels. */
@Composable
private fun OttCard(item: OttCatalogItem, modifier: Modifier, onFocused: () -> Unit, onClick: () -> Unit) {
    val c = Jtv.colors
    val ctx = LocalContext.current
    JtvClickable(onClick, modifier.onFocusChanged { if (it.isFocused) onFocused() }, shape = StageShape.Row, focusedContainer = Color.Transparent) { focused ->
        Column(Modifier.padding(RingRoom)) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).drawBehind {
                if (focused) {
                    val o = 4.dp.toPx()
                    drawRoundRect(c.tx, Offset(-o, -o), Size(size.width + o * 2, size.height + o * 2), CornerRadius(8.dp.toPx() + o), Stroke(2.5.dp.toPx()))
                }
            }) {
                Box(Modifier.fillMaxSize().clip(StageShape.Picture).background(PlateColor), contentAlignment = Alignment.Center) {
                    val url = item.art
                    var loaded by remember(url) { mutableStateOf(false) }
                    if (!loaded) Text(item.title, style = textStyle(14.sp, FontWeight.SemiBold), color = Color.White.copy(alpha = 0.72f), maxLines = 3,
                        textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 12.dp))
                    if (url != null) AsyncImage(
                        model = remember(url) { cardRequest(ctx, url) }, contentDescription = null, modifier = Modifier.matchParentSize(),
                        // Without a wide picture: the middle of the tall one, where the photo is.
                        contentScale = ContentScale.Crop, onSuccess = { loaded = true },
                    )
                }
            }
            Text(item.title, style = textStyle(if (Jtv.isTv) 14.sp else 15.sp, if (focused) FontWeight.SemiBold else FontWeight.Normal), color = if (focused) c.tx else c.tx.copy(alpha = 0.8f),
                maxLines = if (Jtv.isTv) 1 else 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 7.dp))
            val note = item.durationText?.takeIf { it.isNotBlank() } ?: item.releaseYear?.takeIf { it.isNotBlank() }
            if (note != null) Text(note, style = textStyle(14.sp), color = c.t2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SkeletonRow() {
    Row(Modifier.fillMaxWidth().padding(horizontal = pageGutter - RingRoom)) {
        repeat(if (isWideForm) 4 else 1) {
            Box(Modifier.width(cardWidth).padding(RingRoom).aspectRatio(16f / 9f).background(Jtv.colors.s1, StageShape.Picture))
        }
        Box(Modifier.weight(1f).padding(RingRoom).height((cardWidth - RingRoom * 2) * 9f / 16f).background(Jtv.colors.s1, StageShape.Picture))
    }
}

/** The page's shape while it loads. */
@Composable
private fun LoadingRows(label: String) {
    Column(Modifier.fillMaxWidth().semantics { contentDescription = label }) {
        Text(label, style = textStyle(15.sp), color = Jtv.colors.t2, modifier = Modifier.padding(horizontal = pageGutter, vertical = 8.dp))
        SkeletonRow()
        Spacer(Modifier.height(34.dp))
        SkeletonRow()
    }
}

/** Nothing to show: why, and the way on. */
@Composable
private fun OttMessage(title: String, text: String, focus: FocusRequester, onRetry: () -> Unit) {
    val c = Jtv.colors
    if (Jtv.isTv) LaunchedEffect(title) { withFrameNanos { }; runCatching { focus.requestFocus() } }
    Column(Modifier.fillMaxWidth().padding(horizontal = pageGutter, vertical = 16.dp)) {
        Text(title, style = textStyle(22.sp, FontWeight.Bold), color = c.tx)
        Text(text, style = textStyle(16.sp), color = c.t2, modifier = Modifier.padding(top = 6.dp, bottom = 18.dp))
        RoundButton(stringResource(R.string.ott_retry), onRetry, Modifier.focusRequester(focus))
    }
}

// ───────────────────────── One video ─────────────────────────

/** [main]: the page's one action, white also without focus on touch screens (a TV shows white for focus only). */
@Composable
private fun RoundButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, main: Boolean = false) {
    val c = Jtv.colors
    val white = main && !Jtv.isTv
    JtvClickable(onClick, modifier.heightIn(min = 48.dp), shape = StageShape.Round, container = if (white) c.inv else c.s2, focusedContainer = c.inv) { focused ->
        val fg = if (focused || white) c.invTx else c.tx
        Row(Modifier.align(Alignment.Center).padding(start = if (icon != null) 16.dp else 22.dp, end = 22.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) {
                Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(22.dp))
                Spacer(Modifier.width(8.dp))
            }
            Text(label, style = textStyle(16.sp, FontWeight.SemiBold), color = fg, maxLines = 1)
        }
    }
}

@Composable
private fun OttDetails(
    item: OttCatalogItem, provider: OttProvider?,
    /** Other videos, under this one (phone). */
    more: List<OttCatalogItem>, onOpen: (OttCatalogItem) -> Unit,
    onWatch: () -> Unit, onBack: () -> Unit,
) {
    val c = Jtv.colors
    val wide = isWideForm
    val first = remember { FocusRequester() }
    var starting by remember(item.id) { mutableStateOf(false) }
    if (Jtv.isTv) LaunchedEffect(item.id) { withFrameNanos { }; runCatching { first.requestFocus() } }

    val text: @Composable () -> Unit = {
        val facts = listOf(provider?.name.orEmpty(), item.facts).filter { it.isNotBlank() }.joinToString(", ")
        Text(item.title, style = textStyle(if (wide) 30.sp else 26.sp, FontWeight.Bold).copy(lineHeight = if (wide) 34.sp else 30.sp), color = c.tx)
        if (facts.isNotEmpty()) Text(facts, style = textStyle(16.sp, FontWeight.Medium), color = c.tx.copy(alpha = 0.8f))
        val watch: @Composable () -> Unit = {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (item.isDirectlyPlayable) RoundButton(
                    stringResource(if (starting) R.string.ott_starting else R.string.ott_watch_now), { if (!starting) { starting = true; onWatch() } },
                    Modifier.focusRequester(first).then(if (wide) Modifier else Modifier.weight(1f)), Icons.Default.PlayArrow, main = true,
                )
                if (wide) RoundButton(stringResource(R.string.common_back), onBack, if (item.isDirectlyPlayable) Modifier else Modifier.focusRequester(first))
            }
        }
        if (!wide) watch()
        item.description?.takeIf { it.isNotBlank() }?.let { Text(it, style = textStyle(if (Jtv.isTv) 15.sp else 16.sp).copy(lineHeight = 23.sp), color = c.tx.copy(alpha = 0.76f), maxLines = if (wide) 7 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis) }
        if (item.genres.isNotEmpty()) Text(item.genres.joinToString(", "), style = textStyle(15.sp), color = c.t2)
        if (!item.isDirectlyPlayable) Text(stringResource(R.string.ott_not_directly_playable), style = textStyle(15.sp), color = c.t2)
        if (wide) watch()
    }
    if (wide) BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = min(maxWidth * 0.634f, maxHeight * 16f / 9f)
        StageArt(item.art, null, Modifier.align(Alignment.TopEnd).size(w, w * 9f / 16f))
        Column(
            Modifier.align(Alignment.CenterStart).fillMaxWidth(0.42f).verticalScroll(rememberScrollState()).padding(start = pageGutter, top = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) { text() }
    } else Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(remember(item.id) { ScrollState(0) })) {
            StageArt(item.art, null, Modifier.fillMaxWidth().aspectRatio(16f / 9f), fullWidth = true)
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { text() }
            if (more.isNotEmpty()) StageHeading(stringResource(R.string.ott_more), Modifier.padding(horizontal = 16.dp))
            more.chunked(2).forEach { pair ->
                Row(Modifier.padding(horizontal = 16.dp - RingRoom, vertical = 3.dp)) {
                    pair.forEach { v -> OttCard(v, Modifier.weight(1f), {}, { onOpen(v) }) }
                    if (pair.size == 1) Spacer(Modifier.weight(1f))
                }
            }
            Spacer(Modifier.height(16.dp))
        }
        val back = stringResource(R.string.common_back)
        JtvClickable(onBack, Modifier.statusBarsPadding().padding(8.dp).size(48.dp).semantics { contentDescription = back }, shape = StageShape.Round, container = Color.Black.copy(alpha = 0.55f)) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, tint = Color.White, modifier = Modifier.align(Alignment.Center).size(24.dp))
        }
    }
}

@Composable
private fun FilterPanel(group: OttFilterGroup, selected: String?, onDismiss: () -> Unit, onPick: (String?) -> Unit) {
    val current = remember { FocusRequester() }
    if (Jtv.isTv) LaunchedEffect(Unit) { withFrameNanos { }; runCatching { current.requestFocus() } }
    StagePanel(onDismiss, group.label) {
        StageLine(stringResource(R.string.ott_filter_all), { onPick(null) }, if (selected == null) Modifier.focusRequester(current) else Modifier, current = selected == null)
        group.values.forEach { v ->
            StageLine(v.label, { onPick(v.key) }, if (selected == v.key) Modifier.focusRequester(current) else Modifier, current = selected == v.key)
        }
    }
}
