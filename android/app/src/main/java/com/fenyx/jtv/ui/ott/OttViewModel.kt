package com.fenyx.jtv.ui.ott

import android.app.Application
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.fenyx.jtv.data.OttCatalogItem
import com.fenyx.jtv.data.OttCatalogPage
import com.fenyx.jtv.data.OttContentMetadata
import com.fenyx.jtv.data.OttContentMetadataRepository
import com.fenyx.jtv.data.OttError
import com.fenyx.jtv.data.OttFilterGroup
import com.fenyx.jtv.data.OttProvider
import com.fenyx.jtv.data.OttRepository
import com.fenyx.jtv.data.OttResult
import com.fenyx.jtv.data.SettingsManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

@Immutable
data class OttCategoryTab(
    val filterName: String?,
    val key: String?,
    val label: String,
)

enum class OttSectionStatus {
    NOT_LOADED,
    LOADING,
    LOADED,
    EMPTY,
    ERROR,
}

@Immutable
data class OttSection(
    val id: String,
    val title: String,
    val filterOverrides: Map<String, String>,
    val items: List<OttCatalogItem>,
    val hasMore: Boolean = false,
    val status: OttSectionStatus = OttSectionStatus.LOADED,
    val error: OttError? = null,
)

@Immutable
data class OttUiState(
    val providers: List<OttProvider> = emptyList(),
    val selectedProvider: OttProvider? = null,
    val filters: List<OttFilterGroup> = emptyList(),
    val categoryTabs: List<OttCategoryTab> = emptyList(),
    val selectedCategory: OttCategoryTab? = null,
    val selectedFilters: Map<String, String> = emptyMap(),
    val sections: List<OttSection> = emptyList(),
    val hasMoreSections: Boolean = false,
    val isLoadingMoreSections: Boolean = false,
    val viewAllSection: OttSection? = null,
    val items: List<OttCatalogItem> = emptyList(),
    val unsupportedCount: Int = 0,
    val currentPage: Int = 0,
    val hasMore: Boolean = false,
    val usedFallbackFilter: Boolean = false,
    val isLoadingProviders: Boolean = false,
    val isLoadingCatalog: Boolean = false,
    val isLoadingMore: Boolean = false,
    val isRefreshingInBackground: Boolean = false,
    val error: OttError? = null,
    val selectedItem: OttCatalogItem? = null,
    val selectedItemMetadata: OttContentMetadata? = null,
    val isLoadingMetadata: Boolean = false,
    val lastFocusedItemKey: String? = null,
    val scrollIndex: Int = 0,
    val scrollOffset: Int = 0,
)

internal interface OttDataSource {
    suspend fun fetchProviders(): OttResult<List<OttProvider>>
    suspend fun fetchProvidersFresh(): OttResult<List<OttProvider>> = fetchProviders()
    suspend fun fetchProviderFilters(contentProviderId: String): OttResult<List<OttFilterGroup>>
    suspend fun fetchProviderFiltersFresh(contentProviderId: String): OttResult<List<OttFilterGroup>> =
        fetchProviderFilters(contentProviderId)
    suspend fun fetchCatalogPage(
        contentProviderId: String,
        page: Int,
        limit: Int,
        selectedFilters: Map<String, String>,
    ): OttResult<OttCatalogPage>
    suspend fun fetchCatalogPageFresh(
        contentProviderId: String,
        page: Int,
        limit: Int,
        selectedFilters: Map<String, String>,
    ): OttResult<OttCatalogPage> = fetchCatalogPage(contentProviderId, page, limit, selectedFilters)
    suspend fun peekCachedProviders(): OttRepository.CachedSnapshot<List<OttProvider>>? = null
    suspend fun peekCachedFilters(contentProviderId: String): OttRepository.CachedSnapshot<List<OttFilterGroup>>? = null
    suspend fun peekCachedCatalogPage(
        contentProviderId: String,
        page: Int,
        limit: Int,
        selectedFilters: Map<String, String>,
    ): OttRepository.CachedSnapshot<OttCatalogPage>? = null
    suspend fun fetchContentMetadata(
        contentId: String,
        providerId: String?,
        forceRefresh: Boolean = false,
    ): OttResult<OttContentMetadata> =
        OttResult.Failure(OttError.ContentUnavailable("Metadata not configured"))
    fun clearCache()
}

internal class OttController(
    private val dataSource: OttDataSource,
    private val scope: CoroutineScope,
    private val pageSize: Int = 30,
    private val sectionPageSize: Int = 15,
    private val initialSectionsCount: Int = 1,
    private val sectionBatchSize: Int = 1,
    initialAvailable: Boolean = false,
) {
    private val _state = MutableStateFlow(OttUiState())
    val state: StateFlow<OttUiState> = _state.asStateFlow()

    private val _isAvailable = MutableStateFlow(initialAvailable)
    val isAvailableFlow: StateFlow<Boolean> = _isAvailable.asStateFlow()
    private var isAvailable: Boolean = initialAvailable

    private var providersJob: Job? = null
    private var catalogJob: Job? = null
    private var nextPageJob: Job? = null
    private var sectionsJob: Job? = null
    private var metadataJob: Job? = null
    private var providersSeq: Long = 0L
    private var requestSeq: Long = 0L
    private var metadataSeq: Long = 0L

    private data class BrowsingContextKey(
        val accountKey: String,
        val providerId: String,
        val categoryKey: String?,
    )

    private data class SavedBrowsingState(
        val filters: List<OttFilterGroup>,
        val categoryTabs: List<OttCategoryTab>,
        val selectedCategory: OttCategoryTab?,
        val selectedFilters: Map<String, String>,
        val sections: List<OttSection>,
        val pendingSectionDefs: List<OttSection>,
        val totalGenreCount: Int,
        val confirmedEmptyCount: Int,
        val items: List<OttCatalogItem>,
        val currentPage: Int,
        val hasMore: Boolean,
        val unsupportedCount: Int,
        val usedFallbackFilter: Boolean,
        val lastFocusedItemKey: String?,
        val scrollIndex: Int,
        val scrollOffset: Int,
    )

    private var pendingSectionDefs: List<OttSection> = emptyList()
    private var totalGenreDefsCount: Int = 0
    private var confirmedEmptyGenresCount: Int = 0
    private var rawFiltersProviderId: String? = null
    private var rawFilters: List<OttFilterGroup> = emptyList()
    private var currentAccountKey: String = "default"
    private val savedBrowsingStates = object : LinkedHashMap<BrowsingContextKey, SavedBrowsingState>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<BrowsingContextKey, SavedBrowsingState>?): Boolean =
            size > 6
    }
    private val sectionSemaphore = Semaphore(1)

    fun setAccountKey(key: String?) {
        currentAccountKey = key ?: "default"
    }

    fun setAvailable(available: Boolean) {
        isAvailable = available
        _isAvailable.value = available
        if (!available) {
            resetForUnavailable()
        }
    }

    fun resetForUnavailable() {
        providersJob?.cancel()
        catalogJob?.cancel()
        nextPageJob?.cancel()
        sectionsJob?.cancel()
        metadataJob?.cancel()
        providersSeq++
        requestSeq++
        metadataSeq++
        pendingSectionDefs = emptyList()
        totalGenreDefsCount = 0
        confirmedEmptyGenresCount = 0
        rawFiltersProviderId = null
        rawFilters = emptyList()
        savedBrowsingStates.clear()
        _state.value = OttUiState()
    }

    fun updateScrollPosition(index: Int, offset: Int) {
        _state.update {
            if (it.scrollIndex == index && it.scrollOffset == offset) it
            else it.copy(scrollIndex = index.coerceAtLeast(0), scrollOffset = offset.coerceAtLeast(0))
        }
    }

    private fun saveActiveBrowsingState() {
        val st = _state.value
        val providerId = st.selectedProvider?.contentProviderId ?: return
        if (st.isLoadingCatalog) return
        val hasContent = st.sections.isNotEmpty() || st.items.isNotEmpty()
        if (!hasContent) return
        val key = BrowsingContextKey(currentAccountKey, providerId, st.selectedCategory?.key)
        savedBrowsingStates[key] = SavedBrowsingState(
            filters = st.filters,
            categoryTabs = st.categoryTabs,
            selectedCategory = st.selectedCategory,
            selectedFilters = st.selectedFilters,
            sections = st.sections,
            pendingSectionDefs = pendingSectionDefs,
            totalGenreCount = totalGenreDefsCount,
            confirmedEmptyCount = confirmedEmptyGenresCount,
            items = st.items,
            currentPage = st.currentPage,
            hasMore = st.hasMore,
            unsupportedCount = st.unsupportedCount,
            usedFallbackFilter = st.usedFallbackFilter,
            lastFocusedItemKey = st.lastFocusedItemKey,
            scrollIndex = st.scrollIndex,
            scrollOffset = st.scrollOffset,
        )
    }

    fun loadProvidersIfNeeded() {
        if (!isAvailable) return
        val st = _state.value
        if (st.providers.isEmpty() && !st.isLoadingProviders) {
            loadProviders()
        }
    }

    fun loadProviders(forceRefresh: Boolean = false) {
        if (!isAvailable) return
        providersJob?.cancel()
        if (!forceRefresh) {
            catalogJob?.cancel()
            nextPageJob?.cancel()
            sectionsJob?.cancel()
            requestSeq++
        }
        val pSeq = ++providersSeq
        _state.update {
            it.copy(
                isLoadingProviders = it.providers.isEmpty(),
                isRefreshingInBackground = forceRefresh && it.providers.isNotEmpty(),
                isLoadingCatalog = if (forceRefresh) it.isLoadingCatalog else false,
                isLoadingMore = if (forceRefresh) it.isLoadingMore else false,
                error = if (it.providers.isEmpty()) null else it.error,
            )
        }
        providersJob = scope.launch {
            val cachedSnap = dataSource.peekCachedProviders()
            if (pSeq != providersSeq) return@launch
            if (!forceRefresh && cachedSnap != null && cachedSnap.data.isNotEmpty()) {
                OttRepository.logUiEvent("stage=providers_cache hit=true stale=${cachedSnap.isStale} count=${cachedSnap.data.size}")
                applyProvidersResult(cachedSnap.data, isBackgroundRefreshing = cachedSnap.isStale)
                if (!cachedSnap.isStale) return@launch
            } else if (!forceRefresh) {
                OttRepository.logUiEvent("stage=providers_cache hit=false")
            }

            val res = if (forceRefresh || cachedSnap?.isStale == true) {
                dataSource.fetchProvidersFresh()
            } else {
                dataSource.fetchProviders()
            }
            if (pSeq != providersSeq) return@launch
            when (res) {
                is OttResult.Failure -> {
                    _state.update {
                        it.copy(
                            isLoadingProviders = false,
                            isRefreshingInBackground = false,
                            error = if (it.providers.isEmpty()) res.error else it.error,
                        )
                    }
                }
                is OttResult.Success -> {
                    val st = _state.value
                    val prevSelected = st.selectedProvider
                    val matched = findMatchingProvider(res.data, prevSelected)
                    val shouldReloadContent = res.data.isEmpty() ||
                        prevSelected == null ||
                        matched == null ||
                        matched.contentProviderId != prevSelected.contentProviderId ||
                        (st.sections.isEmpty() && st.items.isEmpty() && !st.isLoadingCatalog)
                    if (shouldReloadContent) {
                        applyProvidersResult(res.data, isBackgroundRefreshing = false)
                    } else {
                        _state.update {
                            it.copy(
                                providers = res.data,
                                selectedProvider = matched,
                                isLoadingProviders = false,
                                isRefreshingInBackground = false,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun isSameProvider(a: OttProvider?, b: OttProvider?): Boolean {
        if (a == null || b == null) return false
        val aCid = a.contentProviderId?.takeIf { it.isNotBlank() }
        val bCid = b.contentProviderId?.takeIf { it.isNotBlank() }
        if (aCid != null && bCid != null) return aCid == bCid
        return a.entitlementId == b.entitlementId
    }

    private fun findMatchingProvider(list: List<OttProvider>, current: OttProvider?): OttProvider? {
        if (current == null) return null
        val contentId = current.contentProviderId?.takeIf { it.isNotBlank() }
        if (contentId != null) {
            list.firstOrNull { it.contentProviderId == contentId }?.let { return it }
        }
        return list.firstOrNull { it.entitlementId == current.entitlementId }
    }

    private fun applyProvidersResult(list: List<OttProvider>, isBackgroundRefreshing: Boolean) {
        val nextSelected = findMatchingProvider(list, _state.value.selectedProvider)
            ?: list.firstOrNull { it.isResolved }
            ?: list.firstOrNull { it.isBrowsable }
            ?: list.firstOrNull()
        _state.update {
            it.copy(
                providers = list,
                selectedProvider = nextSelected,
                filters = if (nextSelected == null) emptyList() else it.filters,
                categoryTabs = if (nextSelected == null) emptyList() else it.categoryTabs,
                selectedCategory = if (nextSelected == null) null else it.selectedCategory,
                selectedFilters = if (nextSelected == null) emptyMap() else it.selectedFilters,
                sections = if (nextSelected == null) emptyList() else it.sections,
                hasMoreSections = if (nextSelected == null) false else it.hasMoreSections,
                viewAllSection = if (nextSelected == null) null else it.viewAllSection,
                items = if (nextSelected == null) emptyList() else it.items,
                isLoadingProviders = false,
                isLoadingCatalog = if (nextSelected == null) false else it.isLoadingCatalog,
                isRefreshingInBackground = isBackgroundRefreshing,
                error = null,
            )
        }
        if (nextSelected != null) {
            loadProviderContent(nextSelected, category = null, filters = emptyMap(), useDefaultCategory = true)
        } else {
            catalogJob?.cancel()
            nextPageJob?.cancel()
            sectionsJob?.cancel()
        }
    }

    fun selectProvider(provider: OttProvider) {
        if (!isAvailable) return
        if (isSameProvider(_state.value.selectedProvider, provider) &&
            (_state.value.sections.isNotEmpty() || _state.value.items.isNotEmpty())
        ) return
        saveActiveBrowsingState()
        OttRepository.logUiEvent("stage=select_provider name='${provider.name}' contentId=${provider.contentProviderId}")
        loadProviderContent(provider, category = null, filters = emptyMap(), useDefaultCategory = true)
    }

    fun selectCategory(category: OttCategoryTab) {
        val provider = _state.value.selectedProvider ?: return
        if (_state.value.selectedCategory == category && _state.value.viewAllSection == null) return
        saveActiveBrowsingState()
        OttRepository.logUiEvent("stage=select_category label='${category.label}' key=${category.key}")
        loadProviderContent(provider, category = category, filters = _state.value.selectedFilters, useDefaultCategory = false)
    }

    fun selectFilter(filterName: String, key: String?) {
        val provider = _state.value.selectedProvider ?: return
        val nextFilters = _state.value.selectedFilters.toMutableMap()
        if (key.isNullOrBlank() || key.equals("all", ignoreCase = true)) {
            nextFilters.remove(filterName)
        } else {
            nextFilters[filterName] = key
        }
        loadProviderContent(provider, category = _state.value.selectedCategory, filters = nextFilters, useDefaultCategory = false)
    }

    fun openViewAll(section: OttSection) {
        val provider = _state.value.selectedProvider ?: return
        val contentId = provider.primaryBrowsableId ?: return
        if (!provider.isBrowsable) return
        catalogJob?.cancel()
        nextPageJob?.cancel()
        sectionsJob?.cancel()
        val seq = ++requestSeq
        val effectiveFilters = buildEffectiveFilters(_state.value.selectedCategory, section.filterOverrides, _state.value.selectedFilters)
        _state.update {
            it.copy(
                viewAllSection = section,
                items = section.items,
                currentPage = 0,
                hasMore = section.hasMore,
                isLoadingCatalog = section.items.isEmpty(),
                isLoadingMore = false,
                error = null,
            )
        }
        catalogJob = scope.launch {
            when (val res = dataSource.fetchCatalogPage(contentId, page = 0, limit = pageSize, selectedFilters = effectiveFilters)) {
                is OttResult.Failure -> {
                    if (seq != requestSeq) return@launch
                    _state.update { it.copy(isLoadingCatalog = false, error = if (it.items.isEmpty()) res.error else null) }
                }
                is OttResult.Success -> {
                    if (seq != requestSeq) return@launch
                    val p = res.data
                    val filteredItems = filterItemsForCategory(dedupeItems(p.items), _state.value.selectedCategory)
                    _state.update {
                        it.copy(
                            items = filteredItems,
                            unsupportedCount = p.unsupportedCount,
                            currentPage = 0,
                            hasMore = p.hasMore && (p.items.isNotEmpty() || p.unsupportedCount > 0),
                            usedFallbackFilter = p.usedFallbackFilter,
                            isLoadingCatalog = false,
                            error = null,
                        )
                    }
                }
            }
        }
    }

    fun closeViewAll() {
        if (_state.value.viewAllSection == null) return
        _state.update { it.copy(viewAllSection = null, isLoadingMore = false, error = null) }
    }

    fun retry() {
        if (!isAvailable) return
        val st = _state.value
        val provider = st.selectedProvider
        when {
            st.providers.isEmpty() || st.error is OttError.AuthExpired -> loadProviders(forceRefresh = true)
            provider != null && (!provider.isBrowsable || st.error is OttError.UnresolvedProvider) -> loadProviders(forceRefresh = true)
            st.viewAllSection != null -> openViewAll(st.viewAllSection)
            provider != null -> loadProviderContent(provider, st.selectedCategory, st.selectedFilters, useDefaultCategory = st.selectedCategory == null)
            else -> loadProviders(forceRefresh = true)
        }
    }

    private fun loadProviderContent(
        provider: OttProvider,
        category: OttCategoryTab?,
        filters: Map<String, String>,
        useDefaultCategory: Boolean,
    ) {
        catalogJob?.cancel()
        nextPageJob?.cancel()
        sectionsJob?.cancel()
        val seq = ++requestSeq
        val contentId = provider.primaryBrowsableId

        if (!provider.isBrowsable || contentId.isNullOrBlank()) {
            _state.update {
                it.copy(
                    selectedProvider = provider,
                    filters = emptyList(),
                    categoryTabs = emptyList(),
                    selectedCategory = null,
                    selectedFilters = emptyMap(),
                    sections = emptyList(),
                    hasMoreSections = false,
                    viewAllSection = null,
                    items = emptyList(),
                    unsupportedCount = 0,
                    currentPage = 0,
                    hasMore = false,
                    usedFallbackFilter = false,
                    isLoadingCatalog = false,
                    isLoadingMore = false,
                    error = OttError.UnresolvedProvider(provider.name, isAmbiguous = provider.isAmbiguous),
                    selectedItem = null,
                )
            }
            return
        }

        val switchingProvider = _state.value.selectedProvider?.primaryBrowsableId != contentId
        if (!useDefaultCategory && filters == _state.value.selectedFilters) {
            val restoreKey = BrowsingContextKey(currentAccountKey, contentId, category?.key)
            val saved = savedBrowsingStates[restoreKey]
            if (saved != null && saved.selectedFilters == filters) {
                val validKeys = (saved.sections.flatMap { it.items } + saved.items).mapTo(HashSet()) { itemKey(it) }
                val restoredFocus = saved.lastFocusedItemKey?.takeIf { it in validKeys }
                val maxIdx = if (saved.sections.isNotEmpty()) saved.sections.lastIndex else saved.items.lastIndex.coerceAtLeast(0)
                val safeIndex = saved.scrollIndex.coerceIn(0, maxIdx.coerceAtLeast(0))
                pendingSectionDefs = saved.pendingSectionDefs
                totalGenreDefsCount = saved.totalGenreCount
                confirmedEmptyGenresCount = saved.confirmedEmptyCount
                _state.update {
                    it.copy(
                        selectedProvider = provider,
                        filters = saved.filters,
                        categoryTabs = saved.categoryTabs,
                        selectedCategory = saved.selectedCategory,
                        selectedFilters = saved.selectedFilters,
                        sections = saved.sections,
                        hasMoreSections = saved.pendingSectionDefs.isNotEmpty(),
                        isLoadingMoreSections = false,
                        viewAllSection = null,
                        items = saved.items,
                        unsupportedCount = saved.unsupportedCount,
                        currentPage = saved.currentPage,
                        hasMore = saved.hasMore,
                        usedFallbackFilter = saved.usedFallbackFilter,
                        isLoadingCatalog = false,
                        isLoadingMore = false,
                        error = null,
                        selectedItem = null,
                        lastFocusedItemKey = restoredFocus,
                        scrollIndex = safeIndex,
                        scrollOffset = saved.scrollOffset,
                    )
                }
                OttRepository.logUiEvent(
                    "stage=layout_selected mode=${if (saved.sections.isNotEmpty()) "sections" else "grid"} reason=restored_browsing_state totalGenres=$totalGenreDefsCount loadedSections=${saved.sections.count { it.status == OttSectionStatus.LOADED }} emptySections=$confirmedEmptyGenresCount visibleSections=${saved.sections.size}"
                )
                return
            }
        }

        pendingSectionDefs = emptyList()
        totalGenreDefsCount = 0
        confirmedEmptyGenresCount = 0
        _state.update {
            it.copy(
                selectedProvider = provider,
                selectedCategory = if (switchingProvider) null else category,
                selectedFilters = filters,
                sections = emptyList(),
                hasMoreSections = false,
                isLoadingMoreSections = false,
                viewAllSection = null,
                items = emptyList(),
                unsupportedCount = 0,
                currentPage = 0,
                hasMore = false,
                usedFallbackFilter = false,
                isLoadingCatalog = true,
                isLoadingMore = false,
                error = null,
                selectedItem = null,
                scrollIndex = 0,
                scrollOffset = 0,
            )
        }

        catalogJob = scope.launch {
            val loadedFilters = if (!switchingProvider && rawFiltersProviderId == contentId && rawFilters.isNotEmpty()) {
                rawFilters
            } else {
                val cachedFilters = dataSource.peekCachedFilters(contentId)
                val resolved = if (cachedFilters != null && !cachedFilters.isStale && cachedFilters.data.isNotEmpty()) {
                    cachedFilters.data
                } else {
                    when (val fRes = dataSource.fetchProviderFilters(contentId)) {
                        is OttResult.Success -> fRes.data
                        is OttResult.Failure -> cachedFilters?.data ?: emptyList()
                    }
                }
                rawFiltersProviderId = contentId
                rawFilters = resolved
                resolved
            }
            if (seq != requestSeq) return@launch

            val (categoryGroup, genreGroup, advancedFilters) = classifyFilters(loadedFilters)
            val tabs = buildCategoryTabs(categoryGroup)
            val chosenCategory = when {
                !useDefaultCategory && category != null -> tabs.firstOrNull { it.key == category.key } ?: defaultCategoryTab(tabs)
                else -> defaultCategoryTab(tabs)
            }
            val effectiveBaseFilters = buildEffectiveFilters(chosenCategory, emptyMap(), filters)

            val hasGenreSelected = genreGroup != null && filters.containsKey(genreGroup.filterName)
            val seenGenreKeys = HashSet<String>()
            val sectionDefs = if (genreGroup != null && !hasGenreSelected) {
                genreGroup.values
                    .filter { v ->
                        val k = v.key.trim()
                        k.isNotEmpty() && !k.equals("all", ignoreCase = true) && seenGenreKeys.add(k.lowercase())
                    }
                    .map { v ->
                        OttSection(
                            id = "${chosenCategory.key ?: "all"}:${genreGroup.filterName}:${v.key}",
                            title = v.label,
                            filterOverrides = mapOf(genreGroup.filterName to v.key),
                            items = emptyList(),
                        )
                    }
            } else emptyList()
            totalGenreDefsCount = sectionDefs.size

            val fallbackReason = when {
                genreGroup == null -> "no_genre_filter"
                hasGenreSelected -> "genre_filter_selected"
                sectionDefs.isEmpty() -> "empty_genre_values"
                else -> "none"
            }
            OttRepository.logUiEvent(
                "stage=filters_classified providerId=$contentId groups=${loadedFilters.map { "${it.filterName}(${it.values.size})" }} category='${chosenCategory.label}' categoryFilter=${chosenCategory.filterName}=${chosenCategory.key} genreCount=${sectionDefs.size} sections=${sectionDefs.size} fallbackReason=$fallbackReason"
            )

            if (sectionDefs.isNotEmpty()) {
                val initialProbeMax = if (initialSectionsCount > 1) initialSectionsCount else 5
                val materialized = ArrayList<OttSection>()
                var idx = 0
                var loadedOrErrorCount = 0
                while (idx < sectionDefs.size && idx < initialProbeMax) {
                    val def = sectionDefs[idx++]
                    val result = fetchSectionsBatch(contentId, listOf(def), chosenCategory, filters).firstOrNull()
                    if (seq != requestSeq) return@launch
                    if (result != null) {
                        if (result.status == OttSectionStatus.EMPTY) {
                            confirmedEmptyGenresCount++
                        } else {
                            materialized.add(result)
                            if (result.status == OttSectionStatus.LOADED || result.status == OttSectionStatus.ERROR) {
                                loadedOrErrorCount++
                                if (initialSectionsCount == 1 && loadedOrErrorCount >= 1) break
                            }
                        }
                    }
                }
                pendingSectionDefs = sectionDefs.drop(idx)
                if (materialized.isNotEmpty()) {
                    val displayedSections = if (pendingSectionDefs.isNotEmpty()) {
                        materialized + pendingSectionDefs.first().copy(status = OttSectionStatus.NOT_LOADED)
                    } else materialized
                    _state.update {
                        it.copy(
                            filters = advancedFilters,
                            categoryTabs = tabs,
                            selectedCategory = chosenCategory,
                            sections = displayedSections,
                            hasMoreSections = pendingSectionDefs.isNotEmpty(),
                            isLoadingCatalog = false,
                            error = null,
                        )
                    }
                    OttRepository.logUiEvent(
                        "stage=layout_selected mode=sections reason=genre_sections_available totalGenres=$totalGenreDefsCount loadedSections=${materialized.count { it.status == OttSectionStatus.LOADED }} emptySections=$confirmedEmptyGenresCount visibleSections=${displayedSections.size}"
                    )
                    return@launch
                }
                pendingSectionDefs = emptyList()
                _state.update { it.copy(sections = emptyList(), hasMoreSections = false, isLoadingCatalog = true) }
                OttRepository.logUiEvent(
                    "stage=layout_selected mode=grid reason=initial_genres_empty totalGenres=$totalGenreDefsCount loadedSections=0 emptySections=$confirmedEmptyGenresCount visibleSections=0"
                )
            } else {
                OttRepository.logUiEvent(
                    "stage=layout_selected mode=grid reason=$fallbackReason totalGenres=0 loadedSections=0 emptySections=0 visibleSections=0"
                )
            }

            // Fallback / direct paginated catalogue when no genre sections apply or sections returned empty.
            val cachedPage = dataSource.peekCachedCatalogPage(contentId, 0, pageSize, effectiveBaseFilters)
            if (cachedPage != null) {
                if (seq != requestSeq) return@launch
                val p = cachedPage.data
                _state.update {
                    it.copy(
                        filters = advancedFilters,
                        categoryTabs = tabs,
                        selectedCategory = chosenCategory,
                        items = p.items,
                        unsupportedCount = p.unsupportedCount,
                        currentPage = 0,
                        hasMore = p.hasMore && (p.items.isNotEmpty() || p.unsupportedCount > 0),
                        usedFallbackFilter = p.usedFallbackFilter,
                        isLoadingCatalog = false,
                        isRefreshingInBackground = cachedPage.isStale,
                        error = null,
                    )
                }
                if (!cachedPage.isStale) return@launch
            }

            val pageRes = if (cachedPage?.isStale == true) {
                dataSource.fetchCatalogPageFresh(contentId, page = 0, limit = pageSize, selectedFilters = effectiveBaseFilters)
            } else {
                dataSource.fetchCatalogPage(contentId, page = 0, limit = pageSize, selectedFilters = effectiveBaseFilters)
            }
            when (pageRes) {
                is OttResult.Failure -> {
                    if (seq != requestSeq) return@launch
                    _state.update {
                        it.copy(
                            filters = advancedFilters,
                            categoryTabs = tabs,
                            selectedCategory = chosenCategory,
                            isLoadingCatalog = false,
                            isRefreshingInBackground = false,
                            error = if (it.items.isEmpty()) pageRes.error else null,
                        )
                    }
                }
                is OttResult.Success -> {
                    if (seq != requestSeq) return@launch
                    val extraIds = provider.allContentProviderIds.filter { it.isNotBlank() && it != contentId }
                    val mergedItems = if (extraIds.isEmpty()) {
                        pageRes.data.items
                    } else {
                        val allItems = ArrayList<OttCatalogItem>(pageRes.data.items)
                        for (extraId in extraIds) {
                            val extraRes = dataSource.fetchCatalogPage(extraId, page = 0, limit = pageSize, selectedFilters = effectiveBaseFilters)
                            if (extraRes is OttResult.Success) {
                                allItems.addAll(extraRes.data.items)
                            }
                        }
                        allItems
                    }
                    val p = pageRes.data.copy(items = mergedItems)
                    _state.update {
                        it.copy(
                            filters = advancedFilters,
                            categoryTabs = tabs,
                            selectedCategory = chosenCategory,
                            items = filterItemsForCategory(dedupeItems(p.items), chosenCategory),
                            unsupportedCount = p.unsupportedCount,
                            currentPage = 0,
                            hasMore = p.hasMore && (p.items.isNotEmpty() || p.unsupportedCount > 0),
                            usedFallbackFilter = p.usedFallbackFilter,
                            isLoadingCatalog = false,
                            isRefreshingInBackground = false,
                            error = null,
                        )
                    }
                }
            }
        }
    }

    fun loadMoreSections() {
        val st = _state.value
        val placeholder = st.sections.lastOrNull { it.status == OttSectionStatus.NOT_LOADED }
        if (placeholder != null) {
            ensureSectionLoaded(placeholder.id)
            return
        }
        val contentId = st.selectedProvider?.contentProviderId ?: return
        if (st.isLoadingCatalog || st.isLoadingMoreSections || pendingSectionDefs.isEmpty()) return
        ensureSectionLoaded(pendingSectionDefs.first().id)
    }

    fun ensureSectionLoaded(sectionId: String) {
        val st = _state.value
        val contentId = st.selectedProvider?.contentProviderId ?: return
        if (st.isLoadingCatalog || st.isLoadingMoreSections) return
        val existingIdx = st.sections.indexOfFirst { it.id == sectionId }
        val target = st.sections.getOrNull(existingIdx) ?: pendingSectionDefs.firstOrNull { it.id == sectionId } ?: return
        if (target.status != OttSectionStatus.NOT_LOADED) return
        val seq = requestSeq

        _state.update { cur ->
            val updated = if (existingIdx >= 0) {
                cur.sections.map { if (it.id == sectionId) it.copy(status = OttSectionStatus.LOADING, error = null) else it }
            } else cur.sections
            cur.copy(isLoadingMoreSections = true, sections = updated)
        }

        sectionsJob?.cancel()
        sectionsJob = scope.launch {
            val startIdx = pendingSectionDefs.indexOfFirst { it.id == sectionId }.let { if (it >= 0) it else 0 }
            var idx = startIdx
            var added: OttSection? = null
            var probes = 0
            while (idx < pendingSectionDefs.size && probes < 4) {
                val cand = pendingSectionDefs[idx++]
                probes++
                val res = fetchSectionsBatch(contentId, listOf(cand), st.selectedCategory, st.selectedFilters).firstOrNull()
                if (seq != requestSeq) return@launch
                if (res != null) {
                    if (res.status == OttSectionStatus.EMPTY) {
                        confirmedEmptyGenresCount++
                    } else {
                        added = res
                        break
                    }
                }
            }
            pendingSectionDefs = pendingSectionDefs.drop(idx)
            _state.update { cur ->
                val base = cur.sections.filterNot { it.id == sectionId || it.status == OttSectionStatus.NOT_LOADED }
                val withAdded = if (added != null) base + added else base
                val finalSections = if (pendingSectionDefs.isNotEmpty() && withAdded.size < 24) {
                    withAdded + pendingSectionDefs.first().copy(status = OttSectionStatus.NOT_LOADED)
                } else withAdded
                cur.copy(
                    sections = finalSections,
                    hasMoreSections = pendingSectionDefs.isNotEmpty() && withAdded.size < 24,
                    isLoadingMoreSections = false,
                )
            }
        }
    }

    fun retrySection(sectionId: String) {
        val st = _state.value
        val contentId = st.selectedProvider?.contentProviderId ?: return
        val target = st.sections.firstOrNull { it.id == sectionId } ?: return
        if (target.status == OttSectionStatus.LOADING) return
        val seq = requestSeq
        _state.update { cur ->
            cur.copy(
                sections = cur.sections.map { if (it.id == sectionId) it.copy(status = OttSectionStatus.LOADING, error = null) else it },
            )
        }
        scope.launch {
            val loaded = fetchSectionsBatch(contentId, listOf(target), st.selectedCategory, st.selectedFilters).firstOrNull() ?: return@launch
            if (seq != requestSeq) return@launch
            _state.update { cur ->
                cur.copy(sections = cur.sections.map { if (it.id == sectionId) loaded else it })
            }
        }
    }

    private suspend fun fetchSectionsBatch(
        contentId: String,
        defs: List<OttSection>,
        category: OttCategoryTab?,
        filters: Map<String, String>,
    ): List<OttSection> = coroutineScope {
        defs.map { def ->
            async {
                sectionSemaphore.withPermit {
                    val effective = buildEffectiveFilters(category, def.filterOverrides, filters)
                    val cached = dataSource.peekCachedCatalogPage(contentId, 0, sectionPageSize, effective)
                    var failureError: OttError? = null
                    val page = if (cached != null && !cached.isStale) {
                        cached.data
                    } else {
                        when (val res = dataSource.fetchCatalogPage(contentId, page = 0, limit = sectionPageSize, selectedFilters = effective)) {
                            is OttResult.Success -> res.data
                            is OttResult.Failure -> {
                                failureError = res.error
                                cached?.data
                            }
                        }
                    }
                    if (page == null) {
                        return@withPermit def.copy(
                            items = emptyList(),
                            hasMore = false,
                            status = OttSectionStatus.ERROR,
                            error = failureError ?: OttError.NetworkFailure("Failed to load section"),
                        )
                    }
                    val deduped = filterItemsForCategory(dedupeItems(page.items), category)
                    if (deduped.isEmpty() && !page.hasMore) {
                        def.copy(items = emptyList(), hasMore = false, status = OttSectionStatus.EMPTY, error = null)
                    } else {
                        def.copy(items = deduped, hasMore = page.hasMore, status = OttSectionStatus.LOADED, error = null)
                    }
                }
            }
        }.awaitAll()
    }

    fun loadNextPage() {
        val st = _state.value
        val provider = st.selectedProvider ?: return
        val contentId = provider.primaryBrowsableId ?: return
        if (!provider.isBrowsable || st.isLoadingCatalog || st.isLoadingMore || !st.hasMore) return

        nextPageJob?.cancel()
        val seq = requestSeq
        val nextPage = st.currentPage + 1
        val effective = buildEffectiveFilters(st.selectedCategory, st.viewAllSection?.filterOverrides ?: emptyMap(), st.selectedFilters)
        _state.update { it.copy(isLoadingMore = true) }

        nextPageJob = scope.launch {
            when (val res = dataSource.fetchCatalogPage(contentId, nextPage, pageSize, effective)) {
                is OttResult.Failure -> {
                    if (seq != requestSeq) return@launch
                    _state.update { it.copy(isLoadingMore = false, error = res.error) }
                }
                is OttResult.Success -> {
                    if (seq != requestSeq) return@launch
                    val page = res.data
                    val existingKeys = _state.value.items.mapTo(HashSet()) { itemKey(it) }
                    val categoryFiltered = filterItemsForCategory(page.items, _state.value.selectedCategory)
                    val newItems = categoryFiltered.filter { existingKeys.add(itemKey(it)) }
                    val moreAvailable = page.hasMore && newItems.isNotEmpty()
                    _state.update {
                        it.copy(
                            items = it.items + newItems,
                            unsupportedCount = it.unsupportedCount + page.unsupportedCount,
                            currentPage = nextPage,
                            hasMore = moreAvailable,
                            isLoadingMore = false,
                        )
                    }
                }
            }
        }
    }

    fun openDetails(item: OttCatalogItem) {
        metadataJob?.cancel()
        val seq = ++metadataSeq
        _state.update {
            it.copy(
                selectedItem = item,
                selectedItemMetadata = null,
                isLoadingMetadata = false,
                lastFocusedItemKey = itemKey(item),
            )
        }
        val metaId = item.contentId?.takeIf { it.isNotBlank() } ?: item.id.takeIf { it.isNotBlank() } ?: return
        _state.update { it.copy(isLoadingMetadata = true) }
        metadataJob = scope.launch {
            val res = dataSource.fetchContentMetadata(metaId, item.providerId)
            if (seq != metadataSeq) return@launch
            val current = _state.value.selectedItem
            val currentId = current?.contentId?.takeIf { it.isNotBlank() } ?: current?.id
            if (currentId != metaId) return@launch
            _state.update {
                it.copy(
                    selectedItemMetadata = (res as? OttResult.Success)?.data,
                    isLoadingMetadata = false,
                )
            }
        }
    }

    fun refreshMetadataForTrailer(item: OttCatalogItem) {
        val metaId = item.contentId?.takeIf { it.isNotBlank() } ?: item.id.takeIf { it.isNotBlank() } ?: return
        metadataJob?.cancel()
        val seq = ++metadataSeq
        metadataJob = scope.launch {
            val res = dataSource.fetchContentMetadata(metaId, item.providerId, forceRefresh = true)
            if (seq != metadataSeq) return@launch
            val current = _state.value.selectedItem
            val currentId = current?.contentId?.takeIf { it.isNotBlank() } ?: current?.id
            if (currentId != metaId) return@launch
            val fresh = (res as? OttResult.Success)?.data ?: return@launch
            _state.update { it.copy(selectedItemMetadata = fresh) }
        }
    }

    fun closeDetails() {
        metadataJob?.cancel()
        metadataSeq++
        _state.update { it.copy(selectedItem = null, selectedItemMetadata = null, isLoadingMetadata = false) }
    }

    fun markFocusedItem(item: OttCatalogItem) {
        _state.update { it.copy(lastFocusedItemKey = itemKey(item)) }
    }

    fun moreLikeThisFor(item: OttCatalogItem, limit: Int = 10): List<OttCatalogItem> {
        val st = _state.value
        val pool = dedupeItems(st.sections.flatMap { it.items } + st.items)
        val itemGenres = item.genres.map { it.lowercase() }.toSet()
        val currentKey = itemKey(item)
        val sameGenre = if (itemGenres.isNotEmpty()) {
            pool.filter { cand ->
                itemKey(cand) != currentKey &&
                    cand.genres.any { it.lowercase() in itemGenres }
            }
        } else emptyList()
        if (sameGenre.isNotEmpty()) return sameGenre.take(limit)
        return pool.filter { cand ->
            itemKey(cand) != currentKey && cand.streamType == item.streamType
        }.take(limit)
    }

    fun onAccountCleared() {
        resetForUnavailable()
        dataSource.clearCache()
    }

    fun onAccountChanged() {
        onAccountCleared()
        if (!isAvailable) return
        loadProviders()
    }

    companion object {
        fun itemKey(item: OttCatalogItem): String = "${item.streamType.wireValue}:${item.id}"

        private fun dedupeItems(items: List<OttCatalogItem>): List<OttCatalogItem> {
            val seen = HashSet<String>(items.size)
            return items.filter { seen.add(itemKey(it)) }
        }

        private fun filterItemsForCategory(
            items: List<OttCatalogItem>,
            category: OttCategoryTab?,
        ): List<OttCatalogItem> {
            val isMoviesOnly = category != null && !category.key.isNullOrBlank() &&
                category.label.contains("movie", ignoreCase = true)
            if (!isMoviesOnly) return items
            return items.filterNot { OttRepository.classifyContentKind(it) == OttRepository.OttContentKind.SHOW }
        }

        internal fun buildEffectiveFilters(
            category: OttCategoryTab?,
            sectionOverrides: Map<String, String>,
            userFilters: Map<String, String>,
        ): Map<String, String> = buildMap {
            if (category?.filterName != null && !category.key.isNullOrBlank()) {
                put(category.filterName, category.key)
            }
            putAll(sectionOverrides)
            putAll(userFilters)
        }

        internal fun classifyFilters(
            groups: List<OttFilterGroup>,
        ): Triple<OttFilterGroup?, OttFilterGroup?, List<OttFilterGroup>> {
            val categoryGroup = groups.firstOrNull { g ->
                val n = g.filterName.lowercase()
                n.contains("type") || n.contains("category") ||
                    (!n.contains("genre") && !n.contains("lang") &&
                        g.values.any { v -> v.label.contains("movie", ignoreCase = true) || v.label.contains("show", ignoreCase = true) })
            }
            val genreGroup = groups.firstOrNull { g ->
                g != categoryGroup && g.filterName.contains("genre", ignoreCase = true)
            }
            val advanced = groups.filter { it != categoryGroup }
            return Triple(categoryGroup, genreGroup, advanced)
        }

        internal fun buildCategoryTabs(categoryGroup: OttFilterGroup?): List<OttCategoryTab> {
            if (categoryGroup == null) return emptyList()
            val tabs = categoryGroup.values
                .filterNot { it.key.equals("all", ignoreCase = true) }
                .map { OttCategoryTab(categoryGroup.filterName, it.key, it.label) }
            return tabs + OttCategoryTab(categoryGroup.filterName, null, "All Content")
        }

        internal fun defaultCategoryTab(tabs: List<OttCategoryTab>): OttCategoryTab {
            return tabs.firstOrNull {
                it.label.contains("movie", ignoreCase = true) || (it.key?.contains("movie", ignoreCase = true) == true)
            } ?: tabs.firstOrNull { it.key == null }
            ?: OttCategoryTab(null, null, "All Content")
        }
    }
}

class OttViewModel(application: Application) : AndroidViewModel(application) {
    private val appContext = application.applicationContext
    private val settings = SettingsManager(appContext)
    private var lastAccountKey: String? = null
    private var observedFirstAccount = false

    private val controller = OttController(
        dataSource = object : OttDataSource {
            override suspend fun fetchProviders() =
                OttRepository.fetchProviders(appContext, forceRefresh = false)
            override suspend fun fetchProvidersFresh() =
                OttRepository.fetchProviders(appContext, forceRefresh = true)
            override suspend fun fetchProviderFilters(contentProviderId: String) =
                OttRepository.fetchProviderFilters(appContext, contentProviderId, forceRefresh = false)
            override suspend fun fetchProviderFiltersFresh(contentProviderId: String) =
                OttRepository.fetchProviderFilters(appContext, contentProviderId, forceRefresh = true)
            override suspend fun fetchCatalogPage(
                contentProviderId: String,
                page: Int,
                limit: Int,
                selectedFilters: Map<String, String>,
            ) = OttRepository.fetchCatalogPage(appContext, contentProviderId, page, limit, selectedFilters, forceRefresh = false)
            override suspend fun fetchCatalogPageFresh(
                contentProviderId: String,
                page: Int,
                limit: Int,
                selectedFilters: Map<String, String>,
            ) = OttRepository.fetchCatalogPage(appContext, contentProviderId, page, limit, selectedFilters, forceRefresh = true)
            override suspend fun peekCachedProviders() = OttRepository.peekCachedProviders(appContext)
            override suspend fun peekCachedFilters(contentProviderId: String) =
                OttRepository.peekCachedProviderFilters(appContext, contentProviderId)
            override suspend fun peekCachedCatalogPage(
                contentProviderId: String,
                page: Int,
                limit: Int,
                selectedFilters: Map<String, String>,
            ) = OttRepository.peekCachedCatalogPage(appContext, contentProviderId, page, limit, selectedFilters)
            override suspend fun fetchContentMetadata(
                contentId: String,
                providerId: String?,
                forceRefresh: Boolean,
            ) = OttContentMetadataRepository.fetchMetadata(appContext, contentId, providerId, forceRefresh = forceRefresh)
            override fun clearCache() {
                OttRepository.clearAccountCache(appContext)
                OttContentMetadataRepository.clearAccountCache(appContext)
            }
        },
        scope = viewModelScope,
    )

    val state: StateFlow<OttUiState> = controller.state
    val isAvailable: StateFlow<Boolean> = controller.isAvailableFlow

    init {
        OttRepository.debugLogging = (appContext.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        viewModelScope.launch {
            combine(
                settings.ottEnabledFlow,
                settings.jioEnabledFlow,
                settings.authDataFlow.map { auth -> auth?.let { "${it.crmid}:${it.uniqueId}:${it.userId}" } },
            ) { ottEnabled, jioEnabled, accountKey ->
                Triple(ottEnabled, jioEnabled, accountKey)
            }
                .distinctUntilChanged()
                .collect { (ottEnabled, jioEnabled, accountKey) ->
                    controller.setAvailable(ottEnabled && jioEnabled && accountKey != null)
                    OttContentMetadataRepository.setAccountScope(accountKey)
                    if (!observedFirstAccount) {
                        observedFirstAccount = true
                        lastAccountKey = accountKey
                        controller.setAccountKey(accountKey)
                        if (accountKey == null) controller.onAccountCleared()
                    } else if (accountKey == null) {
                        lastAccountKey = null
                        controller.setAccountKey(null)
                        controller.onAccountCleared()
                    } else if (accountKey != lastAccountKey) {
                        lastAccountKey = accountKey
                        controller.setAccountKey(accountKey)
                        controller.onAccountChanged()
                    }
                }
        }
    }

    fun setAvailable(available: Boolean) = controller.setAvailable(available)
    fun loadProvidersIfNeeded() = controller.loadProvidersIfNeeded()
    fun loadProviders(forceRefresh: Boolean = false) = controller.loadProviders(forceRefresh)
    fun refreshProviders() = controller.loadProviders(forceRefresh = true)
    fun selectProvider(provider: OttProvider) = controller.selectProvider(provider)
    fun selectCategory(category: OttCategoryTab) = controller.selectCategory(category)
    fun selectFilter(filterName: String, key: String?) = controller.selectFilter(filterName, key)
    fun openViewAll(section: OttSection) = controller.openViewAll(section)
    fun closeViewAll() = controller.closeViewAll()
    fun updateScrollPosition(index: Int, offset: Int) = controller.updateScrollPosition(index, offset)
    fun loadMoreSections() = controller.loadMoreSections()
    fun ensureSectionLoaded(sectionId: String) = controller.ensureSectionLoaded(sectionId)
    fun retrySection(sectionId: String) = controller.retrySection(sectionId)
    fun loadNextPage() = controller.loadNextPage()
    fun retry() = controller.retry()
    fun openDetails(item: OttCatalogItem) = controller.openDetails(item)
    fun refreshMetadataForTrailer(item: OttCatalogItem) = controller.refreshMetadataForTrailer(item)
    fun closeDetails() = controller.closeDetails()
    fun markFocusedItem(item: OttCatalogItem) = controller.markFocusedItem(item)
    fun moreLikeThisFor(item: OttCatalogItem): List<OttCatalogItem> = controller.moreLikeThisFor(item)
    suspend fun searchCached(query: String): OttRepository.OttSearchResult = OttRepository.searchCachedCatalog(appContext, query)
}
