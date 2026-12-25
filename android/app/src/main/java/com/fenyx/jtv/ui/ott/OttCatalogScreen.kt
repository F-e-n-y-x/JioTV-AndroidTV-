package com.fenyx.jtv.ui.ott

import android.content.Context
import androidx.activity.compose.BackHandler
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.tv.material3.Text
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.fenyx.jtv.R
import com.fenyx.jtv.data.OttCatalogItem
import com.fenyx.jtv.data.OttEntitlementStatus
import com.fenyx.jtv.data.OttError
import com.fenyx.jtv.data.OttFilterGroup
import com.fenyx.jtv.data.OttProvider
import com.fenyx.jtv.data.OttRepository
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.components.JtvClickable
import com.fenyx.jtv.ui.components.textStyle
import com.fenyx.jtv.ui.main.PhoneTab
import com.fenyx.jtv.ui.main.TvTabs
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private enum class OttFocusSection { TABS, PROVIDER, CATEGORY, FILTERS, CONTENT }

@Composable
fun OttCatalogScreen(
    onTab: (PhoneTab) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    onPlayItem: (OttCatalogItem, String?, Boolean, Long) -> Unit = { _, _, _, _ -> },
    ottViewModel: OttViewModel = viewModel(),
) {
    val state by ottViewModel.state.collectAsState()
    val isAvailable by ottViewModel.isAvailable.collectAsState()
    val progressContext = LocalContext.current
    val progressStore = remember(progressContext) { com.fenyx.jtv.data.OttWatchProgressStore.get(progressContext) }
    val continueWatching by progressStore.entries.collectAsState()
    val c = Jtv.colors
    val tv = Jtv.isTv
    var activeFilterDialog by remember { mutableStateOf<OttFilterGroup?>(null) }
    var focusedSection by remember { mutableStateOf(OttFocusSection.TABS) }
    val ottTabRequester = remember { FocusRequester() }
    val selectedProviderRequester = remember { FocusRequester() }
    val selectedCategoryRequester = remember { FocusRequester() }
    val contentFocusRequester = remember { FocusRequester() }
    val restoreItemRequester = remember { FocusRequester() }
    val contextKey = Pair(state.selectedProvider?.contentProviderId, state.selectedCategory?.key)
    val sectionsListState = remember(contextKey) {
        LazyListState(state.scrollIndex, state.scrollOffset)
    }
    val gridState = remember(contextKey, state.viewAllSection?.id) {
        LazyGridState(
            if (state.viewAllSection != null) 0 else state.scrollIndex,
            if (state.viewAllSection != null) 0 else state.scrollOffset,
        )
    }

    LaunchedEffect(sectionsListState, state.sections.isNotEmpty(), state.viewAllSection) {
        if (state.sections.isNotEmpty() && state.viewAllSection == null) {
            snapshotFlow { sectionsListState.firstVisibleItemIndex to sectionsListState.firstVisibleItemScrollOffset }
                .distinctUntilChanged()
                .collect { (idx, off) -> ottViewModel.updateScrollPosition(idx, off) }
        }
    }

    LaunchedEffect(gridState, state.sections.isEmpty(), state.viewAllSection) {
        if (state.sections.isEmpty() && state.viewAllSection == null) {
            snapshotFlow { gridState.firstVisibleItemIndex to gridState.firstVisibleItemScrollOffset }
                .distinctUntilChanged()
                .collect { (idx, off) -> ottViewModel.updateScrollPosition(idx, off) }
        }
    }

    DisposableEffect(Unit) {
        OttRepository.logUiEvent("stage=ott_screen_enter")
        onDispose { OttRepository.logUiEvent("stage=ott_screen_exit") }
    }

    LaunchedEffect(isAvailable) {
        if (isAvailable) {
            ottViewModel.loadProvidersIfNeeded()
        }
    }

    // Restore focus to the last selected item ONLY when returning from Details or View All.
    var wasDetailsOrViewAllOpen by remember { mutableStateOf(false) }
    LaunchedEffect(state.selectedItem, state.viewAllSection) {
        val overlayOpen = state.selectedItem != null || state.viewAllSection != null
        if (wasDetailsOrViewAllOpen && !overlayOpen && state.lastFocusedItemKey != null) {
            runCatching { restoreItemRequester.requestFocus() }
        }
        wasDetailsOrViewAllOpen = overlayOpen
    }

    // Strict viewport-driven lazy loading: load the next NOT_LOADED section only when scrolling near it.
    LaunchedEffect(sectionsListState, state.sections) {
        snapshotFlow {
            val layout = sectionsListState.layoutInfo
            layout.visibleItemsInfo.lastOrNull()?.index ?: -1
        }
            .distinctUntilChanged()
            .collect { lastVisible ->
                if (lastVisible < 0) return@collect
                val nextIndex = (lastVisible + 1).coerceAtMost(state.sections.lastIndex)
                for (i in 0..nextIndex) {
                    val sec = state.sections.getOrNull(i) ?: continue
                    if (sec.status == OttSectionStatus.NOT_LOADED) {
                        ottViewModel.ensureSectionLoaded(sec.id)
                        break
                    }
                }
            }
    }

    // Paginate grid when in View All or fallback grid mode.
    LaunchedEffect(gridState, state.items.size, state.hasMore, state.isLoadingMore, state.viewAllSection) {
        snapshotFlow {
            val layout = gridState.layoutInfo
            val lastVisible = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible to layout.totalItemsCount
        }
            .map { (last, total) -> total > 0 && last >= total - 6 }
            .distinctUntilChanged()
            .collect { nearEnd ->
                if (nearEnd && state.hasMore && !state.isLoadingMore && !state.isLoadingCatalog) {
                    ottViewModel.loadNextPage()
                }
            }
    }

    BackHandler {
        when {
            activeFilterDialog != null -> activeFilterDialog = null
            state.selectedItem != null -> {
                ottViewModel.closeDetails()
                runCatching { restoreItemRequester.requestFocus() }
            }
            state.viewAllSection != null -> {
                ottViewModel.closeViewAll()
                runCatching { restoreItemRequester.requestFocus() }
            }
            tv && focusedSection == OttFocusSection.CONTENT -> {
                val moved = if (state.categoryTabs.isNotEmpty()) {
                    runCatching { selectedCategoryRequester.requestFocus() }.isSuccess
                } else false
                if (!moved && state.providers.isNotEmpty()) {
                    if (runCatching { selectedProviderRequester.requestFocus() }.isFailure) {
                        runCatching { ottTabRequester.requestFocus() }
                    }
                } else if (!moved) {
                    runCatching { ottTabRequester.requestFocus() }
                }
            }
            tv && (focusedSection == OttFocusSection.CATEGORY || focusedSection == OttFocusSection.FILTERS) -> {
                val moved = if (state.providers.isNotEmpty()) {
                    runCatching { selectedProviderRequester.requestFocus() }.isSuccess
                } else false
                if (!moved) runCatching { ottTabRequester.requestFocus() }
            }
            tv && focusedSection == OttFocusSection.PROVIDER -> {
                if (runCatching { ottTabRequester.requestFocus() }.isFailure) onBack()
            }
            else -> onBack()
        }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(c.bg)
            .onPreviewKeyEvent { ev ->
                if (ev.type == KeyEventType.KeyDown && ev.nativeKeyEvent.repeatCount == 0) {
                    OttRepository.logUiEvent("stage=ott_key key=${ev.key} details=${state.selectedItem != null} viewAll=${state.viewAllSection != null}")
                }
                false
            },
    ) {
        if (state.selectedItem == null) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = if (tv) 28.dp else 16.dp, vertical = if (tv) 16.dp else 12.dp),
            ) {
                // Header matching MainScreen / GuideScreen
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            stringResource(R.string.nav_ott),
                            style = textStyle(if (tv) 22.sp else 20.sp, FontWeight.Bold),
                            color = c.tx,
                        )
                        if (state.isRefreshingInBackground) {
                            Text(stringResource(R.string.ott_updating), style = textStyle(12.sp), color = c.t2)
                        }
                    }
                    if (tv) {
                        TvTabs(
                            null,
                            onTab,
                            Modifier.onFocusChanged {
                                if (it.hasFocus) {
                                    focusedSection = OttFocusSection.TABS
                                    OttRepository.logUiEvent("stage=focus_section section=tabs")
                                }
                            },
                            selectedFocusRequester = ottTabRequester,
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))

                if (state.isLoadingProviders && state.providers.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(modifier = Modifier.size(32.dp), color = c.acc, strokeWidth = 2.5.dp)
                            Spacer(Modifier.height(10.dp))
                            Text(stringResource(R.string.ott_loading_providers), style = textStyle(14.sp), color = c.t2)
                        }
                    }
                    return@Column
                }

                if (state.providers.isNotEmpty() && state.viewAllSection == null) {
                    ProviderRow(
                        providers = state.providers,
                        selected = state.selectedProvider,
                        selectedRequester = selectedProviderRequester,
                        onSectionFocused = { focusedSection = OttFocusSection.PROVIDER },
                        onSelect = { ottViewModel.selectProvider(it) },
                    )
                    Spacer(Modifier.height(8.dp))
                }

                if (state.viewAllSection != null) {
                    Row(
                        Modifier.fillMaxWidth().focusGroup(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        JtvClickable(
                            onClick = { ottViewModel.closeViewAll() },
                            container = c.s1,
                            focusedContainer = c.inv,
                            modifier = Modifier.height(36.dp),
                        ) { focused ->
                            Row(
                                Modifier.align(Alignment.Center).padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.ArrowBack,
                                    contentDescription = stringResource(R.string.common_back),
                                    tint = if (focused) c.invTx else c.tx,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    stringResource(R.string.common_back),
                                    style = textStyle(13.sp, FontWeight.SemiBold),
                                    color = if (focused) c.invTx else c.tx,
                                )
                            }
                        }
                        Text(
                            "${state.selectedProvider?.name ?: ""} · ${state.viewAllSection!!.title}".trim(' ', '·'),
                            style = textStyle(17.sp, FontWeight.Bold),
                            color = c.tx,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                } else if (state.categoryTabs.isNotEmpty() || state.filters.isNotEmpty()) {
                    if (state.categoryTabs.isNotEmpty()) {
                        CategoryTabRow(
                            tabs = state.categoryTabs,
                            selected = state.selectedCategory,
                            selectedRequester = selectedCategoryRequester,
                            onSectionFocused = { focusedSection = OttFocusSection.CATEGORY },
                            onSelect = { ottViewModel.selectCategory(it) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    if (state.filters.isNotEmpty()) {
                        if (state.categoryTabs.isNotEmpty()) Spacer(Modifier.height(6.dp))
                        FilterRow(
                            filters = state.filters,
                            selected = state.selectedFilters,
                            onSectionFocused = { focusedSection = OttFocusSection.FILTERS },
                            onClickFilter = { activeFilterDialog = it },
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                }

                if (state.usedFallbackFilter) {
                    Text(
                        stringResource(R.string.ott_fallback_filter_notice),
                        style = textStyle(12.sp),
                        color = c.t2,
                    )
                    Spacer(Modifier.height(6.dp))
                }

                Box(Modifier.weight(1f).fillMaxWidth()) {
                    val showGrid = state.viewAllSection != null || state.sections.isEmpty()
                    when {
                        state.isLoadingCatalog -> {
                            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    CircularProgressIndicator(modifier = Modifier.size(32.dp), color = c.acc, strokeWidth = 2.5.dp)
                                    Spacer(Modifier.height(10.dp))
                                    Text(stringResource(R.string.ott_loading_catalogue), style = textStyle(14.sp), color = c.t2)
                                }
                            }
                        }
                        state.error != null && state.sections.isEmpty() && state.items.isEmpty() -> {
                            OttErrorState(
                                error = state.error!!,
                                onRetry = { ottViewModel.retry() },
                            )
                        }
                        state.providers.isEmpty() -> {
                            OttEmptyState(
                                title = stringResource(R.string.ott_no_providers_title),
                                subtitle = stringResource(R.string.ott_no_providers_subtitle),
                                onRetry = { ottViewModel.retry() },
                            )
                        }
                        state.sections.isEmpty() && state.items.isEmpty() -> {
                            val msg = if (state.unsupportedCount > 0) {
                                pluralStringResource(R.plurals.ott_no_supported_items, state.unsupportedCount, state.unsupportedCount)
                            } else {
                                stringResource(R.string.ott_no_items_title)
                            }
                            OttEmptyState(
                                title = msg,
                                subtitle = stringResource(R.string.ott_no_items_subtitle),
                                onRetry = { ottViewModel.retry() },
                            )
                        }
                        !showGrid -> {
                            LazyColumn(
                                state = sectionsListState,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .focusRequester(contentFocusRequester)
                                    .onFocusChanged {
                                        if (it.hasFocus) {
                                            focusedSection = OttFocusSection.CONTENT
                                            OttRepository.logUiEvent("stage=focus_section section=sections")
                                        }
                                    },
                                contentPadding = PaddingValues(bottom = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                if (continueWatching.isNotEmpty()) {
                                    item(key = "continue_watching") {
                                        ContinueWatchingRow(
                                            entries = continueWatching,
                                            cardWidth = if (tv) 160.dp else 148.dp,
                                            onResume = { entry ->
                                                onPlayItem(
                                                    entry.toCatalogItem(),
                                                    entry.selectedAudioLanguage,
                                                    false,
                                                    entry.positionMs,
                                                )
                                            },
                                            onRemove = { entry ->
                                                progressStore.remove(entry.compositeKey)
                                            },
                                        )
                                    }
                                }
                                items(state.sections, key = { it.id }) { section ->
                                    OttSectionRow(
                                        section = section,
                                        cardWidth = if (tv) 104.dp else 96.dp,
                                        lastFocusedKey = state.lastFocusedItemKey,
                                        restoreRequester = restoreItemRequester,
                                        onEnsureLoaded = { ottViewModel.ensureSectionLoaded(section.id) },
                                        onRetrySection = { ottViewModel.retrySection(section.id) },
                                        onItemClick = { ottViewModel.openDetails(it) },
                                        onItemFocused = { ottViewModel.markFocusedItem(it) },
                                        onViewAll = { ottViewModel.openViewAll(section) },
                                    )
                                }
                                if (state.isLoadingMoreSections) {
                                    item {
                                        Box(
                                            Modifier.fillMaxWidth().padding(vertical = 10.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            CircularProgressIndicator(modifier = Modifier.size(24.dp), color = c.acc, strokeWidth = 2.dp)
                                        }
                                    }
                                }
                            }
                        }
                        else -> {
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(if (tv) 108.dp else 98.dp),
                                state = gridState,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .focusRequester(contentFocusRequester)
                                    .onFocusChanged {
                                        if (it.hasFocus) {
                                            focusedSection = OttFocusSection.CONTENT
                                            OttRepository.logUiEvent("stage=focus_section section=grid")
                                        }
                                    },
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                items(
                                    items = state.items,
                                    key = { OttController.itemKey(it) },
                                ) { item ->
                                    val isRestoreTarget = OttController.itemKey(item) == state.lastFocusedItemKey
                                    CatalogArtworkCard(
                                        item = item,
                                        modifier = if (isRestoreTarget) Modifier.fillMaxWidth().focusRequester(restoreItemRequester)
                                        else Modifier.fillMaxWidth(),
                                        onFocused = { ottViewModel.markFocusedItem(item) },
                                        onClick = { ottViewModel.openDetails(item) },
                                    )
                                }

                                if (state.isLoadingMore) {
                                    item(span = { GridItemSpan(maxLineSpan) }) {
                                        Box(
                                            Modifier.fillMaxWidth().padding(vertical = 12.dp),
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            CircularProgressIndicator(modifier = Modifier.size(26.dp), color = c.acc, strokeWidth = 2.dp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // Enhanced full-screen details overlay (TV-friendly, gradient artwork, real metadata, More Like This)
        state.selectedItem?.let { item ->
            val related = remember(item, state.sections, state.items) {
                ottViewModel.moreLikeThisFor(item)
            }
            OttDetailsOverlay(
                item = item,
                provider = state.selectedProvider,
                relatedItems = related,
                savedProgress = progressStore.getEntry(item),
                learnedLanguages = progressStore.getLearnedLanguages(item),
                metadata = state.selectedItemMetadata,
                isLoadingMetadata = state.isLoadingMetadata,
                onRefreshMetadataForTrailer = { ottViewModel.refreshMetadataForTrailer(item) },
                onWatchNow = { lang, fromBeginning, resumeMs -> onPlayItem(item, lang, fromBeginning, resumeMs) },
                onSelectRelated = { ottViewModel.openDetails(it) },
                onBack = {
                    ottViewModel.closeDetails()
                    runCatching { restoreItemRequester.requestFocus() }
                },
            )
        }
    }

    activeFilterDialog?.let { group ->
        FilterSelectionDialog(
            group = group,
            selectedKey = state.selectedFilters[group.filterName],
            onSelect = { key ->
                ottViewModel.selectFilter(group.filterName, key)
                activeFilterDialog = null
            },
            onDismiss = { activeFilterDialog = null },
        )
    }
}

@Composable
private fun ProviderRow(
    providers: List<OttProvider>,
    selected: OttProvider?,
    selectedRequester: FocusRequester,
    onSectionFocused: () -> Unit,
    onSelect: (OttProvider) -> Unit,
) {
    val c = Jtv.colors
    val confirmed = remember(providers) {
        providers.filter {
            it.entitlementStatus == OttEntitlementStatus.CONFIRMED_ACTIVE ||
                it.entitlementStatus == OttEntitlementStatus.ACCOUNT_PLAN_DETECTED
        }
    }
    val unconfirmed = remember(providers) {
        providers.filter {
            it.entitlementStatus != OttEntitlementStatus.CONFIRMED_ACTIVE &&
                it.entitlementStatus != OttEntitlementStatus.ACCOUNT_PLAN_DETECTED
        }
    }
    val ordered = remember(confirmed, unconfirmed) { confirmed + unconfirmed }

    LazyRow(
        modifier = Modifier
            .fillMaxWidth()
            .onFocusChanged {
                if (it.hasFocus) {
                    onSectionFocused()
                    OttRepository.logUiEvent("stage=focus_section section=providers")
                }
            },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(ordered, key = { "${it.entitlementId}:${it.contentProviderId ?: "u"}" }) { provider ->
            val isSelected = selected?.let { sel ->
                val selCid = sel.contentProviderId?.takeIf { it.isNotBlank() }
                val provCid = provider.contentProviderId?.takeIf { it.isNotBlank() }
                if (selCid != null && provCid != null) selCid == provCid else sel.entitlementId == provider.entitlementId
            } ?: false
            val statusLabel = stringResource(
                when (provider.entitlementStatus) {
                    OttEntitlementStatus.CONFIRMED_ACTIVE -> R.string.ott_status_active
                    OttEntitlementStatus.ACCOUNT_PLAN_DETECTED -> R.string.ott_status_plan
                    OttEntitlementStatus.TOKEN_INFERRED -> R.string.ott_status_token
                    OttEntitlementStatus.PURCHASABLE_OR_LEGACY -> R.string.ott_status_unconfirmed
                    OttEntitlementStatus.UNKNOWN -> R.string.ott_status_unknown
                },
            )
            val interaction = remember { MutableInteractionSource() }
            val isFocused by interaction.collectIsFocusedAsState()
            val pillShape = RoundedCornerShape(8.dp)
            JtvClickable(
                onClick = { onSelect(provider) },
                shape = pillShape,
                container = if (isSelected) c.s2 else c.s1,
                focusedContainer = c.inv,
                interactionSource = interaction,
                modifier = Modifier
                    .height(42.dp)
                    .then(if (isSelected) Modifier.focusRequester(selectedRequester) else Modifier)
                    .then(if (isFocused) Modifier.border(1.5.dp, c.acc, pillShape) else Modifier),
            ) { focused ->
                val fg = if (focused) c.invTx else if (isSelected) c.acc else c.tx
                val fg2 = if (focused) c.invTx.copy(alpha = 0.75f) else c.t2
                Row(
                    Modifier.align(Alignment.CenterStart).padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!provider.imageUrl.isNullOrBlank()) {
                        AsyncImage(
                            model = provider.imageUrl,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp).clip(RoundedCornerShape(4.dp)),
                            contentScale = ContentScale.Fit,
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(provider.name, style = textStyle(14.sp, FontWeight.SemiBold), color = fg, maxLines = 1)
                    Spacer(Modifier.width(6.dp))
                    Text(
                        when {
                            provider.isResolved -> statusLabel
                            provider.isBrowsable -> stringResource(R.string.ott_provider_multiple)
                            else -> stringResource(R.string.ott_provider_unavailable)
                        },
                        style = textStyle(11.sp),
                        color = if (
                            (provider.entitlementStatus == OttEntitlementStatus.CONFIRMED_ACTIVE ||
                                provider.entitlementStatus == OttEntitlementStatus.ACCOUNT_PLAN_DETECTED) &&
                            !focused
                        ) c.acc else fg2,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun CategoryTabRow(
    tabs: List<OttCategoryTab>,
    selected: OttCategoryTab?,
    selectedRequester: FocusRequester,
    onSectionFocused: () -> Unit,
    onSelect: (OttCategoryTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val c = Jtv.colors
    LazyRow(
        modifier = modifier.onFocusChanged {
            if (it.hasFocus) {
                onSectionFocused()
                OttRepository.logUiEvent("stage=focus_section section=categories")
            }
        },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(tabs, key = { "${it.filterName ?: ""}:${it.key ?: "all"}" }) { tab ->
            val isSelected = selected?.key == tab.key
            val interaction = remember { MutableInteractionSource() }
            val isFocused by interaction.collectIsFocusedAsState()
            val pillShape = RoundedCornerShape(8.dp)
            JtvClickable(
                onClick = { onSelect(tab) },
                shape = pillShape,
                container = if (isSelected) c.s2 else c.s1,
                focusedContainer = c.inv,
                interactionSource = interaction,
                modifier = Modifier
                    .height(36.dp)
                    .then(if (isSelected) Modifier.focusRequester(selectedRequester) else Modifier)
                    .then(if (isFocused) Modifier.border(1.5.dp, c.acc, pillShape) else Modifier),
            ) { focused ->
                val fg = if (focused) c.invTx else if (isSelected) c.acc else c.tx
                val label = if (tab.key == null) stringResource(R.string.ott_all_content) else tab.label
                Text(
                    label,
                    style = textStyle(13.sp, if (isSelected) FontWeight.Bold else FontWeight.Medium),
                    color = fg,
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 14.dp),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun FilterRow(
    filters: List<OttFilterGroup>,
    selected: Map<String, String>,
    onSectionFocused: () -> Unit,
    onClickFilter: (OttFilterGroup) -> Unit,
) {
    val c = Jtv.colors
    val allLabel = stringResource(R.string.ott_filter_all)
    LazyRow(
        modifier = Modifier.onFocusChanged {
            if (it.hasFocus) {
                onSectionFocused()
                OttRepository.logUiEvent("stage=focus_section section=filters")
            }
        },
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items(filters, key = { it.filterName }) { group ->
            val selKey = selected[group.filterName]
            val selLabel = group.values.firstOrNull { it.key == selKey }?.label ?: allLabel
            val active = selKey != null
            val interaction = remember { MutableInteractionSource() }
            val isFocused by interaction.collectIsFocusedAsState()
            val pillShape = RoundedCornerShape(8.dp)
            JtvClickable(
                onClick = { onClickFilter(group) },
                shape = pillShape,
                container = if (active) c.s2 else c.s1,
                focusedContainer = c.inv,
                interactionSource = interaction,
                modifier = Modifier
                    .height(36.dp)
                    .then(if (isFocused) Modifier.border(1.5.dp, c.acc, pillShape) else Modifier),
            ) { focused ->
                val fg = if (focused) c.invTx else if (active) c.acc else c.tx
                Text(
                    stringResource(R.string.ott_filter_chip, group.filterName, selLabel),
                    style = textStyle(13.sp, if (active) FontWeight.SemiBold else FontWeight.Normal),
                    color = fg,
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 12.dp),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun OttSectionRow(
    section: OttSection,
    cardWidth: Dp,
    lastFocusedKey: String?,
    restoreRequester: FocusRequester,
    onEnsureLoaded: () -> Unit,
    onRetrySection: () -> Unit,
    onItemClick: (OttCatalogItem) -> Unit,
    onItemFocused: (OttCatalogItem) -> Unit,
    onViewAll: () -> Unit,
) {
    val c = Jtv.colors
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                section.title,
                style = textStyle(15.sp, FontWeight.Bold),
                color = c.tx,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (section.status == OttSectionStatus.LOADED && section.items.isNotEmpty()) {
                JtvClickable(
                    onClick = onViewAll,
                    container = c.s1,
                    focusedContainer = c.inv,
                    modifier = Modifier.height(28.dp),
                ) { focused ->
                    Text(
                        stringResource(R.string.ott_view_all),
                        style = textStyle(12.sp, FontWeight.SemiBold),
                        color = if (focused) c.invTx else c.t2,
                        modifier = Modifier.align(Alignment.Center).padding(horizontal = 12.dp),
                    )
                }
            }
        }
        when (section.status) {
            OttSectionStatus.NOT_LOADED, OttSectionStatus.LOADING -> {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    repeat(5) {
                        Box(
                            Modifier
                                .width(cardWidth)
                                .aspectRatio(2f / 3f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(c.s1),
                        )
                    }
                }
            }
            OttSectionStatus.EMPTY -> {
                Text(
                    stringResource(R.string.ott_section_empty),
                    style = textStyle(13.sp),
                    color = c.t2,
                    modifier = Modifier.padding(vertical = 12.dp, horizontal = 4.dp),
                )
            }
            OttSectionStatus.ERROR -> {
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        stringResource(R.string.ott_section_error, section.title),
                        style = textStyle(13.sp),
                        color = c.t2,
                    )
                    JtvClickable(
                        onClick = onRetrySection,
                        container = c.s2,
                        focusedContainer = c.inv,
                        modifier = Modifier.height(30.dp),
                    ) { focused ->
                        Text(
                            stringResource(R.string.ott_retry),
                            style = textStyle(12.sp, FontWeight.SemiBold),
                            color = if (focused) c.invTx else c.tx,
                            modifier = Modifier.align(Alignment.Center).padding(horizontal = 12.dp),
                        )
                    }
                }
            }
            OttSectionStatus.LOADED -> {
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(section.items, key = { OttController.itemKey(it) }) { item ->
                        val isRestoreTarget = OttController.itemKey(item) == lastFocusedKey
                        CatalogArtworkCard(
                            item = item,
                            modifier = Modifier
                                .width(cardWidth)
                                .then(if (isRestoreTarget) Modifier.focusRequester(restoreRequester) else Modifier),
                            onFocused = { onItemFocused(item) },
                            onClick = { onItemClick(item) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun CatalogArtworkCard(
    item: OttCatalogItem,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onFocused: () -> Unit = {},
) {
    val c = Jtv.colors
    val ctx = LocalContext.current
    val cardPx = with(LocalDensity.current) { 112.dp.roundToPx() to 168.dp.roundToPx() }
    val displayImage = item.imageUrl ?: item.landscapeImageUrl
    val imageRequest = remember(displayImage, cardPx) {
        displayImage?.let {
            ImageRequest.Builder(ctx).data(it).size(cardPx.first, cardPx.second).crossfade(false).build()
        }
    }
    JtvClickable(
        onClick = onClick,
        container = c.s1,
        focusedContainer = c.inv,
        focusedScale = 1.04f,
        shape = RoundedCornerShape(8.dp),
        modifier = modifier.onFocusChanged { if (it.isFocused) onFocused() },
    ) { focused ->
        val fg = if (focused) c.invTx else c.tx
        val fg2 = if (focused) c.invTx.copy(alpha = 0.75f) else c.t2
        Column(
            Modifier
                .fillMaxWidth()
                .then(
                    if (focused) Modifier.border(1.5.dp, c.acc, RoundedCornerShape(8.dp))
                    else Modifier
                )
                .padding(4.dp)
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .aspectRatio(2f / 3f)
                    .clip(RoundedCornerShape(6.dp))
                    .background(c.s2),
                contentAlignment = Alignment.Center,
            ) {
                if (imageRequest != null) {
                    AsyncImage(
                        model = imageRequest,
                        contentDescription = item.title,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop,
                    )
                } else {
                    Text(
                        item.title.take(2).uppercase(),
                        style = textStyle(16.sp, FontWeight.Bold),
                        color = fg2,
                    )
                }
            }
            Spacer(Modifier.height(5.dp))
            Text(
                item.title,
                style = textStyle(12.sp, FontWeight.SemiBold),
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = item.releaseYear ?: item.subtitle?.takeIf { it.isNotBlank() }
            if (!meta.isNullOrBlank()) {
                Text(
                    meta,
                    style = textStyle(10.sp),
                    color = fg2,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun ContinueWatchingRow(
    entries: List<com.fenyx.jtv.data.OttWatchProgressEntry>,
    cardWidth: Dp,
    onResume: (com.fenyx.jtv.data.OttWatchProgressEntry) -> Unit,
    onRemove: (com.fenyx.jtv.data.OttWatchProgressEntry) -> Unit,
) {
    val c = Jtv.colors
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(R.string.ott_continue_watching),
            style = textStyle(15.sp, FontWeight.Bold),
            color = c.tx,
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(end = 12.dp),
        ) {
            items(entries, key = { it.compositeKey }) { entry ->
                Column(Modifier.width(cardWidth), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    JtvClickable(
                        onClick = { onResume(entry) },
                        container = c.s2,
                        focusedContainer = c.inv,
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(8.dp))
                            .border(1.dp, c.line, RoundedCornerShape(8.dp)),
                    ) { focused ->
                        Box(Modifier.fillMaxSize()) {
                            if (!entry.imageUrl.isNullOrBlank()) {
                                AsyncImage(
                                    model = entry.imageUrl,
                                    contentDescription = entry.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            Box(
                                Modifier
                                    .align(Alignment.BottomStart)
                                    .fillMaxWidth()
                                    .height(5.dp)
                                    .background(Color.Black.copy(alpha = 0.65f))
                            ) {
                                Box(
                                    Modifier
                                        .fillMaxHeight()
                                        .fillMaxWidth(entry.progressFraction.coerceIn(0.04f, 1f))
                                        .background(if (focused) c.invTx else c.acc)
                                )
                            }
                        }
                    }
                    Text(
                        entry.title,
                        style = textStyle(13.sp, FontWeight.SemiBold),
                        color = c.tx,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val remText = if (entry.remainingMs > 0L) {
                            stringResource(R.string.ott_remaining_short, com.fenyx.jtv.data.OttWatchProgressStore.formatDurationShort(entry.remainingMs))
                        } else {
                            com.fenyx.jtv.data.OttWatchProgressStore.formatResumeTimestamp(entry.positionMs)
                        }
                        Text(
                            remText,
                            style = textStyle(11.sp),
                            color = c.t2,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Spacer(Modifier.width(6.dp))
                        JtvClickable(
                            onClick = { onRemove(entry) },
                            container = c.s2.copy(alpha = 0.65f),
                            focusedContainer = c.inv,
                            modifier = Modifier.heightIn(min = 26.dp).clip(RoundedCornerShape(6.dp)),
                        ) { focused ->
                            Text(
                                stringResource(R.string.ott_remove_from_continue),
                                style = textStyle(10.sp, FontWeight.SemiBold),
                                color = if (focused) c.invTx else c.t2,
                                modifier = Modifier.align(Alignment.Center).padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OttDetailsOverlay(
    item: OttCatalogItem,
    provider: OttProvider?,
    relatedItems: List<OttCatalogItem>,
    savedProgress: com.fenyx.jtv.data.OttWatchProgressEntry? = null,
    learnedLanguages: List<com.fenyx.jtv.data.OttAudioLanguage> = emptyList(),
    metadata: com.fenyx.jtv.data.OttContentMetadata? = null,
    isLoadingMetadata: Boolean = false,
    onRefreshMetadataForTrailer: () -> Unit = {},
    onWatchNow: (String?, Boolean, Long) -> Unit,
    onSelectRelated: (OttCatalogItem) -> Unit,
    onBack: () -> Unit,
) {
    val c = Jtv.colors
    val tv = Jtv.isTv
    val context = LocalContext.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val isTablet = Jtv.form == com.fenyx.jtv.theme.FormFactor.Tablet
    val watchFocusRequester = remember { FocusRequester() }
    val muteFocusRequester = remember { FocusRequester() }
    val backFocusRequester = remember { FocusRequester() }
    val relatedRowFocusRequester = remember { FocusRequester() }
    val scrollState = rememberScrollState()
    val coroutineScope = rememberCoroutineScope()
    val titleKey = "${item.providerId}:${item.id}"
    val heroArtwork = metadata?.bannerUrl ?: item.landscapeImageUrl ?: item.imageUrl
    val trailerUrl = metadata?.trailerUrls?.urlFor(isTv = tv, isTablet = isTablet)
    var launchingPlayback by remember(item.id) { mutableStateOf(false) }
    var descExpanded by remember(item.providerId, item.id) { mutableStateOf(false) }
    var descHasOverflow by remember(item.providerId, item.id) { mutableStateOf(false) }
    var castExpanded by remember(item.providerId, item.id) { mutableStateOf(false) }
    var castHasOverflow by remember(item.providerId, item.id) { mutableStateOf(false) }

    // Single-owner trailer player controller shared across title changes so <= 1 ExoPlayer can ever exist.
    var trailerState by remember { mutableStateOf(com.fenyx.jtv.data.OttTrailerController.TrailerPlaybackState()) }
    var activeNativePlayer by remember { mutableStateOf<androidx.media3.exoplayer.ExoPlayer?>(null) }
    val trailerController = remember(context) {
        lateinit var ref: com.fenyx.jtv.data.OttTrailerController
        ref = com.fenyx.jtv.data.OttTrailerController(
            createPlayer = { url, onFirstFrame, onEnded, onError ->
                val startMs = ref.consumePendingStartPositionMs()
                val exo = androidx.media3.exoplayer.ExoPlayer.Builder(context).build()
                val listener = object : androidx.media3.common.Player.Listener {
                    override fun onRenderedFirstFrame() = onFirstFrame()
                    override fun onPlaybackStateChanged(playbackState: Int) {
                        if (playbackState == androidx.media3.common.Player.STATE_ENDED) onEnded()
                    }
                    override fun onPlayerError(error: androidx.media3.common.PlaybackException) = onError()
                }
                exo.apply {
                    // Standalone unauthenticated player: no Jio credentials, no audio focus steal while muted.
                    setAudioAttributes(androidx.media3.common.AudioAttributes.DEFAULT, false)
                    volume = 0f
                    addListener(listener)
                    setMediaItem(androidx.media3.common.MediaItem.fromUri(url))
                    if (startMs > 0L) seekTo(startMs)
                    playWhenReady = true
                    prepare()
                }
                activeNativePlayer = exo
                object : com.fenyx.jtv.data.TrailerPlayerHandle {
                    override fun setMuted(muted: Boolean) {
                        runCatching { exo.volume = if (muted) 0f else 1f }
                    }
                    override fun currentPositionMs(): Long =
                        runCatching { exo.currentPosition.coerceAtLeast(0L) }.getOrDefault(0L)
                    override fun silence() {
                        runCatching { exo.volume = 0f }
                        runCatching { exo.playWhenReady = false }
                    }
                    override fun stop() {
                        runCatching { exo.removeListener(listener) }
                        runCatching { exo.stop() }
                        runCatching { exo.clearMediaItems() }
                    }
                    override fun release() {
                        if (activeNativePlayer === exo) activeNativePlayer = null
                        runCatching { exo.release() }
                    }
                }
            },
            onStateChanged = { next -> trailerState = next },
        )
        ref
    }

    var tvViewMode by remember(titleKey) { mutableStateOf(OttTvViewMode.HERO) }

    DisposableEffect(trailerController) {
        onDispose {
            activeNativePlayer = null
            trailerController.releaseAll()
        }
    }

    LaunchedEffect(titleKey) {
        tvViewMode = OttTvViewMode.HERO
        trailerController.resetForTitle(titleKey)
    }

    // Inline trailer lifecycle state
    var lifecycleStarted by remember { mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) }
    DisposableEffect(lifecycleOwner, trailerController) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, _ ->
            val started = lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)
            lifecycleStarted = started
            if (!started) {
                if (tv) trailerController.interruptAndRelease() else trailerController.release()
            }
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    // Observable scroll-state visibility geometry on mobile/tablet; deterministic mode flag on TV.
    var viewportHeightPx by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var previewHeightPx by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val heroVisible by remember(tv) {
        androidx.compose.runtime.derivedStateOf {
            if (tv) {
                tvViewMode == OttTvViewMode.HERO
            } else if (viewportHeightPx <= 0 || previewHeightPx <= 0) {
                true
            } else {
                val top = -scrollState.value.toFloat()
                com.fenyx.jtv.data.OttContentMetadataRepository.isPreviewVisibleInViewport(
                    previewTop = top,
                    previewBottom = top + previewHeightPx.toFloat(),
                    viewportTop = 0f,
                    viewportBottom = viewportHeightPx.toFloat(),
                )
            }
        }
    }
    var trailerReplayToken by remember(titleKey) { androidx.compose.runtime.mutableIntStateOf(0) }
    var trailerRefreshAttempted by remember(titleKey) { mutableStateOf(false) }
    var muteHadFocus by remember { mutableStateOf(false) }

    fun releaseTrailerPlayer() {
        trailerController.release()
    }

    // If disk-cached metadata excluded the signed trailer URL but recorded hasTrailerHint=true,
    // perform at most one metadata refresh after the 3s preview delay to get the in-memory URL.
    LaunchedEffect(titleKey, trailerUrl, metadata?.hasTrailerHint, heroVisible, lifecycleStarted, launchingPlayback) {
        if (trailerUrl != null) return@LaunchedEffect
        if (metadata?.hasTrailerHint == true && !trailerRefreshAttempted && heroVisible && lifecycleStarted && !launchingPlayback) {
            kotlinx.coroutines.delay(com.fenyx.jtv.data.OttContentMetadataRepository.TRAILER_AUTOPLAY_DELAY_MS)
            trailerRefreshAttempted = true
            onRefreshMetadataForTrailer()
        }
    }

    val keepTrailerAlive = com.fenyx.jtv.data.OttContentMetadataRepository.shouldAutoplayTrailer(
        hasTrailerUrl = trailerUrl != null,
        isHeroVisible = heroVisible,
        isLifecycleStarted = lifecycleStarted,
        isLaunchingPlayback = launchingPlayback,
        hasEnded = trailerState.ended,
        hasFailed = trailerState.failed,
    )

    LaunchedEffect(titleKey, trailerUrl, keepTrailerAlive, trailerReplayToken) {
        if (!keepTrailerAlive || trailerUrl == null) {
            if (tv) trailerController.interruptAndRelease() else trailerController.release()
            return@LaunchedEffect
        }
        val isManualReplay = trailerReplayToken > 0
        val resumingInterrupted = tv && trailerState.interrupted && !trailerState.ended && !trailerState.failed
        if (!isManualReplay && (trailerState.ended || trailerState.failed)) return@LaunchedEffect
        if (!isManualReplay && !resumingInterrupted && trailerState.hasAutoplayed) return@LaunchedEffect
        if (!isManualReplay) {
            kotlinx.coroutines.delay(com.fenyx.jtv.data.OttContentMetadataRepository.TRAILER_AUTOPLAY_DELAY_MS)
        }
        if (!heroVisible || !lifecycleStarted || launchingPlayback) return@LaunchedEffect
        trailerController.start(
            url = trailerUrl,
            isManualReplay = isManualReplay,
            replayToken = trailerReplayToken,
            allowResumeInterrupted = tv,
        )
    }

    val trailerPlaying = trailerState.active && !trailerState.ended && !trailerState.failed
    val trailerMuted = trailerState.muted
    val muteVisible = trailerState.controlsVisible
    val tvBannerAlpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (muteVisible) 0f else 1f,
        animationSpec = androidx.compose.animation.core.tween(400),
        label = "tvBannerAlpha",
    )
    LaunchedEffect(muteVisible) {
        if (!muteVisible && muteHadFocus) {
            muteHadFocus = false
            runCatching {
                if (item.isDirectlyPlayable) watchFocusRequester.requestFocus()
                else backFocusRequester.requestFocus()
            }
        }
    }
    val videoAlpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (muteVisible) 1f else 0f,
        animationSpec = androidx.compose.animation.core.tween(350),
        label = "trailerAlpha",
    )

    LaunchedEffect(item.id) {
        launchingPlayback = false
        runCatching {
            if (item.isDirectlyPlayable) watchFocusRequester.requestFocus()
            else backFocusRequester.requestFocus()
        }
    }

    androidx.compose.foundation.layout.BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(c.bg)
            .focusGroup()
            .onSizeChanged { viewportHeightPx = it.height },
    ) {
        val compact = com.fenyx.jtv.data.OttContentMetadataRepository.isCompactDetailsLayout(
            isTv = tv,
            widthDp = maxWidth.value,
        )
        val hPad = if (tv) 32.dp else if (compact) 16.dp else 18.dp
        val collapsedMaxLines = if (compact) 3 else 4

        // Priority 1: persisted Media3 tracks, 2: catalogue audioLanguages, 3: in-memory Media3 tracks.
        val verifiedLanguages = remember(item.providerId, item.contentId, item.id, item.audioLanguages, learnedLanguages) {
            learnedLanguages.ifEmpty {
                item.audioLanguages.ifEmpty { com.fenyx.jtv.data.OttRepository.getLearnedAudioLanguages(item) }
            }
        }
        val primaryMetaLang = metadata?.primaryLanguage?.takeIf { it.isNotBlank() }
        val effectiveYear = metadata?.year?.takeIf { it.isNotBlank() }
        val effectiveRating = metadata?.maturityRating ?: item.contentRating
        val effectiveDuration = metadata?.durationText ?: item.durationText
        val effectiveGenres = metadata?.genres?.takeIf { it.isNotEmpty() } ?: item.genres
        val effectiveProvider = metadata?.provider ?: provider?.name
        val effectiveDescription = metadata?.description ?: item.description
        val directors = metadata?.directors.orEmpty()
        val cast = metadata?.cast.orEmpty()
        val eligibleResume = savedProgress?.takeIf {
            com.fenyx.jtv.data.OttWatchProgressStore.isEligibleForContinueWatching(it)
        }
        // Do NOT automatically force metadata.primaryLanguage as the playback preference.
        var selectedAudioLang by remember(item.providerId, item.id, savedProgress?.selectedAudioLanguage, verifiedLanguages) {
            mutableStateOf(
                savedProgress?.selectedAudioLanguage?.takeIf { saved ->
                    verifiedLanguages.isEmpty() || verifiedLanguages.any { it.code == saved }
                }
                    ?: verifiedLanguages.firstOrNull { it.isOriginal }?.code
                    ?: verifiedLanguages.firstOrNull()?.code
            )
        }
        // Avoid repeating a single language in both meta line and chip/Audio row.
        val metaParts = buildList {
            if (compact) effectiveYear?.let { add(it) }
            effectiveRating?.let { add(it) }
            effectiveDuration?.let { add(it) }
            if (!compact && verifiedLanguages.size > 1) {
                add(
                    androidx.compose.ui.res.pluralStringResource(
                        R.plurals.ott_languages_count,
                        verifiedLanguages.size,
                        verifiedLanguages.size,
                    )
                )
            }
            effectiveProvider?.let { add(it) }
        }.distinct()

        val downTarget = if (relatedItems.isNotEmpty()) relatedRowFocusRequester else FocusRequester.Cancel
        val primaryLabel = when {
            launchingPlayback -> stringResource(R.string.ott_starting)
            eligibleResume != null -> stringResource(
                R.string.ott_resume_from,
                com.fenyx.jtv.data.OttWatchProgressStore.formatResumeTimestamp(eligibleResume.positionMs),
            )
            else -> stringResource(R.string.ott_watch_now)
        }
        val showTrailerButton = trailerUrl != null && !trailerPlaying
        val primaryBtn: @Composable (Modifier) -> Unit = { mod ->
            JtvClickable(
                onClick = {
                    if (!launchingPlayback) {
                        launchingPlayback = true
                        releaseTrailerPlayer()
                        onWatchNow(selectedAudioLang, false, eligibleResume?.positionMs ?: -1L)
                    }
                },
                container = c.acc,
                focusedContainer = c.inv,
                modifier = mod
                    .heightIn(min = if (compact) 48.dp else 44.dp)
                    .focusRequester(watchFocusRequester)
                    .focusProperties {
                        up = if (muteVisible) muteFocusRequester else backFocusRequester
                        left = FocusRequester.Cancel
                        right = if (compact) FocusRequester.Cancel else backFocusRequester
                        down = downTarget
                    },
            ) { focused ->
                Row(
                    Modifier.align(Alignment.Center).padding(horizontal = if (compact) 14.dp else 20.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (launchingPlayback) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = if (focused) c.invTx else c.accTx,
                            strokeWidth = 2.dp,
                        )
                    } else {
                        Icon(
                            Icons.Filled.PlayArrow,
                            contentDescription = null,
                            tint = if (focused) c.invTx else c.accTx,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Text(
                        primaryLabel,
                        style = textStyle(14.sp, FontWeight.Bold),
                        color = if (focused) c.invTx else c.accTx,
                        maxLines = if (compact) 2 else 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
        val restartBtn: @Composable (Modifier) -> Unit = { mod ->
            JtvClickable(
                onClick = {
                    if (!launchingPlayback) {
                        launchingPlayback = true
                        releaseTrailerPlayer()
                        onWatchNow(selectedAudioLang, true, -1L)
                    }
                },
                container = c.s2,
                focusedContainer = c.inv,
                modifier = mod.heightIn(min = 44.dp),
            ) { focused ->
                Text(
                    stringResource(R.string.ott_play_from_beginning),
                    style = textStyle(13.sp, FontWeight.SemiBold),
                    color = if (focused) c.invTx else c.tx,
                    maxLines = if (compact) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = if (compact) 14.dp else 16.dp, vertical = 10.dp),
                )
            }
        }
        val backBtn: @Composable (Modifier) -> Unit = { mod ->
            JtvClickable(
                onClick = {
                    releaseTrailerPlayer()
                    onBack()
                },
                container = c.s2,
                focusedContainer = c.inv,
                modifier = mod
                    .heightIn(min = 44.dp)
                    .focusRequester(backFocusRequester)
                    .focusProperties {
                        up = FocusRequester.Cancel
                        left = if (!compact && item.isDirectlyPlayable) watchFocusRequester else FocusRequester.Cancel
                        right = FocusRequester.Cancel
                        down = if (muteVisible) muteFocusRequester else downTarget
                    },
            ) { focused ->
                Text(
                    stringResource(R.string.common_back),
                    style = textStyle(14.sp, FontWeight.SemiBold),
                    color = if (focused) c.invTx else c.tx,
                    maxLines = 1,
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 20.dp, vertical = 10.dp),
                )
            }
        }
        val trailerBtn: @Composable (Modifier) -> Unit = { mod ->
            JtvClickable(
                onClick = {
                    trailerController.prepareReplay()
                    trailerReplayToken++
                    if (scrollState.value > 0) {
                        coroutineScope.launch { scrollState.animateScrollTo(0) }
                    }
                },
                container = c.s2,
                focusedContainer = c.inv,
                modifier = mod.heightIn(min = 44.dp),
            ) { focused ->
                Text(
                    stringResource(if (trailerState.ended || trailerReplayToken > 0) R.string.ott_trailer_replay else R.string.ott_watch_trailer),
                    style = textStyle(13.sp, FontWeight.SemiBold),
                    color = if (focused) c.invTx else c.tx,
                    maxLines = if (compact) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = if (compact) 14.dp else 16.dp, vertical = 10.dp),
                )
            }
        }
        val muteButton: @Composable (Modifier) -> Unit = { mod ->
            val muteLabel = stringResource(if (trailerMuted) R.string.ott_trailer_unmute else R.string.ott_trailer_mute)
            JtvClickable(
                onClick = { trailerController.setMuted(!trailerMuted) },
                container = Color.Black.copy(alpha = 0.58f),
                focusedContainer = c.inv,
                shape = androidx.compose.foundation.shape.CircleShape,
                modifier = mod
                    .size(48.dp)
                    .focusRequester(muteFocusRequester)
                    .onFocusChanged { muteHadFocus = it.hasFocus }
                    .focusProperties {
                        up = if (tv) FocusRequester.Cancel else backFocusRequester
                        down = if (item.isDirectlyPlayable) watchFocusRequester
                            else if (relatedItems.isNotEmpty()) relatedRowFocusRequester else FocusRequester.Cancel
                        left = FocusRequester.Cancel
                        right = FocusRequester.Cancel
                    },
            ) { focused ->
                Box(
                    Modifier
                        .fillMaxSize()
                        .border(
                            width = if (focused) 2.dp else 1.dp,
                            color = if (focused) c.acc else Color.White.copy(alpha = 0.45f),
                            shape = androidx.compose.foundation.shape.CircleShape,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    SpeakerIcon(
                        muted = trailerMuted,
                        tint = if (focused) c.invTx else Color.White,
                        contentDescription = muteLabel,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        val metaRowContent: @Composable () -> Unit = {
            if (metaParts.isNotEmpty() || isLoadingMetadata) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (metaParts.isNotEmpty()) {
                        Text(
                            metaParts.joinToString("  ·  "),
                            style = textStyle(13.sp, FontWeight.SemiBold),
                            color = c.acc,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    }
                    if (isLoadingMetadata) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(12.dp),
                            color = c.t2,
                            strokeWidth = 1.5.dp,
                        )
                    }
                }
            }
        }
        val audioSectionContent: @Composable () -> Unit = {
            if (verifiedLanguages.isNotEmpty()) {
                Text(
                    stringResource(R.string.ott_audio_languages),
                    style = textStyle(12.sp, FontWeight.SemiBold),
                    color = c.t2,
                )
                Spacer(Modifier.height(6.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(verifiedLanguages, key = { it.code }) { lang ->
                        val isSelected = lang.code == selectedAudioLang
                        val chipLabel = if (lang.isOriginal) {
                            stringResource(R.string.ott_audio_original, lang.label)
                        } else {
                            lang.label
                        }
                        JtvClickable(
                            onClick = { selectedAudioLang = lang.code },
                            container = if (isSelected) c.acc else c.s2,
                            focusedContainer = c.inv,
                            modifier = Modifier.heightIn(min = 34.dp),
                        ) { focused ->
                            Text(
                                chipLabel,
                                style = textStyle(12.sp, if (isSelected) FontWeight.Bold else FontWeight.Medium),
                                color = if (focused) c.invTx else if (isSelected) c.accTx else c.tx,
                                maxLines = 1,
                                modifier = Modifier.align(Alignment.Center).padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    }
                }
            } else if (com.fenyx.jtv.data.OttContentMetadataRepository.shouldShowPrimaryAudioNote(verifiedLanguages.size, primaryMetaLang)) {
                Text(
                    stringResource(R.string.ott_audio_primary, primaryMetaLang!!),
                    style = textStyle(12.sp, FontWeight.SemiBold),
                    color = c.t2,
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        Icons.Filled.Info,
                        contentDescription = null,
                        tint = c.t3,
                        modifier = Modifier.size(14.dp).padding(top = 1.dp),
                    )
                    Text(
                        stringResource(R.string.ott_audio_primary_note),
                        style = textStyle(11.sp),
                        color = c.t3,
                    )
                }
            } else {
                Text(
                    stringResource(R.string.ott_audio_languages),
                    style = textStyle(12.sp, FontWeight.SemiBold),
                    color = c.t2,
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.ott_audio_during_playback),
                    style = textStyle(12.sp),
                    color = c.t3,
                )
            }
        }
        val progressSectionContent: @Composable (com.fenyx.jtv.data.OttWatchProgressEntry) -> Unit = { resume ->
            val watchedStr = com.fenyx.jtv.data.OttWatchProgressStore.formatDurationShort(resume.positionMs)
            val progressLabel = if (resume.remainingMs > 0L) {
                val remStr = com.fenyx.jtv.data.OttWatchProgressStore.formatDurationShort(resume.remainingMs)
                stringResource(R.string.ott_watched_remaining, watchedStr, remStr)
            } else {
                stringResource(R.string.ott_watched_only, watchedStr)
            }
            Text(progressLabel, style = textStyle(12.sp, FontWeight.SemiBold), color = c.t2)
            if (resume.durationMs > 0L) {
                Spacer(Modifier.height(5.dp))
                Box(
                    Modifier
                        .fillMaxWidth(if (compact) 1f else 0.75f)
                        .height(5.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(c.s2)
                ) {
                    Box(
                        Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(resume.progressFraction.coerceIn(0.03f, 1f))
                            .background(c.acc)
                    )
                }
            }
        }
        val descriptionSectionContent: @Composable () -> Unit = {
            if (!effectiveDescription.isNullOrBlank()) {
                Text(
                    effectiveDescription,
                    style = textStyle(14.sp),
                    color = c.t2,
                    maxLines = if (descExpanded) Int.MAX_VALUE else collapsedMaxLines,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { res ->
                        if (!descExpanded) descHasOverflow = res.hasVisualOverflow
                    },
                )
                if (descHasOverflow || descExpanded) {
                    Spacer(Modifier.height(4.dp))
                    JtvClickable(
                        onClick = { descExpanded = !descExpanded },
                        container = Color.Transparent,
                        focusedContainer = c.inv,
                        modifier = Modifier.heightIn(min = 28.dp),
                    ) { focused ->
                        Text(
                            stringResource(if (descExpanded) R.string.ott_show_less else R.string.ott_read_more),
                            style = textStyle(12.sp, FontWeight.SemiBold),
                            color = if (focused) c.invTx else c.acc,
                            modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }
        val creditsSectionContent: @Composable () -> Unit = {
            if (directors.isNotEmpty()) {
                Text(
                    stringResource(
                        if (directors.size == 1) R.string.ott_director else R.string.ott_directors,
                        directors.joinToString(", "),
                    ),
                    style = textStyle(12.sp),
                    color = c.t2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (cast.isNotEmpty()) {
                if (directors.isNotEmpty()) Spacer(Modifier.height(4.dp))
                Text(
                    stringResource(R.string.ott_cast, cast.joinToString(", ")),
                    style = textStyle(12.sp),
                    color = c.t2,
                    maxLines = if (castExpanded) Int.MAX_VALUE else 2,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { res -> if (!castExpanded) castHasOverflow = res.hasVisualOverflow },
                )
                if (castHasOverflow || castExpanded) {
                    Spacer(Modifier.height(2.dp))
                    JtvClickable(
                        onClick = { castExpanded = !castExpanded },
                        container = Color.Transparent,
                        focusedContainer = c.inv,
                        modifier = Modifier.heightIn(min = 26.dp),
                    ) { focused ->
                        Text(
                            stringResource(if (castExpanded) R.string.ott_show_less else R.string.ott_read_more),
                            style = textStyle(11.sp, FontWeight.SemiBold),
                            color = if (focused) c.invTx else c.acc,
                            modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 4.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }

        if (tv) {
            OttTvDetailsLayout(
                item = item,
                viewMode = tvViewMode,
                onChangeViewMode = { next ->
                    if (next == OttTvViewMode.RECOMMENDATIONS) {
                        trailerController.interruptAndRelease()
                    }
                    tvViewMode = next
                },
                heroArtwork = heroArtwork,
                trailerPlayer = activeNativePlayer,
                bannerAlpha = tvBannerAlpha,
                muteVisible = muteVisible,
                hasTrailer = trailerUrl != null,
                trailerUiState = trailerState.uiState,
                launchingPlayback = launchingPlayback,
                isLoadingMetadata = isLoadingMetadata,
                metadata = metadata,
                effectiveYear = effectiveYear,
                effectiveRating = effectiveRating,
                effectiveDuration = effectiveDuration,
                effectiveProvider = effectiveProvider,
                effectiveGenres = effectiveGenres,
                effectiveDescription = effectiveDescription,
                directors = directors,
                cast = cast,
                verifiedLanguages = verifiedLanguages,
                primaryMetaLang = primaryMetaLang,
                selectedAudioLang = selectedAudioLang,
                onSelectAudioLang = { selectedAudioLang = it },
                eligibleResume = eligibleResume,
                relatedItems = relatedItems,
                watchFocusRequester = watchFocusRequester,
                muteFocusRequester = muteFocusRequester,
                backFocusRequester = backFocusRequester,
                relatedRowFocusRequester = relatedRowFocusRequester,
                onWatchNow = {
                    if (!launchingPlayback) {
                        launchingPlayback = true
                        releaseTrailerPlayer()
                        onWatchNow(selectedAudioLang, false, eligibleResume?.positionMs ?: -1L)
                    }
                },
                onPlayFromBeginning = {
                    if (!launchingPlayback) {
                        launchingPlayback = true
                        releaseTrailerPlayer()
                        onWatchNow(selectedAudioLang, true, -1L)
                    }
                },
                onReplayTrailer = {
                    val url = trailerUrl ?: return@OttTvDetailsLayout
                    val token = trailerController.beginManualStart() ?: return@OttTvDetailsLayout
                    // Updating replayToken cancels any pending 3s autoplay LaunchedEffect immediately.
                    trailerReplayToken = token
                    trailerController.start(
                        url = url,
                        isManualReplay = true,
                        replayToken = token,
                        allowResumeInterrupted = false,
                    )
                },
                onSelectRelated = onSelectRelated,
                onBack = {
                    releaseTrailerPlayer()
                    onBack()
                },
                muteButton = muteButton,
            )
            return@BoxWithConstraints
        }

        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(bottom = 24.dp),
        ) {
            if (compact) {
                // 1. Dedicated full-width 16:9 preview area (no text/metadata overlaid on video)
                Box(
                    Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .displayCutoutPadding()
                        .aspectRatio(16f / 9f)
                        .background(c.s1)
                        .clip(RoundedCornerShape(0.dp))
                        .onSizeChanged { previewHeightPx = it.height },
                ) {
                    if (!heroArtwork.isNullOrBlank()) {
                        AsyncImage(
                            model = heroArtwork,
                            contentDescription = item.title,
                            modifier = Modifier.matchParentSize(),
                            contentScale = ContentScale.Crop,
                        )
                    }
                    val trailerPlayer = activeNativePlayer
                    if (trailerPlayer != null) {
                        InlineTrailerSurface(
                            player = trailerPlayer,
                            alpha = videoAlpha,
                            fitVideo = true,
                            modifier = Modifier.matchParentSize(),
                        )
                    }
                    // Subtle bottom-edge blend only so video stays at normal brightness.
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .fillMaxHeight(0.30f)
                            .align(Alignment.BottomCenter)
                            .background(
                                Brush.verticalGradient(
                                    0.0f to Color.Transparent,
                                    1.0f to c.bg,
                                )
                            )
                    )
                    // Top-right accessible Close button (48dp touch target)
                    val closeLabel = stringResource(R.string.common_close)
                    JtvClickable(
                        onClick = {
                            releaseTrailerPlayer()
                            onBack()
                        },
                        container = Color.Black.copy(alpha = 0.56f),
                        focusedContainer = c.inv,
                        shape = androidx.compose.foundation.shape.CircleShape,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(top = 8.dp, end = 8.dp)
                            .size(48.dp)
                            .focusRequester(backFocusRequester),
                    ) { focused ->
                        Box(
                            Modifier.fillMaxSize().semantics { contentDescription = closeLabel },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Filled.Close,
                                contentDescription = null,
                                tint = if (focused) c.invTx else Color.White,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    // Bottom-right circular mute/unmute control (48dp touch target)
                    if (muteVisible) {
                        muteButton(
                            Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 10.dp, bottom = 10.dp),
                        )
                    }
                }

                Column(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = hPad, vertical = 14.dp),
                ) {
                    // 2. Movie title
                    Text(
                        item.title,
                        style = textStyle(22.sp, FontWeight.Bold),
                        color = c.tx,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )

                    // 3. Year, maturity rating, duration and provider
                    if (metaParts.isNotEmpty() || isLoadingMetadata) {
                        Spacer(Modifier.height(6.dp))
                        metaRowContent()
                    }
                    if (metadata?.hasConfirmedPartnerHandoff == true) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            stringResource(R.string.ott_partner_app_hint),
                            style = textStyle(12.sp, FontWeight.SemiBold),
                            color = c.t2,
                        )
                    }
                    if (!item.isDirectlyPlayable) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            stringResource(R.string.ott_not_directly_playable),
                            style = textStyle(12.sp),
                            color = c.t2,
                        )
                    }

                    // 4. Watch progress and remaining time
                    if (eligibleResume != null) {
                        Spacer(Modifier.height(12.dp))
                        progressSectionContent(eligibleResume)
                    }

                    // 5 & 6. Watch Now / Resume primary + Play from beginning secondary
                    if (item.isDirectlyPlayable) {
                        Spacer(Modifier.height(14.dp))
                        Column(
                            Modifier.fillMaxWidth().focusGroup().focusRestorer(),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            primaryBtn(Modifier.fillMaxWidth())
                            if (eligibleResume != null) restartBtn(Modifier.fillMaxWidth())
                        }
                    }

                    // 7. Audio languages and existing informational note
                    Spacer(Modifier.height(16.dp))
                    audioSectionContent()

                    // 8. Genres
                    if (effectiveGenres.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        Text(
                            effectiveGenres.joinToString("  ·  "),
                            style = textStyle(13.sp, FontWeight.SemiBold),
                            color = c.tx,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    // 9. Expandable description
                    if (!effectiveDescription.isNullOrBlank()) {
                        Spacer(Modifier.height(10.dp))
                        descriptionSectionContent()
                    }

                    // 10. Director and cast
                    if (directors.isNotEmpty() || cast.isNotEmpty()) {
                        Spacer(Modifier.height(12.dp))
                        creditsSectionContent()
                    }

                    // 11. Trailer replay action when applicable (hidden while actively playing)
                    if (showTrailerButton) {
                        Spacer(Modifier.height(14.dp))
                        trailerBtn(Modifier.fillMaxWidth())
                    }
                }
            } else {
                // TV & wide tablet: cinematic full-bleed background hero layout
                Box(
                    Modifier
                        .fillMaxWidth()
                        .onSizeChanged { previewHeightPx = it.height },
                ) {
                    if (!heroArtwork.isNullOrBlank()) {
                        AsyncImage(
                            model = heroArtwork,
                            contentDescription = item.title,
                            modifier = Modifier.matchParentSize(),
                            contentScale = ContentScale.Crop,
                        )
                    }
                    val trailerPlayer = activeNativePlayer
                    if (trailerPlayer != null) {
                        InlineTrailerSurface(
                            player = trailerPlayer,
                            alpha = videoAlpha,
                            fitVideo = false,
                            modifier = Modifier.matchParentSize(),
                        )
                    }
                    // High-contrast scrim gradients in JTV background color
                    Box(
                        Modifier
                            .matchParentSize()
                            .background(
                                Brush.horizontalGradient(
                                    0.0f to c.bg.copy(alpha = 0.96f),
                                    0.48f to c.bg.copy(alpha = 0.88f),
                                    0.82f to c.bg.copy(alpha = 0.55f),
                                    1.0f to c.bg.copy(alpha = 0.38f),
                                )
                            )
                    )
                    Box(
                        Modifier
                            .matchParentSize()
                            .background(
                                Brush.verticalGradient(
                                    0.0f to c.bg.copy(alpha = 0.35f),
                                    0.55f to c.bg.copy(alpha = 0.72f),
                                    1.0f to c.bg,
                                )
                            )
                    )

                    Column(
                        Modifier
                            .fillMaxWidth(if (tv) 0.65f else 1f)
                            .padding(horizontal = hPad, vertical = 20.dp),
                    ) {
                        Text(
                            item.title,
                            style = textStyle(if (tv) 26.sp else 22.sp, FontWeight.Bold),
                            color = c.tx,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (metaParts.isNotEmpty() || isLoadingMetadata) {
                            Spacer(Modifier.height(6.dp))
                            metaRowContent()
                        }
                        if (metadata?.hasConfirmedPartnerHandoff == true) {
                            Spacer(Modifier.height(6.dp))
                            Text(
                                stringResource(R.string.ott_partner_app_hint),
                                style = textStyle(12.sp, FontWeight.SemiBold),
                                color = c.t2,
                            )
                        }
                        if (!effectiveDescription.isNullOrBlank()) {
                            Spacer(Modifier.height(10.dp))
                            descriptionSectionContent()
                        }
                        if (effectiveGenres.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                effectiveGenres.joinToString("  ·  "),
                                style = textStyle(13.sp, FontWeight.SemiBold),
                                color = c.tx,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        if (directors.isNotEmpty() || cast.isNotEmpty()) {
                            Spacer(Modifier.height(8.dp))
                            creditsSectionContent()
                        }
                        if (!item.isDirectlyPlayable) {
                            Spacer(Modifier.height(8.dp))
                            Text(
                                stringResource(R.string.ott_not_directly_playable),
                                style = textStyle(12.sp),
                                color = c.t2,
                            )
                        }
                        Spacer(Modifier.height(12.dp))
                        audioSectionContent()
                        if (eligibleResume != null) {
                            Spacer(Modifier.height(12.dp))
                            progressSectionContent(eligibleResume)
                        }
                        Spacer(Modifier.height(16.dp))
                        Row(
                            Modifier.focusGroup().focusRestorer(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (item.isDirectlyPlayable) primaryBtn(Modifier)
                            if (item.isDirectlyPlayable && eligibleResume != null) restartBtn(Modifier)
                            if (showTrailerButton) trailerBtn(Modifier)
                            backBtn(Modifier)
                        }
                    }

                    // Top-right circular mute/unmute control (48dp touch target, TV focusable)
                    if (muteVisible) {
                        muteButton(
                            Modifier
                                .align(Alignment.TopEnd)
                                .padding(top = 14.dp, end = if (tv) 28.dp else 14.dp),
                        )
                    }
                }
            }

            if (relatedItems.isNotEmpty()) {
                val upFromRelated = if (item.isDirectlyPlayable) watchFocusRequester else backFocusRequester
                Column(Modifier.fillMaxWidth().padding(horizontal = hPad, vertical = 14.dp)) {
                    Text(
                        stringResource(R.string.ott_more_like_this),
                        style = textStyle(16.sp, FontWeight.Bold),
                        color = c.tx,
                    )
                    Spacer(Modifier.height(10.dp))
                    LazyRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusGroup()
                            .focusRequester(relatedRowFocusRequester)
                            .focusProperties {
                                up = upFromRelated
                                down = FocusRequester.Cancel
                            }
                            .focusRestorer(),
                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(relatedItems, key = { OttController.itemKey(it) }) { rel ->
                            CatalogArtworkCard(
                                item = rel,
                                modifier = Modifier.width(if (tv) 104.dp else 96.dp),
                                onClick = { onSelectRelated(rel) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun InlineTrailerSurface(
    player: androidx.media3.exoplayer.ExoPlayer,
    alpha: Float,
    modifier: Modifier = Modifier,
    fitVideo: Boolean = false,
) {
    val desiredResize = if (fitVideo) {
        androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
    } else {
        androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    }
    androidx.compose.ui.viewinterop.AndroidView(
        factory = { ctx ->
            androidx.media3.ui.PlayerView(ctx).apply {
                useController = false
                resizeMode = desiredResize
                setShutterBackgroundColor(android.graphics.Color.TRANSPARENT)
                this.player = player
            }
        },
        update = { view ->
            if (view.player !== player) view.player = player
            if (view.resizeMode != desiredResize) view.resizeMode = desiredResize
            view.alpha = alpha
        },
        onRelease = { view ->
            view.player = null
        },
        modifier = modifier,
    )
}

@Composable
private fun SpeakerIcon(
    muted: Boolean,
    tint: Color,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier.semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        androidx.compose.foundation.Canvas(Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            val speaker = androidx.compose.ui.graphics.Path().apply {
                moveTo(w * 0.14f, h * 0.36f)
                lineTo(w * 0.34f, h * 0.36f)
                lineTo(w * 0.56f, h * 0.18f)
                lineTo(w * 0.56f, h * 0.82f)
                lineTo(w * 0.34f, h * 0.64f)
                lineTo(w * 0.14f, h * 0.64f)
                close()
            }
            drawPath(speaker, color = tint)
            val stroke = w * 0.085f
            if (muted) {
                drawLine(
                    tint,
                    start = androidx.compose.ui.geometry.Offset(w * 0.68f, h * 0.34f),
                    end = androidx.compose.ui.geometry.Offset(w * 0.90f, h * 0.66f),
                    strokeWidth = stroke,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                )
                drawLine(
                    tint,
                    start = androidx.compose.ui.geometry.Offset(w * 0.90f, h * 0.34f),
                    end = androidx.compose.ui.geometry.Offset(w * 0.68f, h * 0.66f),
                    strokeWidth = stroke,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                )
            } else {
                drawArc(
                    tint,
                    startAngle = -45f,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = androidx.compose.ui.geometry.Offset(w * 0.48f, h * 0.30f),
                    size = androidx.compose.ui.geometry.Size(w * 0.28f, h * 0.40f),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round),
                )
                drawArc(
                    tint,
                    startAngle = -45f,
                    sweepAngle = 90f,
                    useCenter = false,
                    topLeft = androidx.compose.ui.geometry.Offset(w * 0.50f, h * 0.18f),
                    size = androidx.compose.ui.geometry.Size(w * 0.42f, h * 0.64f),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(stroke, cap = androidx.compose.ui.graphics.StrokeCap.Round),
                )
            }
        }
    }
}

internal data class OttErrorText(
    @StringRes val titleRes: Int,
    val titleArgs: List<Any> = emptyList(),
    @StringRes val subtitleRes: Int,
    val subtitleArgs: List<Any> = emptyList(),
)

internal fun ottErrorText(error: OttError): OttErrorText = when (error) {
    is OttError.AuthExpired -> OttErrorText(
        titleRes = R.string.ott_err_auth_expired,
        subtitleRes = R.string.ott_err_check_connection_retry,
    )
    is OttError.SubscriptionDenied -> OttErrorText(
        titleRes = R.string.ott_err_subscription_denied,
        subtitleRes = R.string.ott_err_check_connection_retry,
    )
    is OttError.UnresolvedProvider -> if (error.isAmbiguous) {
        OttErrorText(
            titleRes = R.string.ott_err_provider_ambiguous_title,
            titleArgs = listOf(error.providerIdentifier),
            subtitleRes = R.string.ott_err_provider_ambiguous_subtitle,
        )
    } else {
        OttErrorText(
            titleRes = R.string.ott_err_provider_unavailable_title,
            titleArgs = listOf(error.providerIdentifier),
            subtitleRes = R.string.ott_err_provider_unavailable_subtitle,
        )
    }
    is OttError.UnsupportedContent -> OttErrorText(
        titleRes = R.string.ott_err_unsupported_content,
        subtitleRes = R.string.ott_err_check_connection_retry,
    )
    is OttError.PartnerAppRequired -> OttErrorText(
        titleRes = R.string.ott_err_partner_app_title,
        subtitleRes = R.string.ott_err_partner_app_subtitle,
    )
    is OttError.ContentUnavailable -> OttErrorText(
        titleRes = R.string.ott_err_content_unavailable_title,
        subtitleRes = R.string.ott_err_content_unavailable_subtitle,
    )
    is OttError.RateLimited -> OttErrorText(
        titleRes = R.string.ott_err_rate_limited,
        subtitleRes = R.string.ott_err_check_connection_retry,
    )
    is OttError.UpstreamUnavailable -> OttErrorText(
        titleRes = R.string.ott_err_upstream_unavailable,
        titleArgs = listOf(error.httpCode),
        subtitleRes = R.string.ott_err_check_connection_retry,
    )
    is OttError.NetworkFailure -> OttErrorText(
        titleRes = R.string.ott_err_network,
        subtitleRes = R.string.ott_err_check_connection_retry,
    )
    is OttError.InvalidResponse -> OttErrorText(
        titleRes = R.string.ott_err_invalid_response,
        subtitleRes = R.string.ott_err_check_connection_retry,
    )
}

@Composable
internal fun formatOttError(error: OttError): Pair<String, String> {
    val spec = ottErrorText(error)
    return stringResource(spec.titleRes, *spec.titleArgs.toTypedArray()) to
        stringResource(spec.subtitleRes, *spec.subtitleArgs.toTypedArray())
}

internal fun formatOttError(context: Context, error: OttError): Pair<String, String> {
    val spec = ottErrorText(error)
    return context.getString(spec.titleRes, *spec.titleArgs.toTypedArray()) to
        context.getString(spec.subtitleRes, *spec.subtitleArgs.toTypedArray())
}

@Composable
private fun OttErrorState(error: OttError, onRetry: () -> Unit) {
    val (message, subtitle) = formatOttError(error)
    OttEmptyState(title = message, subtitle = subtitle, onRetry = onRetry)
}

@Composable
private fun OttEmptyState(title: String, subtitle: String, onRetry: () -> Unit) {
    val c = Jtv.colors
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(24.dp)) {
            Text(title, style = textStyle(16.sp, FontWeight.SemiBold), color = c.tx)
            Spacer(Modifier.height(6.dp))
            Text(subtitle, style = textStyle(13.sp), color = c.t2)
            Spacer(Modifier.height(14.dp))
            JtvClickable(
                onClick = onRetry,
                container = c.s2,
                focusedContainer = c.inv,
                modifier = Modifier.height(40.dp),
            ) { focused ->
                Text(
                    stringResource(R.string.ott_retry),
                    style = textStyle(14.sp, FontWeight.SemiBold),
                    color = if (focused) c.invTx else c.tx,
                    modifier = Modifier.align(Alignment.Center).padding(horizontal = 20.dp),
                )
            }
        }
    }
}

@Composable
private fun FilterSelectionDialog(
    group: OttFilterGroup,
    selectedKey: String?,
    onSelect: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Jtv.colors
    Dialog(onDismissRequest = onDismiss) {
        Column(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(c.s1)
                .padding(16.dp),
        ) {
            Text(group.filterName, style = textStyle(17.sp, FontWeight.Bold), color = c.tx)
            Spacer(Modifier.height(10.dp))
            LazyColumn(
                modifier = Modifier.heightIn(max = 320.dp).focusGroup().focusRestorer(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                item {
                    val sel = selectedKey == null
                    JtvClickable(
                        onClick = { onSelect(null) },
                        container = if (sel) c.s2 else Color.Transparent,
                        focusedContainer = c.inv,
                        modifier = Modifier.fillMaxWidth().height(40.dp),
                    ) { focused ->
                        Text(
                            stringResource(R.string.ott_filter_all),
                            style = textStyle(14.sp, if (sel) FontWeight.Bold else FontWeight.Normal),
                            color = if (focused) c.invTx else if (sel) c.acc else c.tx,
                            modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 12.dp),
                        )
                    }
                }
                items(group.values, key = { it.key }) { opt ->
                    val sel = selectedKey == opt.key
                    JtvClickable(
                        onClick = { onSelect(opt.key) },
                        container = if (sel) c.s2 else Color.Transparent,
                        focusedContainer = c.inv,
                        modifier = Modifier.fillMaxWidth().height(40.dp),
                    ) { focused ->
                        Text(
                            opt.label,
                            style = textStyle(14.sp, if (sel) FontWeight.Bold else FontWeight.Normal),
                            color = if (focused) c.invTx else if (sel) c.acc else c.tx,
                            modifier = Modifier.align(Alignment.CenterStart).padding(horizontal = 12.dp),
                        )
                    }
                }
            }
        }
    }
}
