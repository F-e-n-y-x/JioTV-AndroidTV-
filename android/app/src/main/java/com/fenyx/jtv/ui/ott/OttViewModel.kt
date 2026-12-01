package com.fenyx.jtv.ui.ott

import android.app.Application
import androidx.compose.runtime.Immutable
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.fenyx.jtv.data.OttCatalogItem
import com.fenyx.jtv.data.OttCatalogPage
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
    val lastFocusedItemKey: String? = null,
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
    fun clearCache()
}

internal class OttController(
    private val dataSource: OttDataSource,
    private val scope: CoroutineScope,
    private val pageSize: Int = 30,
    private val sectionPageSize: Int = 15,
    private val initialSectionsCount: Int = 1,
    private val sectionBatchSize: Int = 1,
) {
    private val _state = MutableStateFlow(OttUiState())
    val state: StateFlow<OttUiState> = _state.asStateFlow()

    private var providersJob: Job? = null
    private var catalogJob: Job? = null
    private var nextPageJob: Job? = null
    private var sectionsJob: Job? = null
    private var providersSeq: Long = 0L
    private var requestSeq: Long = 0L

    private var pendingSectionDefs: List<OttSection> = emptyList()
    private var rawFiltersProviderId: String? = null
    private var rawFilters: List<OttFilterGroup> = emptyList()
    private val sectionSemaphore = Semaphore(1)

    fun loadProvidersIfNeeded() {
        val st = _state.value
        if (st.providers.isEmpty() && !st.isLoadingProviders) {
            loadProviders()
        }
    }

    fun loadProviders() {
        providersJob?.cancel()
        catalogJob?.cancel()
        nextPageJob?.cancel()
        sectionsJob?.cancel()
        val pSeq = ++providersSeq
        requestSeq++
        _state.update {
            it.copy(
                isLoadingProviders = true,
                isLoadingCatalog = false,
                isLoadingMore = false,
                error = null,
            )
        }
        providersJob = scope.launch {
            val cachedSnap = dataSource.peekCachedProviders()
            if (pSeq != providersSeq) return@launch
            if (cachedSnap != null && cachedSnap.data.isNotEmpty()) {
                OttRepository.logUiEvent("stage=providers_cache hit=true stale=${cachedSnap.isStale} count=${cachedSnap.data.size}")
                applyProvidersResult(cachedSnap.data, isBackgroundRefreshing = cachedSnap.isStale)
                if (!cachedSnap.isStale) return@launch
            } else {
                OttRepository.logUiEvent("stage=providers_cache hit=false")
            }

            val res = if (cachedSnap?.isStale == true) dataSource.fetchProvidersFresh() else dataSource.fetchProviders()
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
                    val shouldReloadContent = _state.value.providers.isEmpty() ||
                        _state.value.selectedProvider == null ||
                        res.data.none { it.entitlementId == _state.value.selectedProvider?.entitlementId }
                    if (shouldReloadContent) {
                        applyProvidersResult(res.data, isBackgroundRefreshing = false)
                    } else {
                        _state.update {
                            it.copy(
                                providers = res.data,
                                isLoadingProviders = false,
                                isRefreshingInBackground = false,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun applyProvidersResult(list: List<OttProvider>, isBackgroundRefreshing: Boolean) {
        val currentId = _state.value.selectedProvider?.entitlementId
        val nextSelected = list.firstOrNull { it.entitlementId == currentId }
            ?: list.firstOrNull { it.isResolved }
            ?: list.firstOrNull()
        _state.update {
            it.copy(
                providers = list,
                selectedProvider = nextSelected,
                isLoadingProviders = false,
                isRefreshingInBackground = isBackgroundRefreshing,
                error = null,
            )
        }
        if (nextSelected != null) {
            loadProviderContent(nextSelected, category = null, filters = emptyMap(), useDefaultCategory = true)
        }
    }

    fun selectProvider(provider: OttProvider) {
        if (_state.value.selectedProvider?.entitlementId == provider.entitlementId &&
            (_state.value.sections.isNotEmpty() || _state.value.items.isNotEmpty())
        ) return
        OttRepository.logUiEvent("stage=select_provider name='${provider.name}' contentId=${provider.contentProviderId}")
        loadProviderContent(provider, category = null, filters = emptyMap(), useDefaultCategory = true)
    }

    fun selectCategory(category: OttCategoryTab) {
        val provider = _state.value.selectedProvider ?: return
        if (_state.value.selectedCategory == category && _state.value.viewAllSection == null) return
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
        val contentId = provider.contentProviderId ?: return
        if (!provider.isResolved) return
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
                    _state.update {
                        it.copy(
                            items = dedupeItems(p.items),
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
        val st = _state.value
        val provider = st.selectedProvider
        when {
            st.providers.isEmpty() || st.error is OttError.AuthExpired -> loadProviders()
            st.viewAllSection != null -> openViewAll(st.viewAllSection)
            provider != null -> loadProviderContent(provider, st.selectedCategory, st.selectedFilters, useDefaultCategory = st.selectedCategory == null)
            else -> loadProviders()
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
        val contentId = provider.contentProviderId

        if (!provider.isResolved || contentId.isNullOrBlank()) {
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
                    error = OttError.UnresolvedProvider(provider.name),
                    selectedItem = null,
                )
            }
            return
        }

        val switchingProvider = _state.value.selectedProvider?.contentProviderId != contentId
        pendingSectionDefs = emptyList()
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
            val sectionDefs = if (genreGroup != null && !hasGenreSelected) {
                genreGroup.values.map { v ->
                    OttSection(
                        id = "${chosenCategory.key ?: "all"}:${genreGroup.filterName}:${v.key}",
                        title = v.label,
                        filterOverrides = mapOf(genreGroup.filterName to v.key),
                        items = emptyList(),
                    )
                }
            } else emptyList()

            OttRepository.logUiEvent(
                "stage=filters_classified providerId=$contentId groups=${loadedFilters.map { "${it.filterName}(${it.values.size})" }} category='${chosenCategory.label}' genreCount=${genreGroup?.values?.size ?: 0} sections=${sectionDefs.size} fallbackGrid=${sectionDefs.isEmpty()}"
            )

            if (sectionDefs.isNotEmpty()) {
                val initialCount = initialSectionsCount.coerceAtMost(sectionDefs.size)
                val allSectionContainers = sectionDefs.mapIndexed { idx, def ->
                    def.copy(
                        status = if (idx < initialCount) OttSectionStatus.LOADING else OttSectionStatus.NOT_LOADED
                    )
                }
                pendingSectionDefs = sectionDefs.drop(initialCount)
                _state.update {
                    it.copy(
                        filters = advancedFilters,
                        categoryTabs = tabs,
                        selectedCategory = chosenCategory,
                        sections = allSectionContainers,
                        hasMoreSections = pendingSectionDefs.isNotEmpty(),
                        isLoadingCatalog = false,
                        error = null,
                    )
                }
                val initialDefs = sectionDefs.take(initialCount)
                val loadedSections = fetchSectionsBatch(contentId, initialDefs, chosenCategory, filters)
                if (seq != requestSeq) return@launch
                if (loadedSections.any { it.status == OttSectionStatus.LOADED || it.status == OttSectionStatus.ERROR }) {
                    val byId = loadedSections.associateBy { it.id }
                    _state.update { cur ->
                        cur.copy(sections = cur.sections.map { byId[it.id] ?: it })
                    }
                    return@launch
                }
                pendingSectionDefs = emptyList()
                _state.update { it.copy(sections = emptyList(), hasMoreSections = false, isLoadingCatalog = true) }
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
                    val p = pageRes.data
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
        val contentId = st.selectedProvider?.contentProviderId ?: return
        if (st.isLoadingCatalog || st.isLoadingMoreSections || pendingSectionDefs.isEmpty()) return
        sectionsJob?.cancel()
        val seq = requestSeq
        val batch = pendingSectionDefs.take(sectionBatchSize)
        val remaining = pendingSectionDefs.drop(sectionBatchSize)
        val batchIds = batch.mapTo(HashSet()) { it.id }
        _state.update { cur ->
            cur.copy(
                isLoadingMoreSections = true,
                sections = cur.sections.map { s ->
                    if (s.id in batchIds && s.status == OttSectionStatus.NOT_LOADED) s.copy(status = OttSectionStatus.LOADING) else s
                },
            )
        }

        sectionsJob = scope.launch {
            val loaded = fetchSectionsBatch(contentId, batch, st.selectedCategory, st.selectedFilters)
            if (seq != requestSeq) return@launch
            pendingSectionDefs = remaining
            val byId = loaded.associateBy { it.id }
            _state.update { cur ->
                cur.copy(
                    sections = cur.sections.map { byId[it.id] ?: it },
                    hasMoreSections = remaining.isNotEmpty(),
                    isLoadingMoreSections = false,
                )
            }
        }
    }

    fun ensureSectionLoaded(sectionId: String) {
        val st = _state.value
        val contentId = st.selectedProvider?.contentProviderId ?: return
        val target = st.sections.firstOrNull { it.id == sectionId } ?: return
        if (target.status != OttSectionStatus.NOT_LOADED) return
        pendingSectionDefs = pendingSectionDefs.filterNot { it.id == sectionId }
        val seq = requestSeq
        _state.update { cur ->
            cur.copy(
                hasMoreSections = pendingSectionDefs.isNotEmpty(),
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
                    val deduped = dedupeItems(page.items)
                    if (deduped.isEmpty()) {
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
        val contentId = provider.contentProviderId ?: return
        if (!provider.isResolved || st.isLoadingCatalog || st.isLoadingMore || !st.hasMore) return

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
                    val newItems = page.items.filter { existingKeys.add(itemKey(it)) }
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
        _state.update { it.copy(selectedItem = item, lastFocusedItemKey = itemKey(item)) }
    }

    fun closeDetails() {
        _state.update { it.copy(selectedItem = null) }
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
        providersJob?.cancel()
        catalogJob?.cancel()
        nextPageJob?.cancel()
        sectionsJob?.cancel()
        providersSeq++
        requestSeq++
        pendingSectionDefs = emptyList()
        rawFiltersProviderId = null
        rawFilters = emptyList()
        dataSource.clearCache()
        _state.value = OttUiState()
    }

    fun onAccountChanged() {
        onAccountCleared()
        loadProviders()
    }

    companion object {
        fun itemKey(item: OttCatalogItem): String = "${item.streamType.wireValue}:${item.id}"

        private fun dedupeItems(items: List<OttCatalogItem>): List<OttCatalogItem> {
            val seen = HashSet<String>(items.size)
            return items.filter { seen.add(itemKey(it)) }
        }

        private fun buildEffectiveFilters(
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
            val tabs = categoryGroup.values.map { OttCategoryTab(categoryGroup.filterName, it.key, it.label) }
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
            override fun clearCache() = OttRepository.clearAccountCache(appContext)
        },
        scope = viewModelScope,
    )

    val state: StateFlow<OttUiState> = controller.state

    init {
        OttRepository.debugLogging = (appContext.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE) != 0
        viewModelScope.launch {
            settings.authDataFlow
                .map { auth -> auth?.let { "${it.crmid}:${it.uniqueId}:${it.userId}" } }
                .distinctUntilChanged()
                .collect { accountKey ->
                    if (!observedFirstAccount) {
                        observedFirstAccount = true
                        lastAccountKey = accountKey
                        if (accountKey == null) controller.onAccountCleared()
                    } else if (accountKey == null) {
                        lastAccountKey = null
                        controller.onAccountCleared()
                    } else if (accountKey != lastAccountKey) {
                        lastAccountKey = accountKey
                        controller.onAccountChanged()
                    }
                }
        }
    }

    fun loadProvidersIfNeeded() = controller.loadProvidersIfNeeded()
    fun loadProviders() = controller.loadProviders()
    fun selectProvider(provider: OttProvider) = controller.selectProvider(provider)
    fun selectCategory(category: OttCategoryTab) = controller.selectCategory(category)
    fun selectFilter(filterName: String, key: String?) = controller.selectFilter(filterName, key)
    fun openViewAll(section: OttSection) = controller.openViewAll(section)
    fun closeViewAll() = controller.closeViewAll()
    fun loadMoreSections() = controller.loadMoreSections()
    fun ensureSectionLoaded(sectionId: String) = controller.ensureSectionLoaded(sectionId)
    fun retrySection(sectionId: String) = controller.retrySection(sectionId)
    fun loadNextPage() = controller.loadNextPage()
    fun retry() = controller.retry()
    fun openDetails(item: OttCatalogItem) = controller.openDetails(item)
    fun closeDetails() = controller.closeDetails()
    fun markFocusedItem(item: OttCatalogItem) = controller.markFocusedItem(item)
    fun moreLikeThisFor(item: OttCatalogItem): List<OttCatalogItem> = controller.moreLikeThisFor(item)
    suspend fun searchCached(query: String): OttRepository.OttSearchResult = OttRepository.searchCachedCatalog(appContext, query)
}
