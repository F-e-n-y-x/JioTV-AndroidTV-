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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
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
    onPlayItem: (OttCatalogItem) -> Unit = {},
    ottViewModel: OttViewModel = viewModel(),
) {
    val state by ottViewModel.state.collectAsState()
    val isAvailable by ottViewModel.isAvailable.collectAsState()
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
                            PhoneTab.Ott,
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
                onWatchNow = { onPlayItem(item) },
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
private fun CatalogArtworkCard(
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
private fun OttDetailsOverlay(
    item: OttCatalogItem,
    provider: OttProvider?,
    relatedItems: List<OttCatalogItem>,
    onWatchNow: () -> Unit,
    onSelectRelated: (OttCatalogItem) -> Unit,
    onBack: () -> Unit,
) {
    val c = Jtv.colors
    val tv = Jtv.isTv
    val watchFocusRequester = remember { FocusRequester() }
    val backFocusRequester = remember { FocusRequester() }
    val relatedRowFocusRequester = remember { FocusRequester() }
    val heroArtwork = item.landscapeImageUrl ?: item.imageUrl
    var launchingPlayback by remember(item.id) { mutableStateOf(false) }

    LaunchedEffect(item.id) {
        launchingPlayback = false
        runCatching {
            if (item.isDirectlyPlayable) watchFocusRequester.requestFocus()
            else backFocusRequester.requestFocus()
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(c.bg)
            .focusGroup()
            .verticalScroll(rememberScrollState()),
    ) {
        Column(Modifier.fillMaxSize()) {
            // Hero Banner with right/top artwork + gradient scrim
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(if (tv) 330.dp else 280.dp),
            ) {
                if (!heroArtwork.isNullOrBlank()) {
                    AsyncImage(
                        model = heroArtwork,
                        contentDescription = item.title,
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(0.68f)
                            .align(Alignment.TopEnd),
                        contentScale = ContentScale.Crop,
                    )
                }
                // Horizontal + vertical readability gradients in JTV background color
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.horizontalGradient(
                                0.0f to c.bg,
                                0.42f to c.bg.copy(alpha = 0.94f),
                                0.72f to c.bg.copy(alpha = 0.35f),
                                1.0f to c.bg.copy(alpha = 0.15f),
                            )
                        )
                )
                Box(
                    Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0.0f to Color.Transparent,
                                0.65f to c.bg.copy(alpha = 0.5f),
                                1.0f to c.bg,
                            )
                        )
                )

                Column(
                    Modifier
                        .fillMaxWidth(if (tv) 0.60f else 0.85f)
                        .align(Alignment.BottomStart)
                        .padding(horizontal = if (tv) 32.dp else 18.dp, vertical = 20.dp),
                ) {
                    Text(
                        item.title,
                        style = textStyle(if (tv) 26.sp else 22.sp, FontWeight.Bold),
                        color = c.tx,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )

                    val metaParts = buildList {
                        item.releaseYear?.let { add(it) }
                        item.contentRating?.let { add(it) }
                        item.durationText?.let { add(it) }
                        item.language?.let { add(it) }
                        provider?.name?.let { add(it) }
                    }
                    if (metaParts.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Text(
                            metaParts.joinToString("  ·  "),
                            style = textStyle(13.sp, FontWeight.SemiBold),
                            color = c.acc,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (!item.description.isNullOrBlank()) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            item.description,
                            style = textStyle(14.sp),
                            color = c.t2,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (item.genres.isNotEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            item.genres.joinToString("  |  "),
                            style = textStyle(13.sp, FontWeight.SemiBold),
                            color = c.tx,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (!item.isDirectlyPlayable) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            stringResource(R.string.ott_not_directly_playable),
                            style = textStyle(12.sp),
                            color = c.t2,
                        )
                    }

                    Spacer(Modifier.height(16.dp))
                    val downTarget = if (relatedItems.isNotEmpty()) relatedRowFocusRequester else FocusRequester.Cancel
                    Row(
                        Modifier.focusGroup().focusRestorer(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        if (item.isDirectlyPlayable) {
                            JtvClickable(
                                onClick = {
                                    if (!launchingPlayback) {
                                        launchingPlayback = true
                                        onWatchNow()
                                    }
                                },
                                container = c.acc,
                                focusedContainer = c.inv,
                                modifier = Modifier
                                    .height(42.dp)
                                    .focusRequester(watchFocusRequester)
                                    .focusProperties {
                                        up = FocusRequester.Cancel
                                        left = FocusRequester.Cancel
                                        right = backFocusRequester
                                        down = downTarget
                                    },
                            ) { focused ->
                                Row(
                                    Modifier.align(Alignment.Center).padding(horizontal = 22.dp),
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
                                        stringResource(if (launchingPlayback) R.string.ott_starting else R.string.ott_watch_now),
                                        style = textStyle(14.sp, FontWeight.Bold),
                                        color = if (focused) c.invTx else c.accTx,
                                    )
                                }
                            }
                        }
                        JtvClickable(
                            onClick = onBack,
                            container = c.s2,
                            focusedContainer = c.inv,
                            modifier = Modifier
                                .height(42.dp)
                                .focusRequester(backFocusRequester)
                                .focusProperties {
                                    up = FocusRequester.Cancel
                                    left = if (item.isDirectlyPlayable) watchFocusRequester else FocusRequester.Cancel
                                    right = FocusRequester.Cancel
                                    down = downTarget
                                },
                        ) { focused ->
                            Text(
                                stringResource(R.string.common_back),
                                style = textStyle(14.sp, FontWeight.SemiBold),
                                color = if (focused) c.invTx else c.tx,
                                modifier = Modifier.align(Alignment.Center).padding(horizontal = 20.dp),
                            )
                        }
                    }
                }
            }

            if (relatedItems.isNotEmpty()) {
                val upFromRelated = if (item.isDirectlyPlayable) watchFocusRequester else backFocusRequester
                Column(Modifier.fillMaxWidth().padding(horizontal = if (tv) 32.dp else 18.dp, vertical = 14.dp)) {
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
