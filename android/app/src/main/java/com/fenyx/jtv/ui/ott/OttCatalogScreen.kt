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
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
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
import androidx.compose.material.icons.filled.Check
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
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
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
import com.fenyx.jtv.data.OttHistory
import com.fenyx.jtv.data.FreeOtt
import com.fenyx.jtv.data.OttProvider
import com.fenyx.jtv.data.OttRepository
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.components.JtvClickable
import com.fenyx.jtv.ui.components.JtvProgress
import com.fenyx.jtv.ui.components.rememberMinuteClock
import com.fenyx.jtv.ui.components.textStyle
import com.fenyx.jtv.ui.main.PhoneTab
import com.fenyx.jtv.ui.main.languageLabel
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
import com.fenyx.jtv.ui.stage.hang
import com.fenyx.jtv.ui.stage.isWideForm
import com.fenyx.jtv.ui.stage.pageGutter
import com.fenyx.jtv.ui.stage.stageGround
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

// OTT, built like Live TV: one video's picture on top (TV: the one under focus), a line of words (services,
// categories, filters), then rows of 16:9 pictures.

/** So many of a clip service's newest videos make its rows. */
private const val CLIPS = 120

/** So many free services share the free row on Home. */
private const val FREE_ON_HOME = 4
private val freeLanguages = FreeOtt.allLanguages

private enum class OttZone { Tabs, Words, Content }

// Several services: a Home with what was left halfway and the newest of each, then a page per service. One service:
// its page at once. Films and series stand as posters, clips (sports, news) as wide pictures.

/** The picture to show: the wide one. Clips' tall pictures are only the wide one padded with blur. */
private val OttCatalogItem.art: String? get() = landscapeImageUrl?.takeIf { it.isNotBlank() } ?: imageUrl?.takeIf { it.isNotBlank() }

/** Jio gives small, blurry pictures unless asked for a width. */
private fun String.wide(px: Int) = replace(WidthParam, "$1$px")
private val WidthParam = Regex("([?&]width=)\\d+")

private val OttCatalogItem.isPoster get() = !isClip && landscapeImageUrl.isNullOrBlank() && !imageUrl.isNullOrBlank()
private fun List<OttCatalogItem>.arePosters() = isNotEmpty() && count { it.isPoster } * 2 > size

/** "Scorchers vs Sixers | Match 15 | Highlights": the name, and the rest of it. */
internal val OttCatalogItem.name: String get() = title.substringBefore(" | ").trim().ifEmpty { title }
internal val OttCatalogItem.part: String? get() = title.substringAfter(" | ", "").split(" | ").map { it.trim() }.filter { it.isNotEmpty() }.joinToString(", ").ifEmpty { null }

/** Services that can be opened, the subscribed ones first. */
internal fun OttUiState.services() = providers.filter { it.isBrowsable }.distinctBy { it.primaryBrowsableId }
    .sortedByDescending { it.entitlementStatus == OttEntitlementStatus.CONFIRMED_ACTIVE || it.entitlementStatus == OttEntitlementStatus.ACCOUNT_PLAN_DETECTED }
internal fun List<OttProvider>.nameOf(item: OttCatalogItem) = firstOrNull { p -> p.allContentProviderIds.any { it.equals(item.providerId, ignoreCase = true) } }?.name

@Composable
private fun leftAt(item: OttCatalogItem): Float? {
    val all by OttHistory.entries.collectAsState()
    return all.firstOrNull { it.item.id == item.id && it.item.providerId.equals(item.providerId, ignoreCase = true) }?.progress
}

/** "2026, U/A 13+, 12 min": only what is known. */
private val OttCatalogItem.facts: String
    get() = listOfNotNull(part, releaseYear, contentRating, durationText).filter { it.isNotBlank() }.joinToString(", ")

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

    val newest by ottViewModel.newest.collectAsState()
    val batches by ottViewModel.batch.collectAsState()
    val history by OttHistory.entries.collectAsState()

    var filterPanel by remember { mutableStateOf<OttFilterGroup?>(null) }
    var servicePanel by remember { mutableStateOf(false) }
    var zone by remember { mutableStateOf(OttZone.Tabs) }
    val tabFocus = remember { FocusRequester() }
    val wordFocus = remember { FocusRequester() }
    val firstFocus = remember { FocusRequester() }
    val restoreFocus = remember { FocusRequester() }
    // The same video can stand in two rows: Back returns to the row it was opened from.
    var focusedSection by rememberSaveable { mutableStateOf<String?>(null) }
    var focusedKey by rememberSaveable { mutableStateOf(state.lastFocusedItemKey) }
    var focusedItem by remember { mutableStateOf<OttCatalogItem?>(null) }

    val all = remember(state.providers) { state.services() }
    val services = remember(all) { all.filter { !it.isFree } }
    val free = remember(all) { all.filter { it.isFree } }
    val many = services.size > 1 || free.isNotEmpty()
    // Rows of services (Home, or Free: videos that need no plan), or one service's own page.
    var onHome by rememberSaveable { mutableStateOf(true) }
    var onFree by rememberSaveable { mutableStateOf(false) }
    var language by rememberSaveable { mutableStateOf<String?>(null) }
    val home = many && onHome
    val freePage = home && free.isNotEmpty() && (onFree || services.isEmpty())
    val freeShown = remember(free, language) { free.filter { language == null || FreeOtt.languageOf(it.contentProviderId) == language } }
    var logins by rememberSaveable { mutableStateOf(false) }
    val serviceId = state.selectedProvider?.primaryBrowsableId
    val viewAll = if (home) null else state.viewAllSection
    LaunchedEffect(home, freePage, services, free) { if (home && !freePage) ottViewModel.loadNewest(services + free.take(FREE_ON_HOME)) }

    // A row with nothing in it is left out.
    val loaded = remember(state.sections) { state.sections.filter { it.status != OttSectionStatus.EMPTY } }
    // One group only (FanCode: Sport), or no groups at all.
    val group = if (home || viewAll != null || state.isLoadingCatalog) null
        else if (state.sections.isEmpty()) state.items.takeIf { it.isNotEmpty() }?.let { OttSection("all", "", emptyMap(), it, state.hasMore) }
        else if (state.hasMoreSections) null else loaded.singleOrNull()?.takeIf { it.status == OttSectionStatus.LOADED }
    // Clips in one group: grouped here, by tournament or programme, with the sports as words.
    val clips = group != null && group.items.all { it.isClip } && state.selectedFilters.isEmpty() && state.selectedCategory?.key == null
    LaunchedEffect(clips, serviceId) { if (clips && serviceId != null) ottViewModel.loadBatch(serviceId) }
    val batch = if (clips) batches[serviceId]?.items?.take(CLIPS) else null
    val kinds = remember(batch) { batch?.let(OttShelves::kindsOf).orEmpty() }
    var kind by rememberSaveable(serviceId) { mutableStateOf<String?>(null) }
    val newestTitle = stringResource(R.string.ott_newest)
    val clipRows = remember(batch, kind, newestTitle) {
        batch?.let { all -> OttShelves.rowsOf(if (kind == null) all else all.filter { it.kind == kind }, newestTitle, whole = kind != null) }.orEmpty()
    }
    val continueTitle = stringResource(R.string.ott_continue)
    val unfinished = remember(history, home, freePage, serviceId, kind, state.selectedFilters, viewAll, continueTitle) {
        if (viewAll != null || freePage || (!home && (kind != null || state.selectedFilters.isNotEmpty()))) null
        else history.map { it.item }.filter { home || it.providerId.equals(serviceId, ignoreCase = true) }.takeIf { it.isNotEmpty() }
            ?.let { OttSection("continue", continueTitle, emptyMap(), it) }
    }
    val freeTitle = stringResource(R.string.ott_free_videos)
    val sections = remember(home, freePage, services, free, freeShown, newest, clipRows, group, loaded, unfinished) {
        val rows = when {
            freePage -> freeShown.map { newest[it.primaryBrowsableId] ?: OttSection("new:${it.primaryBrowsableId}", it.name, emptyMap(), emptyList(), status = OttSectionStatus.NOT_LOADED) }
                .filter { it.status != OttSectionStatus.EMPTY }
            home -> services.mapNotNull { newest[it.primaryBrowsableId] }.filter { it.status != OttSectionStatus.EMPTY } +
                listOfNotNull(OttShelves.mix(free.take(FREE_ON_HOME).mapNotNull { newest[it.primaryBrowsableId]?.items }).takeIf { it.isNotEmpty() }
                    ?.let { OttSection("free", freeTitle, emptyMap(), it, hasMore = true) })
            clipRows.isNotEmpty() -> clipRows
            group != null && unfinished != null -> listOf(if (group.title.isBlank()) group.copy(title = newestTitle) else group)
            else -> loaded
        }
        if (unfinished != null && rows.isNotEmpty()) listOf(unfinished) + rows else rows
    }
    val contextKey = if (freePage) "free $language" else if (home) "home" else "$serviceId ${state.selectedCategory?.key} $kind"
    val listState = rememberSaveable(contextKey, saver = LazyListState.Saver) { if (home) LazyListState() else LazyListState(state.scrollIndex, state.scrollOffset) }
    val gridState = rememberSaveable(contextKey, viewAll?.id, saver = LazyGridState.Saver) { LazyGridState() }
    val loading = (state.isLoadingProviders && state.providers.isEmpty()) || (!home && (state.isLoadingCatalog || (clips && batch == null)))
    // A single group fills the page instead of being one row over nothing.
    val showGrid = !home && (viewAll != null || state.sections.isEmpty() && sections.isEmpty() || sections.size == 1 && group != null)
    val single = if (showGrid && viewAll == null) (if (kind != null) sections.firstOrNull() else group?.takeIf { state.sections.isNotEmpty() }) else null
    val gridItems = single?.items ?: state.items
    val hasWords = many || state.hasWords || kinds.isNotEmpty()
    fun openService(p: OttProvider) { onHome = false; ottViewModel.closeViewAll(); ottViewModel.selectProvider(p) }
    // A lambda, not a local fun: passed as `::openAll` the rows would keep the one from the first drawing, before the services were there.
    val openAll: (OttSection) -> Unit = openAll@{ s ->
        if (home && s.id == "free") { language = null; onFree = true; return@openAll }
        val p = all.firstOrNull { "new:${it.primaryBrowsableId}" == s.id }
        if (p != null) openService(p) else ottViewModel.openViewAll(if (s.id == "newest" && group != null) group else s)
    }

    // Where the rows stood, for coming back to this tab. Kept when a scroll ends, not on every frame of it.
    LaunchedEffect(listState, showGrid, home) {
        if (showGrid || home) return@LaunchedEffect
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
    if (freePage) {
        val ids = remember(sections) { sections.map { it.id } }
        LaunchedEffect(listState, ids) {
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.key }.distinctUntilChanged().collect { last ->
                val near = ids.take(ids.indexOf(last).coerceAtLeast(0) + 3).toSet()
                ottViewModel.loadNewest(freeShown.filter { "new:${it.primaryBrowsableId}" in near })
            }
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
        val key = focusedKey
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
    // Another page of the tab: its word, until its videos are there.
    var page by remember { mutableStateOf(Triple(home, freePage, serviceId)) }
    LaunchedEffect(home, freePage, serviceId) {
        val now = Triple(home, freePage, serviceId)
        if (page == now) return@LaunchedEffect
        val moved = page.first != home || page.second != freePage
        page = now
        focusedItem = null
        if (tv && moved) repeat(3) { withFrameNanos { }; if (runCatching { wordFocus.requestFocus(FocusDirection.Enter) }.getOrDefault(false)) return@LaunchedEffect }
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
            servicePanel -> servicePanel = false
            state.selectedItem != null -> ottViewModel.closeDetails()
            viewAll != null -> ottViewModel.closeViewAll()
            tv && zone == OttZone.Content && runCatching { wordFocus.requestFocus(FocusDirection.Enter) }.getOrDefault(false) -> {}
            many && !home -> onHome = true
            freePage && services.isNotEmpty() -> onFree = false
            tv && zone != OttZone.Tabs && runCatching { tabFocus.requestFocus(FocusDirection.Enter) }.getOrDefault(false) -> {}
            else -> onBack()
        }
    }

    val open: (OttCatalogItem) -> Unit = { focusedKey = OttController.itemKey(it); ottViewModel.openDetails(it) }
    // What the big picture is about: the focused video on a TV, else the first one of the page.
    val shownItem = if (viewAll != null || loading) null
        else focusedItem?.takeIf { f -> tv && (sections.any { s -> f in s.items } || (showGrid && f in gridItems)) }
            ?: if (showGrid) gridItems.firstOrNull() else sections.firstOrNull { it.items.isNotEmpty() }?.items?.first()
    // Running along a row must not load every picture on the way.
    var featured by remember { mutableStateOf(shownItem) }
    LaunchedEffect(shownItem) { if (featured != null && shownItem != null) delay(120); featured = shownItem }

    val words: @Composable (Modifier, PaddingValues) -> Unit = { m, pad ->
        if (hasWords) OttWords(state, services.takeIf { many }.orEmpty(), many, free.isNotEmpty(), home, freePage,
            if (freePage) freeLanguages else kinds, if (freePage) language else kind, wordFocus, m.onFocusChanged { if (it.hasFocus) zone = OttZone.Words }, pad,
            onHome = { onFree = false; onHome = true }, onFree = { onFree = true; onHome = true }, onLogins = { logins = true },
            onService = ::openService, onServices = { servicePanel = true }, onKind = { if (freePage) language = it else kind = it }, onCategory = { ottViewModel.selectCategory(it) }, onFilter = { filterPanel = it })
    }
    val content: @Composable (Modifier) -> Unit = { m ->
        Box(m.onFocusChanged { if (it.hasFocus) zone = OttZone.Content }) {
            val err = state.error
            when {
                loading -> LoadingRows(stringResource(if (state.providers.isEmpty()) R.string.ott_loading_providers else R.string.ott_loading_catalogue))
                err != null && (!home || all.isEmpty()) && state.sections.isEmpty() && state.items.isEmpty() -> formatOttError(err).let { (t, s) -> OttMessage(t, s, firstFocus) { ottViewModel.retry() } }
                state.providers.isEmpty() -> OttMessage(stringResource(R.string.ott_no_providers_title), stringResource(R.string.ott_no_providers_subtitle), firstFocus) { ottViewModel.retry() }
                sections.isEmpty() && (home || state.items.isEmpty()) -> OttMessage(
                    if (state.unsupportedCount > 0) pluralStringResource(R.plurals.ott_no_supported_items, state.unsupportedCount, state.unsupportedCount) else stringResource(R.string.ott_no_items_title),
                    stringResource(R.string.ott_no_items_subtitle), firstFocus,
                ) { ottViewModel.retry() }
                // A phone shows the first one big already.
                showGrid -> OttGrid(if (!wide && viewAll == null) gridItems.drop(1) else gridItems, state.isLoadingMore && single == null, focusedKey, single?.takeIf { it.hasMore }?.let { sec -> { ottViewModel.openViewAll(sec) } }, gridState, firstFocus, restoreFocus, onFocused = { i, it ->
                    focusedItem = it; focusedKey = OttController.itemKey(it)
                    // A whole row at a time, so none is cut through under the picture.
                    val seen = gridState.layoutInfo.visibleItemsInfo
                    val top = seen.firstOrNull { v -> v.index == gridState.firstVisibleItemIndex }?.row
                    if (tv && seen.firstOrNull { v -> v.index == i }?.row.let { row -> row == null || row != top || gridState.firstVisibleItemScrollOffset > 0 })
                        scope.launch { gridState.animateScrollToItem(i) }
                }, onOpen = open)
                else -> OttRows(
                    sections, listState, focusedKey, focusedSection, firstFocus, restoreFocus,
                    onFocused = { i, s, item ->
                        focusedItem = item; focusedSection = s.id
                        focusedKey = OttController.itemKey(item)
                        // The row under focus stands right below the words, its title included.
                        if (tv && listState.firstVisibleItemIndex != i) scope.launch { listState.animateScrollToItem(i) }
                    },
                    onOpen = { s, item -> focusedSection = s.id; open(item) },
                    onAll = openAll,
                    onRetry = { s -> if (home) ottViewModel.loadNewest(all.filter { "new:${it.primaryBrowsableId}" == s.id }, retry = true) else ottViewModel.retrySection(s.id) },
                )
            }
        }
    }

    // Back from the logins: to the word that opened them.
    var hadLogins by remember { mutableStateOf(false) }
    LaunchedEffect(logins) {
        val back = hadLogins && !logins
        hadLogins = logins
        if (tv && back) repeat(3) { withFrameNanos { }; if (runCatching { wordFocus.requestFocus(FocusDirection.Enter) }.getOrDefault(false)) return@LaunchedEffect }
    }
    if (logins) com.fenyx.jtv.ui.settings.OttLoginsScreen(modifier, null, onClose = { logins = false })
    else Box(modifier.fillMaxSize().stageGround().onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown) touched = true; false }) {
        val item = state.selectedItem
        when {
            item != null -> OttDetails(
                item, all.nameOf(item) ?: state.selectedProvider?.name,
                more = if (wide) emptyList() else (viewAll?.let { state.items } ?: sections.firstOrNull { it.id == focusedSection }?.items ?: gridItems).filter { it != item }.take(8), onOpen = open,
                onWatch = { onPlayItem(item) }, onBack = { ottViewModel.closeDetails() })
            viewAll != null && !tv -> Column(Modifier.fillMaxSize().then(if (wide) Modifier else Modifier.statusBarsPadding())) {
                Box(Modifier.padding(horizontal = pageGutter)) { StageTitle(viewAll.title.calm().ifBlank { state.selectedProvider?.name.orEmpty() }) { ottViewModel.closeViewAll() } }
                content(Modifier.weight(1f).fillMaxWidth())
            }
            wide -> OttWide(
                featured, featured?.let(all::nameOf), title = viewAll?.let { v -> v.title.calm().ifBlank { state.selectedProvider?.name.orEmpty() } }, infoHeight = (if (tv) 206.dp else 250.dp) + if (hasWords) 0.dp else 34.dp,
                tabs = { if (tv) TvTabs(PhoneTab.Ott, onTab, Modifier.onFocusChanged { if (it.hasFocus) zone = OttZone.Tabs }, selectedFocusRequester = tabFocus) },
                words = words, content = content,
            )
            else -> StagePhoneFrame(
                hasFeatured = featured != null, textHeight = 92.dp, canFold = sections.size > 2 || (showGrid && gridItems.size > 8), forceFold = false, tabs = words,
                onPicture = { featured?.let(open) },
                picture = { h -> featured?.let { PhoneFeatured(it, all.nameOf(it), h) { onPlayItem(it) } } },
                list = content,
            )
        }
    }

    if (servicePanel) PickPanel(stringResource(R.string.ott_services), (if (state.selectedProvider?.isFree == true) free else services).map { it to it.name }, all.firstOrNull { it.isSame(state.selectedProvider) }, { servicePanel = false }) {
        servicePanel = false
        openService(it)
    }
    filterPanel?.let { group ->
        FilterPanel(group, state.selectedFilters[group.filterName], onDismiss = { filterPanel = null }) { key ->
            filterPanel = null
            ottViewModel.selectFilter(group.filterName, key)
        }
    }
}

// ───────────────────────── Page ─────────────────────────

/** TV, tablet and a phone held sideways. Too low for the big picture (that phone, a TV set to large text): rows only, but a TV always keeps its menu. */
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
    val height = LocalConfiguration.current.screenHeightDp
    val big = height >= 480
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Beside the picture, not on it (a tablet held upright is narrow).
        val infoWidth = maxWidth * 0.366f + 8.dp - side
        if (big && featured != null) {
            // Ends at the line of words, which can be as long as the page.
            val w = min(maxWidth * 0.634f, 760.dp)
            OttArt(featured, Modifier.align(Alignment.TopEnd).size(w, min(w * 9f / 16f, infoHeight + 92.dp)), PaddingValues(top = 62.dp, end = side, bottom = 24.dp))
        }
        Column(Modifier.fillMaxSize().padding(top = if (tv) 27.dp else if (big) 16.dp else 8.dp)) {
            if (big || tv) {
                Row(Modifier.fillMaxWidth().padding(horizontal = side), verticalAlignment = Alignment.CenterVertically) {
                    tabs()
                    Spacer(Modifier.weight(1f))
                    StageClock(rememberMinuteClock(), onArt = big && featured?.art != null)
                }
                Spacer(Modifier.height(if (big) 12.dp else 8.dp))
                if (title == null && !big && height >= 400 && featured != null) OttLine(featured, Modifier.padding(horizontal = side))
                if (title == null && big) Box(Modifier.fillMaxWidth().height(infoHeight).padding(horizontal = side)) {
                    if (featured != null) OttInfo(featured, provider, Modifier.width(min(if (tv) 290.dp else 300.dp, infoWidth)))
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

/** The focused video in one line, where there is no room for its picture. */
@Composable
private fun OttLine(item: OttCatalogItem, modifier: Modifier) {
    val c = Jtv.colors
    Row(modifier.fillMaxWidth().height(34.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(item.name, style = textStyle(20.sp, FontWeight.Bold), color = c.tx, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
        if (item.facts.isNotEmpty()) Text(item.facts, style = textStyle(14.sp, FontWeight.Medium), color = c.t2, maxLines = 1, modifier = Modifier.padding(start = 16.dp))
    }
}

/** The big picture. A poster stands whole on its own colours; cut to a wide strip it would lose its title. */
@Composable
private fun OttArt(item: OttCatalogItem, modifier: Modifier, posterRoom: PaddingValues, fullWidth: Boolean = false) {
    val url = item.art
    if (url == null || !item.isPoster) { StageArt(url?.wide(1280), null, modifier, fullWidth); return }
    val ctx = LocalContext.current
    Box(modifier) {
        StageArt(url.wide(216), null, Modifier.fillMaxSize(), fullWidth, soft = true)
        AsyncImage(
            model = remember(url) { cardRequest(ctx, url.wide(640), big = true) }, contentDescription = null, contentScale = ContentScale.Crop,
            modifier = Modifier.align(if (fullWidth) Alignment.Center else Alignment.CenterEnd).padding(posterRoom).fillMaxHeight().aspectRatio(3f / 4f).clip(StageShape.Picture),
        )
    }
}

/** "2026 · U/A 13+ · 2h 16m · Hindi · Tamil": only what is known, no stray separators. */
internal fun formatOttHeroFacts(item: OttCatalogItem, audioLabels: List<String>): String =
    (listOfNotNull(item.part, item.releaseYear, item.contentRating, item.durationText) + audioLabels)
        .map(String::trim)
        .filter { it.isNotEmpty() }
        .distinct()
        .joinToString(" · ")

private fun resolveHeroAudioLabels(
    item: OttCatalogItem,
    audioPref: OttHistory.AudioPref?,
    metaLang: String?,
): List<String> {
    if (!audioPref?.learned.isNullOrEmpty()) {
        return OttHistory.resolveAudioLanguages(item, audioPref.learned, false).map { it.label }
    }
    val fromCatalog = OttHistory.resolveAudioLanguages(item, emptyList(), false).map { it.label }
    return when {
        fromCatalog.isNotEmpty() -> fromCatalog
        !item.language.isNullOrBlank() -> listOf(com.fenyx.jtv.data.OttRepository.normalizeOttLanguage(item.language)?.second ?: item.language)
        !metaLang.isNullOrBlank() -> listOf(metaLang)
        else -> emptyList()
    }
}

/** Service, title, facts and what it is about, beside the picture. */
@Composable
private fun OttInfo(item: OttCatalogItem, provider: String?, modifier: Modifier) {
    val c = Jtv.colors
    val audioPrefs by OttHistory.audio.collectAsState()
    val audioPref = audioPrefs[OttHistory.audioKey(item)]
    val hasVerifiedLearned = !audioPref?.learned.isNullOrEmpty()
    val hasCatalogLang = item.audioLanguages.isNotEmpty() || !item.language.isNullOrBlank()
    var metaLangInfo by remember(item.contentId, item.providerId) {
        mutableStateOf(com.fenyx.jtv.data.OttRepository.cachedMetadataLanguage(item.contentId))
    }
    LaunchedEffect(item.contentId, item.providerId, hasVerifiedLearned, hasCatalogLang, audioPref?.partnerOnly) {
        if (hasVerifiedLearned || hasCatalogLang || audioPref?.partnerOnly == true || metaLangInfo != null) return@LaunchedEffect
        val cid = item.contentId ?: return@LaunchedEffect
        delay(350)
        val info = com.fenyx.jtv.data.OttRepository.fetchMetadataLanguage(cid) ?: return@LaunchedEffect
        metaLangInfo = info
        if (info.isPartnerDeepLink) OttHistory.markPartnerOnly(item)
    }
    val heroFacts = remember(item, audioPref, metaLangInfo) {
        formatOttHeroFacts(item, resolveHeroAudioLabels(item, audioPref, metaLangInfo?.language))
    }
    Column(modifier) {
        if (!provider.isNullOrBlank()) {
            Text(provider, style = textStyle(15.sp, FontWeight.SemiBold), color = c.tx.copy(alpha = 0.76f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(6.dp))
        }
        Text(item.name, style = textStyle(26.sp, FontWeight.Bold).copy(lineHeight = 30.sp, letterSpacing = (-0.4).sp), color = c.tx, maxLines = 3, overflow = TextOverflow.Ellipsis)
        if (heroFacts.isNotEmpty()) Text(heroFacts, style = textStyle(14.sp, FontWeight.Medium), color = c.tx, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp))
        val about = item.description?.takeIf { it.isNotBlank() && it != item.title } ?: item.subtitle?.takeIf { it.isNotBlank() && it != item.title }
        if (about != null) Text(about, style = textStyle(14.sp), color = c.tx.copy(alpha = 0.76f), maxLines = 3, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp).weight(1f, fill = false))
    }
}

@Composable
private fun PhoneFeatured(item: OttCatalogItem, provider: String?, artHeight: Dp, onWatch: () -> Unit) {
    val c = Jtv.colors
    OttArt(item, Modifier.fillMaxWidth().height(artHeight), PaddingValues(top = 40.dp, bottom = 20.dp), fullWidth = true)
    Row(Modifier.offset(y = artHeight + 2.dp).fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(item.name, style = textStyle(20.sp, FontWeight.Bold).copy(lineHeight = 24.sp), color = c.tx, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(listOf(provider.orEmpty(), item.facts).filter { it.isNotBlank() }.joinToString(", "), style = textStyle(15.sp), color = c.tx.copy(alpha = 0.8f),
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
        }
        if (item.isDirectlyPlayable) RoundButton(stringResource(if (leftAt(item) != null) R.string.ott_resume else R.string.ott_watch_now), onWatch, icon = Icons.Default.PlayArrow, main = true)
    }
}

/** Is there anything to choose in [OttWords]? One category beside "All" or a filter with one value is no choice. */
private val OttUiState.hasWords get() = categoryTabs.count { it.key != null } > 1 || filters.any { it.values.size > 1 }

/**
 * One line, like Live TV's. On Home: every service. On a service's page: Home, the service (opens the list of them),
 * then its categories, sports and filters. With one service only the latter.
 */
@Composable
private fun OttWords(
    state: OttUiState, services: List<OttProvider>, many: Boolean, hasFree: Boolean, home: Boolean, freePage: Boolean, kinds: List<String>, kind: String?,
    selectedFocus: FocusRequester, modifier: Modifier, contentPadding: PaddingValues,
    onHome: () -> Unit, onFree: () -> Unit, onLogins: () -> Unit, onService: (OttProvider) -> Unit, onServices: () -> Unit, onKind: (String?) -> Unit,
    onCategory: (OttCategoryTab) -> Unit, onFilter: (OttFilterGroup) -> Unit,
) {
    val categories = remember(state.categoryTabs, home) { if (home || state.categoryTabs.count { it.key != null } < 2) emptyList() else state.categoryTabs.sortedBy { it.key != null } }
    val filters = remember(state.filters, home) { if (home) emptyList() else state.filters.filter { it.values.size > 1 } }
    val all = stringResource(R.string.ott_filter_all)
    // On Free with nothing on the plan there is no Home: only the languages.
    val showHome = many && !(freePage && services.isEmpty())
    val before = if (showHome) 2 else 0
    val current = when {
        home && !freePage -> 0
        categories.isNotEmpty() -> before + categories.indexOfFirst { it.key == state.selectedCategory?.key }.coerceAtLeast(0)
        kinds.isNotEmpty() -> before + kinds.indexOf(kind) + 1
        else -> (before - 1).coerceAtLeast(0)
    }
    fun Modifier.at(i: Int) = if (i == current) focusRequester(selectedFocus) else this
    LazyRow(
        modifier.fadeLastWord()
            .focusProperties { onEnter = { if (requestedFocusDirection == FocusDirection.Up || requestedFocusDirection == FocusDirection.Down) runCatching { selectedFocus.requestFocus() } } }
            .focusGroup(),
        state = rememberLazyListState(), contentPadding = contentPadding, horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showHome) item(key = "home") { WordTab(stringResource(R.string.ott_home), home && !freePage, onHome, Modifier.at(0)) }
        if (home && !freePage) itemsIndexed(services, key = { _, p -> "p:${p.primaryBrowsableId}" }) { _, p -> WordTab(p.name, false, { onService(p) }) }
        if (home && hasFree && showHome) item(key = "free") { WordTab(stringResource(R.string.ott_free), freePage, onFree) }
        if (!home && many) item(key = "service") {
            WordTab(state.selectedProvider?.name.orEmpty(), true, onServices, Modifier.padding(horizontal = 4.dp).at(1), outlined = true)
        }
        itemsIndexed(categories, key = { _, t -> "c:${t.filterName}:${t.key}" }) { i, t ->
            WordTab(if (t.key == null) stringResource(R.string.ott_all_content) else t.name, t.key == state.selectedCategory?.key, { onCategory(t) }, Modifier.at(before + i))
        }
        if (categories.isEmpty() && kinds.isNotEmpty()) itemsIndexed(listOf(null) + kinds, key = { _, k -> "k:$k" }) { i, k ->
            WordTab(if (k == null) all else if (freePage) languageLabel(k) else k, k == kind, { onKind(k) }, Modifier.at(before + i))
        }
        if (home) item(key = "logins") { WordTab(stringResource(R.string.ott_logins), false, onLogins, Modifier.padding(start = 4.dp), outlined = true) }
        itemsIndexed(filters, key = { _, f -> "f:${f.filterName}" }) { i, f ->
            val picked = f.values.firstOrNull { it.key == state.selectedFilters[f.filterName] }?.label
            WordTab(stringResource(R.string.ott_filter_chip, f.label, picked ?: all), picked != null, { onFilter(f) },
                Modifier.padding(start = 4.dp).then(if (before == 0 && categories.isEmpty() && kinds.isEmpty()) Modifier.at(i) else Modifier), outlined = true)
        }
    }
}

/** Services shout some names ("SPORT"); short ones may be initials (UFC). */
private fun String.calm() = if (length > 4 && this == uppercase()) lowercase().replaceFirstChar { it.uppercase() } else this

/** "Movie" and "Show" are what one of them is; the word stands for all. */
private val OttCategoryTab.name: String @Composable get() = when (label.lowercase()) {
    "movie", "movies" -> stringResource(R.string.home_group_movies)
    "show", "shows" -> stringResource(R.string.ott_shows)
    else -> label
}

private val OttFilterGroup.label get() = filterName.replaceFirstChar { it.uppercase() }

private fun OttProvider.isSame(other: OttProvider?): Boolean {
    if (other == null) return false
    val a = contentProviderId?.takeIf { it.isNotBlank() }
    val b = other.contentProviderId?.takeIf { it.isNotBlank() }
    return if (a != null && b != null) a == b else entitlementId == other.entitlementId
}

// ───────────────────────── Rows and grid ─────────────────────────

@Composable
private fun cardWidth(poster: Boolean): Dp = if (poster) (if (Jtv.isTv) 114.dp else if (isWideForm) 150.dp else 138.dp) else if (Jtv.isTv) 180.dp else if (isWideForm) 212.dp else 224.dp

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
            Text(if (section.id.startsWith("new:")) section.title else section.title.calm(), style = textStyle(17.sp, FontWeight.Bold), color = c.tx, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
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
                val posters = remember(section.items) { section.items.arePosters() }
                val at = section.items.indexOfFirst { OttController.itemKey(it) == lastKey }
                LazyRow(state = rememberLazyListState((at - 1).coerceAtLeast(0)), contentPadding = PaddingValues(horizontal = side - RingRoom)) {
                    itemsIndexed(section.items, key = { _, it -> OttController.itemKey(it) }, contentType = { _, _ -> "card" }) { i, item ->
                        OttCard(
                            item,
                            Modifier.width(cardWidth(posters))
                                .then(if (i == 0 && firstFocus != null) Modifier.focusRequester(firstFocus) else Modifier)
                                .then(if (i == at) Modifier.focusRequester(restoreFocus) else Modifier),
                            posters, { onFocused(item) }, { onOpen(item) },
                        )
                    }
                    if (tv && section.hasMore) item(key = "all") {
                        Box(Modifier.padding(RingRoom).height((cardWidth(posters) - RingRoom * 2) * if (posters) 4f / 3f else 9f / 16f), contentAlignment = Alignment.Center) {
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
    val posters = remember(videos) { videos.arePosters() }
    LazyVerticalGrid(
        GridCells.Adaptive(if (posters) (if (Jtv.isTv) 114.dp else if (isWideForm) 140.dp else 108.dp) else if (isWideForm) 180.dp else 160.dp), Modifier.fillMaxSize(), gridState,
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
                posters, { onFocused(i, item) }, { onOpen(item) },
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
internal fun OttCard(item: OttCatalogItem, modifier: Modifier, poster: Boolean, onFocused: () -> Unit, onClick: () -> Unit) {
    val c = Jtv.colors
    val ctx = LocalContext.current
    JtvClickable(onClick, modifier.onFocusChanged { if (it.isFocused) onFocused() }, shape = StageShape.Row, focusedContainer = Color.Transparent) { focused ->
        Column(Modifier.padding(RingRoom)) {
            Box(Modifier.fillMaxWidth().aspectRatio(if (poster) 3f / 4f else 16f / 9f).drawBehind {
                if (focused) {
                    val o = 4.dp.toPx()
                    drawRoundRect(c.tx, Offset(-o, -o), Size(size.width + o * 2, size.height + o * 2), CornerRadius(8.dp.toPx() + o), Stroke(2.5.dp.toPx()))
                }
            }) {
                Box(Modifier.fillMaxSize().clip(StageShape.Picture).background(PlateColor), contentAlignment = Alignment.Center) {
                    val url = item.art
                    var loaded by remember(url) { mutableStateOf(false) }
                    if (!loaded) Text(item.name, style = textStyle(14.sp, FontWeight.SemiBold), color = Color.White.copy(alpha = 0.72f), maxLines = 3,
                        textAlign = TextAlign.Center, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 12.dp))
                    if (url != null) AsyncImage(
                        model = remember(url, poster) { cardRequest(ctx, url.wide(if (poster) 480 else 640), big = poster || !item.isClip) }, contentDescription = null, modifier = Modifier.matchParentSize(),
                        // Without a wide picture: the middle of the tall one, where the photo is.
                        contentScale = ContentScale.Crop, onSuccess = { loaded = true },
                        // A poster in a wide card: faces are in its upper half.
                        alignment = if (!poster && item.isPoster) BiasAlignment(0f, -0.5f) else Alignment.Center,
                    )
                    leftAt(item)?.let { JtvProgress(it, Modifier.align(Alignment.BottomCenter).padding(8.dp), color = Color.White, track = Color.White.copy(alpha = 0.35f)) }
                }
            }
            Text(item.name, style = textStyle(if (Jtv.isTv) 14.sp else 15.sp, if (focused) FontWeight.SemiBold else FontWeight.Normal), color = if (focused) c.tx else c.tx.copy(alpha = 0.8f),
                maxLines = if (Jtv.isTv || poster) 1 else 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 7.dp))
            // A TV shows this beside the big picture; under posters there is no room for it.
            val note = if (poster && Jtv.isTv) null else listOfNotNull(item.part, item.durationText).ifEmpty { listOfNotNull(item.releaseYear) }.joinToString(", ").ifBlank { null }
            if (note != null) Text(note, style = textStyle(14.sp), color = c.t2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun SkeletonRow() {
    Row(Modifier.fillMaxWidth().padding(horizontal = pageGutter - RingRoom)) {
        repeat(if (isWideForm) 4 else 1) {
            Box(Modifier.width(cardWidth(false)).padding(RingRoom).aspectRatio(16f / 9f).background(Jtv.colors.s1, StageShape.Picture))
        }
        Box(Modifier.weight(1f).padding(RingRoom).height((cardWidth(false) - RingRoom * 2) * 9f / 16f).background(Jtv.colors.s1, StageShape.Picture))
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
private fun AudioLanguageChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val c = Jtv.colors
    val white = selected && !Jtv.isTv
    JtvClickable(
        onClick,
        Modifier.heightIn(min = if (Jtv.isTv) 36.dp else 40.dp),
        shape = StageShape.Round,
        container = if (white) c.inv else c.s2,
        focusedContainer = c.inv,
    ) { focused ->
        val fg = if (focused || white) c.invTx else c.tx
        Row(
            Modifier.align(Alignment.Center).padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (selected) {
                Icon(Icons.Default.Check, contentDescription = null, tint = fg, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(4.dp))
            }
            Text(label, style = textStyle(13.sp, FontWeight.SemiBold), color = fg, maxLines = 1)
        }
    }
}

@Composable
internal fun OttDetails(
    item: OttCatalogItem, provider: String?,
    /** Other videos, under this one (phone). */
    more: List<OttCatalogItem>, onOpen: (OttCatalogItem) -> Unit,
    onWatch: () -> Unit, onBack: () -> Unit,
) {
    val c = Jtv.colors
    val wide = isWideForm
    val first = remember { FocusRequester() }
    var starting by remember(item.id) { mutableStateOf(false) }
    // As it was when the page opened: pressing a button must not change the others.
    val leftNow = leftAt(item)
    val left = remember(item.id) { leftNow }
    val audioPrefs by OttHistory.audio.collectAsState()
    val audioPref = audioPrefs[OttHistory.audioKey(item)]
    val hasVerifiedLearned = !audioPref?.learned.isNullOrEmpty()
    var metaLangInfo by remember(item.contentId, item.providerId) {
        mutableStateOf(com.fenyx.jtv.data.OttRepository.cachedMetadataLanguage(item.contentId))
    }
    LaunchedEffect(item.contentId, item.providerId, hasVerifiedLearned, audioPref?.partnerOnly) {
        if (hasVerifiedLearned || audioPref?.partnerOnly == true || item.audioLanguages.size >= 2 || metaLangInfo != null) return@LaunchedEffect
        val info = com.fenyx.jtv.data.OttRepository.fetchMetadataLanguage(item.contentId) ?: return@LaunchedEffect
        metaLangInfo = info
        if (info.isPartnerDeepLink) OttHistory.markPartnerOnly(item)
    }
    val isPartnerOnly = audioPref?.partnerOnly == true || metaLangInfo?.isPartnerDeepLink == true
    val audioChoices = remember(item, audioPref, isPartnerOnly) {
        OttHistory.resolveAudioLanguages(item, audioPref?.learned.orEmpty(), isPartnerOnly)
    }
    val selectedAudio = if (audioChoices.size >= 2) {
        val context = LocalContext.current
        val defaults = remember(context) { com.fenyx.jtv.data.SettingsManager(context).defaultLanguageFlow }
        val defaultCode by defaults.collectAsState(initial = "hi")
        OttHistory.preferredAudio(item, audioPref, defaultCode)
    } else null
    // Priority: 1) learned Media3 tracks, 2) explicit multi-audio metadata, 3) metadata API primary, 4) catalogue primary.
    val displayLanguage = remember(audioChoices, metaLangInfo, item.language) {
        audioChoices.firstOrNull()?.label
            ?: metaLangInfo?.language?.takeIf { it.isNotBlank() }
            ?: item.language?.takeIf { it.isNotBlank() }?.let { com.fenyx.jtv.data.OttRepository.normalizeOttLanguage(it)?.second ?: it }
    }
    val audioMode = remember(audioChoices.size, hasVerifiedLearned, isPartnerOnly, displayLanguage) {
        OttHistory.audioDisplayMode(
            choicesCount = audioChoices.size,
            hasVerifiedLearned = hasVerifiedLearned,
            partnerOnly = isPartnerOnly,
            hasPrimaryLanguage = !displayLanguage.isNullOrBlank(),
        )
    }
    if (Jtv.isTv) LaunchedEffect(item.id) { withFrameNanos { }; runCatching { first.requestFocus() } }

    val text: @Composable (Modifier) -> Unit = { copyMod ->
        val facts = listOf(provider.orEmpty(), item.facts).filter { it.isNotBlank() }.joinToString(", ")
        val copy: @Composable () -> Unit = {
            Text(item.name, style = textStyle(if (wide) 30.sp else 26.sp, FontWeight.Bold).copy(lineHeight = if (wide) 34.sp else 30.sp), color = c.tx)
            if (facts.isNotEmpty()) Text(facts, style = textStyle(16.sp, FontWeight.Medium), color = c.tx.copy(alpha = 0.8f))
        }
        val audioSection: @Composable () -> Unit = {
            when (audioMode) {
                OttHistory.AudioDisplayMode.MultiSelect -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.ott_audio_language), style = textStyle(14.sp, FontWeight.Medium), color = c.t2)
                    LazyRow(
                        Modifier.fillMaxWidth().hang(RingRoom).focusRestorer(),
                        contentPadding = PaddingValues(horizontal = RingRoom),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        itemsIndexed(audioChoices, key = { _, lang -> "aud:${lang.code}" }) { _, lang ->
                            AudioLanguageChip(
                                lang.label,
                                selected = lang.code.equals(selectedAudio, ignoreCase = true),
                                onClick = { OttHistory.selectAudio(item, lang.code) },
                            )
                        }
                    }
                }
                OttHistory.AudioDisplayMode.SingleReadOnly, OttHistory.AudioDisplayMode.SingleWithHint -> {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(stringResource(R.string.ott_audio_language), style = textStyle(14.sp, FontWeight.Medium), color = c.t2)
                        Text(displayLanguage.orEmpty(), style = textStyle(16.sp, FontWeight.SemiBold), color = c.tx)
                        if (audioMode == OttHistory.AudioDisplayMode.SingleWithHint) {
                            Text(stringResource(R.string.ott_audio_more_hint), style = textStyle(12.sp), color = c.t2.copy(alpha = 0.78f))
                        }
                    }
                }
                OttHistory.AudioDisplayMode.Hidden -> Unit
            }
        }
        // The TV's text column is narrow: buttons that don't fit go to the next line instead of being cut (#44).
        val buttons: @Composable (@Composable RowScope.() -> Unit) -> Unit = { content ->
            if (wide) FlowRow(horizontalArrangement = Arrangement.spacedBy(if (left != null) 8.dp else 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { content() }
            else Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) { content() }
        }
        val watch: @Composable () -> Unit = {
            buttons {
                if (item.isDirectlyPlayable) RoundButton(
                    stringResource(if (starting) R.string.ott_starting else if (left != null) R.string.ott_resume else R.string.ott_watch_now), { if (!starting) { starting = true; onWatch() } },
                    Modifier.focusRequester(first).then(if (wide) Modifier else Modifier.weight(1f)), Icons.Default.PlayArrow, main = true,
                )
                if (left != null && item.isDirectlyPlayable) RoundButton(stringResource(R.string.ott_start_over), { if (!starting) { starting = true; OttHistory.forget(item); onWatch() } })
                if (wide) RoundButton(stringResource(R.string.common_back), onBack, if (item.isDirectlyPlayable) Modifier else Modifier.focusRequester(first))
            }
        }
        Column(copyMod, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            copy()
            if (!wide) watch()
            item.description?.takeIf { it.isNotBlank() }?.let { Text(it, style = textStyle(if (Jtv.isTv) 15.sp else 16.sp).copy(lineHeight = 23.sp), color = c.tx.copy(alpha = 0.76f), maxLines = if (wide) 7 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis) }
            if (item.genres.isNotEmpty()) Text(item.genres.joinToString(", "), style = textStyle(15.sp), color = c.t2)
            if (!item.isDirectlyPlayable) Text(stringResource(R.string.ott_not_directly_playable), style = textStyle(15.sp), color = c.t2)
            audioSection()
        }
        if (wide) watch()
    }
    if (wide) BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = min(maxWidth * 0.634f, maxHeight * 16f / 9f)
        val textMax = (maxWidth * 0.42f - pageGutter).coerceAtLeast(0.dp)
        OttArt(item, Modifier.align(Alignment.TopEnd).size(w, w * 9f / 16f), PaddingValues(top = 48.dp, end = pageGutter, bottom = 40.dp))
        Column(
            Modifier.align(Alignment.CenterStart).fillMaxWidth(0.54f).verticalScroll(rememberScrollState()).padding(start = pageGutter, top = 24.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) { text(Modifier.fillMaxWidth().widthIn(max = textMax)) }
    } else Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(remember(item.id) { ScrollState(0) })) {
            OttArt(item, Modifier.fillMaxWidth().aspectRatio(if (item.isPoster) 1.1f else 16f / 9f), PaddingValues(top = 48.dp, bottom = 16.dp), fullWidth = true)
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) { text(Modifier) }
            if (more.isNotEmpty()) StageHeading(stringResource(R.string.ott_more), Modifier.padding(horizontal = 16.dp))
            more.chunked(2).forEach { pair ->
                Row(Modifier.padding(horizontal = 16.dp - RingRoom, vertical = 3.dp)) {
                    pair.forEach { v -> OttCard(v, Modifier.weight(1f), more.arePosters(), {}, { onOpen(v) }) }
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
private fun FilterPanel(group: OttFilterGroup, selected: String?, onDismiss: () -> Unit, onPick: (String?) -> Unit) =
    PickPanel(group.label, listOf<Pair<String?, String>>(null to stringResource(R.string.ott_filter_all)) + group.values.map { it.key to it.label }, selected, onDismiss, onPick)

@Composable
private fun <T> PickPanel(title: String, options: List<Pair<T, String>>, current: T?, onDismiss: () -> Unit, onPick: (T) -> Unit) {
    val focus = remember { FocusRequester() }
    if (Jtv.isTv) LaunchedEffect(Unit) { withFrameNanos { }; runCatching { focus.requestFocus() } }
    StagePanel(onDismiss, title) {
        options.forEach { (v, label) -> StageLine(label, { onPick(v) }, if (v == current) Modifier.focusRequester(focus) else Modifier, current = v == current) }
    }
}
