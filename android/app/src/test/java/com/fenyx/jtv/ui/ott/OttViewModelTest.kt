package com.fenyx.jtv.ui.ott

import com.fenyx.jtv.R
import com.fenyx.jtv.data.OttCatalogItem
import com.fenyx.jtv.data.OttCatalogPage
import com.fenyx.jtv.data.OttEntitlementStatus
import com.fenyx.jtv.data.OttError
import com.fenyx.jtv.data.OttFilterGroup
import com.fenyx.jtv.data.OttFilterValue
import com.fenyx.jtv.data.OttProvider
import com.fenyx.jtv.data.OttRepository
import com.fenyx.jtv.data.OttResult
import com.fenyx.jtv.data.OttStreamType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OttViewModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun item(id: String, title: String = "Title $id") = OttCatalogItem(
        id = id,
        title = title,
        subtitle = "Action",
        description = "Desc $id",
        imageUrl = null,
        streamType = OttStreamType.VOD,
        providerId = "200",
        channelId = null,
        contentId = id,
        subCategoryId = "sc-$id",
    )

    @Test
    fun unavailableController_performsZeroProviderFetchesOnInitLoginAndAccountSwitch() = runTest(testDispatcher) {
        val p1 = OttProvider("Z1", "200", "Provider One", null, emptyList(), OttEntitlementStatus.CONFIRMED_ACTIVE)
        var fetchCalls = 0
        var freshCalls = 0
        var peekCalls = 0

        val source = object : OttDataSource {
            override suspend fun peekCachedProviders(): OttRepository.CachedSnapshot<List<OttProvider>>? {
                peekCalls++
                return OttRepository.CachedSnapshot(listOf(p1), isStale = false)
            }
            override suspend fun fetchProviders(): OttResult<List<OttProvider>> {
                fetchCalls++
                return OttResult.Success(listOf(p1))
            }
            override suspend fun fetchProvidersFresh(): OttResult<List<OttProvider>> {
                freshCalls++
                return OttResult.Success(listOf(p1))
            }
            override suspend fun fetchProviderFilters(contentProviderId: String) = OttResult.Success(emptyList<OttFilterGroup>())
            override suspend fun fetchCatalogPage(
                contentProviderId: String,
                page: Int,
                limit: Int,
                selectedFilters: Map<String, String>,
            ) = OttResult.Success(OttCatalogPage(contentProviderId, page, limit, listOf(item("1")), 0, false))
            override fun clearCache() {}
        }

        val controller = OttController(source, this, initialAvailable = false)
        assertFalse(controller.isAvailableFlow.value)

        controller.loadProvidersIfNeeded()
        controller.loadProviders()
        controller.loadProviders(forceRefresh = true)
        controller.retry()
        controller.setAccountKey("acct-1")
        controller.onAccountChanged()
        advanceUntilIdle()

        assertEquals(0, peekCalls)
        assertEquals(0, fetchCalls)
        assertEquals(0, freshCalls)
        assertTrue(controller.state.value.providers.isEmpty())
        assertFalse(controller.state.value.isLoadingProviders)

        // Enabling availability later allows provider loads to proceed (cached peek + fresh refresh)
        controller.setAvailable(true)
        assertTrue(controller.isAvailableFlow.value)
        controller.loadProvidersIfNeeded()
        advanceUntilIdle()
        assertEquals(1, peekCalls)
        assertEquals(0, fetchCalls)
        assertEquals(1, controller.state.value.providers.size)

        controller.loadProviders(forceRefresh = true)
        advanceUntilIdle()
        assertEquals(1, freshCalls)
    }

    @Test
    fun setAvailableFalse_andResetForUnavailable_cancelActiveJobsAndResetState() = runTest(testDispatcher) {
        val p1 = OttProvider("Z1", "200", "Slow Provider", null, emptyList(), OttEntitlementStatus.CONFIRMED_ACTIVE)
        var catalogCancelled = false
        var freshCompleted = false

        val source = object : OttDataSource {
            override suspend fun fetchProviders() = OttResult.Success(listOf(p1))
            override suspend fun fetchProvidersFresh(): OttResult<List<OttProvider>> {
                delay(1_000)
                freshCompleted = true
                return OttResult.Success(listOf(p1))
            }
            override suspend fun fetchProviderFilters(contentProviderId: String) = OttResult.Success(emptyList<OttFilterGroup>())
            override suspend fun fetchCatalogPage(
                contentProviderId: String,
                page: Int,
                limit: Int,
                selectedFilters: Map<String, String>,
            ): OttResult<OttCatalogPage> {
                try {
                    delay(1_000)
                    return OttResult.Success(OttCatalogPage(contentProviderId, page, limit, listOf(item("1")), 0, false))
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    catalogCancelled = true
                    throw ce
                }
            }
            override fun clearCache() {}
        }

        val controller = OttController(source, this, initialAvailable = true)
        controller.loadProviders()
        runCurrent()
        assertTrue(controller.state.value.isLoadingCatalog)

        // Turning availability off cancels in-flight catalog job and resets OttUiState
        controller.setAvailable(false)
        advanceUntilIdle()
        assertFalse(controller.isAvailableFlow.value)
        assertTrue(catalogCancelled)
        assertEquals(OttUiState(), controller.state.value)

        // Also verify resetForUnavailable cancels an active refresh job and resets state
        controller.setAvailable(true)
        controller.loadProviders(forceRefresh = true)
        runCurrent()
        controller.resetForUnavailable()
        advanceUntilIdle()
        assertFalse(freshCompleted)
        assertEquals(OttUiState(), controller.state.value)
    }

    @Test
    fun providerLoad_selection_paginationLoopGuard_andDetailsPreservation() = runTest(testDispatcher) {
        val p1 = OttProvider("Z1", "200", "Provider One", null, emptyList(), OttEntitlementStatus.CONFIRMED_ACTIVE)
        val p2 = OttProvider("Z2", null, "Unresolved Two", null, emptyList(), OttEntitlementStatus.PURCHASABLE_OR_LEGACY)

        val source = object : OttDataSource {
            var cacheCleared = false
            override suspend fun fetchProviders() = OttResult.Success(listOf(p1, p2))
            override suspend fun fetchProviderFilters(contentProviderId: String) = OttResult.Success(
                listOf(OttFilterGroup("language", listOf(OttFilterValue("hi", "Hindi"))))
            )
            override suspend fun fetchCatalogPage(
                contentProviderId: String,
                page: Int,
                limit: Int,
                selectedFilters: Map<String, String>,
            ): OttResult<OttCatalogPage> = when (page) {
                0 -> OttResult.Success(OttCatalogPage(contentProviderId, 0, limit, listOf(item("1")), 0, hasMore = true))
                else -> OttResult.Success(OttCatalogPage(contentProviderId, page, limit, listOf(item("1")), 0, hasMore = true))
            }
            override fun clearCache() { cacheCleared = true }
        }

        val controller = OttController(source, this, pageSize = 1, initialAvailable = true)
        controller.loadProviders()
        advanceUntilIdle()

        assertEquals(2, controller.state.value.providers.size)
        assertEquals("200", controller.state.value.selectedProvider?.contentProviderId)
        assertEquals(1, controller.state.value.items.size)
        assertTrue(controller.state.value.hasMore)

        controller.loadNextPage()
        advanceUntilIdle()
        assertEquals(1, controller.state.value.items.size)
        assertFalse(controller.state.value.hasMore)

        controller.openDetails(controller.state.value.items.first())
        assertEquals("sc-1", controller.state.value.selectedItem?.subCategoryId)
        controller.closeDetails()
        assertNull(controller.state.value.selectedItem)

        controller.selectProvider(p2)
        advanceUntilIdle()
        assertTrue(controller.state.value.error is OttError.UnresolvedProvider)

        controller.onAccountCleared()
        assertTrue(source.cacheCleared)
        assertTrue(controller.state.value.providers.isEmpty())
    }

    @Test
    fun providerSwitch_cancelsOutdatedCatalogRequest_andRetryRecovers() = runTest(testDispatcher) {
        val p1 = OttProvider("Z1", "200", "Slow Provider", null, emptyList(), OttEntitlementStatus.CONFIRMED_ACTIVE)
        val p2 = OttProvider("Z2", "300", "Fast Provider", null, emptyList(), OttEntitlementStatus.CONFIRMED_ACTIVE)
        var failNext = true

        val source = object : OttDataSource {
            override suspend fun fetchProviders() = OttResult.Success(listOf(p1, p2))
            override suspend fun fetchProviderFilters(contentProviderId: String) = OttResult.Success(emptyList<OttFilterGroup>())
            override suspend fun fetchCatalogPage(
                contentProviderId: String,
                page: Int,
                limit: Int,
                selectedFilters: Map<String, String>,
            ): OttResult<OttCatalogPage> {
                if (contentProviderId == "200") {
                    delay(1_000)
                    return OttResult.Success(OttCatalogPage("200", 0, limit, listOf(item("stale")), 0, false))
                }
                if (failNext) {
                    failNext = false
                    return OttResult.Failure(OttError.NetworkFailure("timeout"))
                }
                return OttResult.Success(OttCatalogPage("300", 0, limit, listOf(item("fresh")), 0, false))
            }
            override fun clearCache() {}
        }

        val controller = OttController(source, this, pageSize = 10, initialAvailable = true)
        controller.loadProviders()
        runCurrent()
        controller.selectProvider(p2)
        advanceUntilIdle()

        assertEquals("300", controller.state.value.selectedProvider?.contentProviderId)
        assertTrue(controller.state.value.error is OttError.NetworkFailure)
        assertTrue(controller.state.value.items.isEmpty())

        controller.retry()
        advanceUntilIdle()
        assertNull(controller.state.value.error)
        assertEquals(listOf("fresh"), controller.state.value.items.map { it.id })
    }

    @Test
    fun defaultMoviesCategory_sectionDeduplication_viewAll_andMoreLikeThis() = runTest(testDispatcher) {
        val p1 = OttProvider("Z1", "200", "SonyLIV", null, emptyList(), OttEntitlementStatus.CONFIRMED_ACTIVE)
        val movie1 = item("m1", "Movie 1").copy(genres = listOf("Action", "Thriller"))
        val movie2 = item("m2", "Movie 2").copy(genres = listOf("Thriller"))
        val movie3 = item("m3", "Movie 3").copy(genres = listOf("Comedy"))

        val source = object : OttDataSource {
            override suspend fun fetchProviders() = OttResult.Success(listOf(p1))
            override suspend fun fetchProviderFilters(contentProviderId: String) = OttResult.Success(
                listOf(
                    OttFilterGroup("type", listOf(OttFilterValue("shows", "Shows"), OttFilterValue("movies", "Movies"))),
                    OttFilterGroup("genre", listOf(OttFilterValue("action", "Action"), OttFilterValue("comedy", "Comedy"))),
                )
            )
            override suspend fun fetchCatalogPage(
                contentProviderId: String,
                page: Int,
                limit: Int,
                selectedFilters: Map<String, String>,
            ): OttResult<OttCatalogPage> {
                val items = when (selectedFilters["genre"]) {
                    "action" -> listOf(movie1, movie1, movie2)
                    "comedy" -> listOf(movie3)
                    else -> listOf(movie1, movie2, movie3)
                }
                return OttResult.Success(OttCatalogPage(contentProviderId, page, limit, items, 0, hasMore = false))
            }
            override fun clearCache() {}
        }

        val controller = OttController(source, this, initialAvailable = true)
        controller.loadProviders()
        advanceUntilIdle()

        val st = controller.state.value
        assertEquals("movies", st.selectedCategory?.key)
        assertEquals(listOf("Shows", "Movies", "All Content"), st.categoryTabs.map { it.label })
        assertEquals(2, st.sections.size)
        assertEquals(listOf("m1", "m2"), st.sections[0].items.map { it.id })

        controller.openViewAll(st.sections[0])
        advanceUntilIdle()
        assertEquals("Action", controller.state.value.viewAllSection?.title)
        assertEquals(listOf("m1", "m2"), controller.state.value.items.map { it.id })

        controller.closeViewAll()
        assertNull(controller.state.value.viewAllSection)

        controller.selectCategory(st.categoryTabs.first { it.key == "shows" })
        advanceUntilIdle()
        assertEquals("shows", controller.state.value.selectedCategory?.key)
    }

    @Test
    fun sectionStates_preserveStableIdsDuringAsyncLoad_handleEmptyErrorAndRetry() = runTest(testDispatcher) {
        val p1 = OttProvider("Z1", "200", "SonyLIV", null, emptyList(), OttEntitlementStatus.CONFIRMED_ACTIVE)
        var failDramaOnce = true

        val source = object : OttDataSource {
            override suspend fun fetchProviders() = OttResult.Success(listOf(p1))
            override suspend fun fetchProviderFilters(contentProviderId: String) = OttResult.Success(
                listOf(
                    OttFilterGroup(
                        "genre",
                        listOf(
                            OttFilterValue("action", "Action"),
                            OttFilterValue("emptyg", "Empty Genre"),
                            OttFilterValue("drama", "Drama"),
                            OttFilterValue("scifi", "Sci-Fi"),
                        )
                    )
                )
            )
            override suspend fun fetchCatalogPage(
                contentProviderId: String,
                page: Int,
                limit: Int,
                selectedFilters: Map<String, String>,
            ): OttResult<OttCatalogPage> {
                return when (selectedFilters["genre"]) {
                    "action" -> {
                        delay(100)
                        OttResult.Success(OttCatalogPage(contentProviderId, 0, limit, listOf(item("a1")), 0, false))
                    }
                    "emptyg" -> OttResult.Success(OttCatalogPage(contentProviderId, 0, limit, emptyList(), 0, false))
                    "drama" -> if (failDramaOnce) {
                        failDramaOnce = false
                        OttResult.Failure(OttError.NetworkFailure("timeout"))
                    } else {
                        OttResult.Success(OttCatalogPage(contentProviderId, 0, limit, listOf(item("d1")), 0, false))
                    }
                    else -> OttResult.Success(OttCatalogPage(contentProviderId, 0, limit, listOf(item("s1")), 0, false))
                }
            }
            override fun clearCache() {}
        }

        val controller = OttController(source, this, initialSectionsCount = 3, initialAvailable = true)
        controller.loadProviders()
        advanceUntilIdle()

        val afterInit = controller.state.value
        assertEquals(listOf("Action", "Drama"), afterInit.sections.filter { it.status != OttSectionStatus.NOT_LOADED }.map { it.title })
        assertEquals(OttSectionStatus.LOADED, afterInit.sections[0].status)
        assertEquals(OttSectionStatus.ERROR, afterInit.sections[1].status)
        assertEquals(OttSectionStatus.NOT_LOADED, afterInit.sections[2].status)

        controller.retrySection(afterInit.sections[1].id)
        advanceUntilIdle()
        val afterRetry = controller.state.value
        assertEquals(OttSectionStatus.LOADED, afterRetry.sections[1].status)
        assertEquals(listOf("d1"), afterRetry.sections[1].items.map { it.id })

        controller.ensureSectionLoaded(afterRetry.sections[2].id)
        advanceUntilIdle()
        assertEquals(OttSectionStatus.LOADED, controller.state.value.sections[2].status)
        assertEquals("Sci-Fi", controller.state.value.sections[2].title)
    }

    @Test
    fun firstGenreEmpty_probesNextGenreInsteadOfFallbackGrid_andPreservesPerCategoryState() = runTest(testDispatcher) {
        val p1 = OttProvider("Z1", "200200", "SonyLIV", null, emptyList(), OttEntitlementStatus.CONFIRMED_ACTIVE)
        val movieAction = item("m-act", "Action Movie").copy(contentType = "Movie", genres = listOf("Action"))
        val showItem = item("s-1", "Show One").copy(contentType = "Show", genres = listOf("Drama"))
        var fetchCalls = 0

        val source = object : OttDataSource {
            override suspend fun fetchProviders() = OttResult.Success(listOf(p1))
            override suspend fun fetchProviderFilters(contentProviderId: String) = OttResult.Success(
                listOf(
                    OttFilterGroup("contentType", listOf(OttFilterValue("Movie", "Movie"), OttFilterValue("Shows", "Shows"))),
                    OttFilterGroup("genre", listOf(OttFilterValue("alcohol", "Alcohol"), OttFilterValue("action", "Action"), OttFilterValue("hasmore_empty", "MoreEmpty"))),
                )
            )
            override suspend fun fetchCatalogPage(
                contentProviderId: String,
                page: Int,
                limit: Int,
                selectedFilters: Map<String, String>,
            ): OttResult<OttCatalogPage> {
                fetchCalls++
                return when (selectedFilters["contentType"]) {
                    "Shows" -> OttResult.Success(OttCatalogPage(contentProviderId, 0, limit, listOf(showItem), 0, false))
                    else -> when (selectedFilters["genre"]) {
                        "alcohol" -> OttResult.Success(OttCatalogPage(contentProviderId, 0, limit, emptyList(), 0, hasMore = false))
                        "hasmore_empty" -> OttResult.Success(OttCatalogPage(contentProviderId, 0, limit, emptyList(), 0, hasMore = true))
                        else -> OttResult.Success(OttCatalogPage(contentProviderId, 0, limit, listOf(movieAction), 0, false))
                    }
                }
            }
            override fun clearCache() {}
        }

        val controller = OttController(source, this, initialAvailable = true)
        controller.loadProviders()
        advanceUntilIdle()

        val moviesState = controller.state.value
        assertEquals("Movie", moviesState.selectedCategory?.key)
        assertTrue(moviesState.sections.isNotEmpty())
        assertEquals("Action", moviesState.sections[0].title)
        assertEquals(OttSectionStatus.LOADED, moviesState.sections[0].status)
        assertTrue(moviesState.items.isEmpty())

        controller.loadMoreSections()
        advanceUntilIdle()
        assertTrue(controller.state.value.sections.any { it.title == "MoreEmpty" && it.status == OttSectionStatus.LOADED })

        controller.updateScrollPosition(1, 24)
        controller.openDetails(movieAction)
        controller.closeDetails()
        val callsBeforeSwitch = fetchCalls

        controller.selectCategory(moviesState.categoryTabs.first { it.key == "Shows" })
        advanceUntilIdle()
        assertEquals("Shows", controller.state.value.selectedCategory?.key)
        assertEquals(0, controller.state.value.scrollIndex)

        val callsAfterShows = fetchCalls
        controller.selectCategory(moviesState.categoryTabs.first { it.key == "Movie" })
        advanceUntilIdle()
        assertEquals(callsAfterShows, fetchCalls)
        assertEquals(1, controller.state.value.scrollIndex)
        assertEquals(24, controller.state.value.scrollOffset)
        assertEquals(OttController.itemKey(movieAction), controller.state.value.lastFocusedItemKey)
        assertTrue(callsBeforeSwitch < callsAfterShows)
    }

    @Test
    fun strictLazyLoading_loadsOnlyFirstSectionInitially_andClearsBackgroundRefreshFlag() = runTest(testDispatcher) {
        val p1 = OttProvider("Z1", "200", "SonyLIV", null, emptyList(), OttEntitlementStatus.CONFIRMED_ACTIVE)
        val requestedGenres = mutableListOf<String?>()

        val source = object : OttDataSource {
            override suspend fun peekCachedProviders() =
                OttRepository.CachedSnapshot(listOf(p1), isStale = true)
            override suspend fun fetchProviders(): OttResult<List<OttProvider>> = OttResult.Success(listOf(p1))
            override suspend fun fetchProvidersFresh(): OttResult<List<OttProvider>> {
                delay(50)
                return OttResult.Success(listOf(p1))
            }
            override suspend fun fetchProviderFilters(contentProviderId: String) = OttResult.Success(
                listOf(OttFilterGroup("genre", listOf(OttFilterValue("g1", "Action"), OttFilterValue("g2", "Drama"))))
            )
            override suspend fun fetchCatalogPage(
                contentProviderId: String,
                page: Int,
                limit: Int,
                selectedFilters: Map<String, String>,
            ): OttResult<OttCatalogPage> {
                requestedGenres.add(selectedFilters["genre"])
                return OttResult.Success(OttCatalogPage(contentProviderId, page, limit, listOf(item("x1")), 0, false))
            }
            override fun clearCache() {}
        }

        val controller = OttController(source, this, initialAvailable = true)
        controller.loadProviders()
        advanceUntilIdle()

        assertEquals(listOf("g1"), requestedGenres)
        assertEquals(OttSectionStatus.LOADED, controller.state.value.sections[0].status)
        assertEquals(OttSectionStatus.NOT_LOADED, controller.state.value.sections[1].status)
        assertFalse(controller.state.value.isRefreshingInBackground)
    }

    @Test
    fun moviesCategory_filtersOutKnownShows_whenProviderHasNoGenreGroup() = runTest(testDispatcher) {
        val p1 = OttProvider("Z1", "200", "SonyLIV", null, emptyList(), OttEntitlementStatus.CONFIRMED_ACTIVE)
        val movie = item("m1", "Movie 1").copy(genres = listOf("Action", "Movie"))
        val show = item("s1", "Show 1").copy(genres = listOf("TV Shows"))
        val unknown = item("u1", "Other 1").copy(genres = listOf("Drama"))
        val seenFilters = mutableListOf<Map<String, String>>()

        val source = object : OttDataSource {
            override suspend fun fetchProviders() = OttResult.Success(listOf(p1))
            override suspend fun fetchProviderFilters(contentProviderId: String) = OttResult.Success(
                listOf(OttFilterGroup("type", listOf(OttFilterValue("movies", "Movies"), OttFilterValue("shows", "Shows"))))
            )
            override suspend fun fetchCatalogPage(
                contentProviderId: String,
                page: Int,
                limit: Int,
                selectedFilters: Map<String, String>,
            ): OttResult<OttCatalogPage> {
                seenFilters.add(selectedFilters)
                return OttResult.Success(OttCatalogPage(contentProviderId, page, limit, listOf(movie, show, unknown), 0, false))
            }
            override fun clearCache() {}
        }

        val controller = OttController(source, this, initialAvailable = true)
        controller.loadProviders()
        advanceUntilIdle()

        assertEquals(listOf(mapOf("type" to "movies")), seenFilters)
        assertEquals(listOf("m1", "u1"), controller.state.value.items.map { it.id })

        controller.selectCategory(controller.state.value.categoryTabs.first { it.key == "shows" })
        advanceUntilIdle()
        assertEquals(mapOf("type" to "shows"), seenFilters.last())
        assertEquals(listOf("m1", "s1", "u1"), controller.state.value.items.map { it.id })
    }

    @Test
    fun manualRefresh_restoresSelectedProviderByStableContentId_avoidsRedundantReload_andHandlesDowngrade() = runTest(testDispatcher) {
        val sony = OttProvider("Z1", "200", "SonyLIV", null, emptyList(), OttEntitlementStatus.CONFIRMED_ACTIVE)
        val fanLegacy = OttProvider("Z2", "300", "FanCode", null, emptyList(), OttEntitlementStatus.PURCHASABLE_OR_LEGACY)
        val fanActiveRenamedId = OttProvider("Z99", "300", "FanCode", null, emptyList(), OttEntitlementStatus.CONFIRMED_ACTIVE)
        val extra = OttProvider("Z4", "400", "NewFlix", null, emptyList(), OttEntitlementStatus.CONFIRMED_ACTIVE)

        var activeList = listOf(sony, fanLegacy)
        var catalogLoadsFor300 = 0
        val source = object : OttDataSource {
            override suspend fun peekCachedProviders() =
                OttRepository.CachedSnapshot(activeList, isStale = false)
            override suspend fun fetchProviders() = OttResult.Success(activeList)
            override suspend fun fetchProvidersFresh() = OttResult.Success(activeList)
            override suspend fun fetchProviderFilters(contentProviderId: String) = OttResult.Success(emptyList<OttFilterGroup>())
            override suspend fun fetchCatalogPage(
                contentProviderId: String,
                page: Int,
                limit: Int,
                selectedFilters: Map<String, String>,
            ): OttResult<OttCatalogPage> {
                if (contentProviderId == "300") catalogLoadsFor300++
                return OttResult.Success(OttCatalogPage(contentProviderId, page, limit, listOf(item("x-$contentProviderId")), 0, false))
            }
            override fun clearCache() {}
        }

        val controller = OttController(source, this, initialAvailable = true)
        controller.loadProviders()
        advanceUntilIdle()
        controller.selectProvider(fanLegacy)
        advanceUntilIdle()
        assertEquals(1, catalogLoadsFor300)

        activeList = listOf(sony, fanActiveRenamedId, extra)
        controller.loadProviders(forceRefresh = true)
        advanceUntilIdle()
        assertEquals("300", controller.state.value.selectedProvider?.contentProviderId)
        assertEquals(OttEntitlementStatus.CONFIRMED_ACTIVE, controller.state.value.selectedProvider?.entitlementStatus)
        assertEquals(1, catalogLoadsFor300)

        activeList = listOf(sony)
        controller.loadProviders(forceRefresh = true)
        advanceUntilIdle()
        assertEquals("200", controller.state.value.selectedProvider?.contentProviderId)

        activeList = emptyList()
        controller.loadProviders(forceRefresh = true)
        advanceUntilIdle()
        assertNull(controller.state.value.selectedProvider)
        assertTrue(controller.state.value.items.isEmpty())
    }

    @Test
    fun unresolvedProvider_formatsClearStatusWithoutMisleadingNetworkError_andRetryRefreshes() = runTest(testDispatcher) {
        val unresolved = OttProvider("Z300", null, "Apple TV+", null, emptyList(), OttEntitlementStatus.CONFIRMED_ACTIVE)
        val resolved = OttProvider("Z300", "900300", "Apple TV+", null, emptyList(), OttEntitlementStatus.CONFIRMED_ACTIVE)
        var currentList = listOf(unresolved)
        var freshCalls = 0

        val source = object : OttDataSource {
            override suspend fun fetchProviders() = OttResult.Success(currentList)
            override suspend fun fetchProvidersFresh(): OttResult<List<OttProvider>> {
                freshCalls++
                return OttResult.Success(currentList)
            }
            override suspend fun fetchProviderFilters(contentProviderId: String) = OttResult.Success(emptyList<OttFilterGroup>())
            override suspend fun fetchCatalogPage(
                contentProviderId: String,
                page: Int,
                limit: Int,
                selectedFilters: Map<String, String>,
            ) = OttResult.Success(OttCatalogPage(contentProviderId, page, limit, listOf(item("a1")), 0, false))
            override fun clearCache() {}
        }

        val controller = OttController(source, this, initialAvailable = true)
        controller.loadProviders()
        advanceUntilIdle()
        assertTrue(controller.state.value.error is OttError.UnresolvedProvider)

        val errSpec = ottErrorText(controller.state.value.error!!)
        assertEquals(R.string.ott_err_provider_unavailable_title, errSpec.titleRes)
        assertEquals(listOf("Apple TV+"), errSpec.titleArgs)
        assertEquals(R.string.ott_err_provider_unavailable_subtitle, errSpec.subtitleRes)

        currentList = listOf(resolved)
        controller.retry()
        advanceUntilIdle()
        assertEquals(1, freshCalls)
        assertEquals("900300", controller.state.value.selectedProvider?.contentProviderId)
        assertNull(controller.state.value.error)
    }

    @Test
    fun accountSwitchAndDisableAfterBrowsing_cancelJobsClearCacheAndStayIdle() = runTest(testDispatcher) {
        val p1 = OttProvider("Z1", "200", "Provider One", null, emptyList(), OttEntitlementStatus.CONFIRMED_ACTIVE)
        var catalogCancelled = false
        var cacheClears = 0
        var providerCalls = 0

        val source = object : OttDataSource {
            override suspend fun fetchProviders(): OttResult<List<OttProvider>> {
                providerCalls++
                return OttResult.Success(listOf(p1))
            }
            override suspend fun fetchProviderFilters(contentProviderId: String) = OttResult.Success(emptyList<OttFilterGroup>())
            override suspend fun fetchCatalogPage(
                contentProviderId: String,
                page: Int,
                limit: Int,
                selectedFilters: Map<String, String>,
            ): OttResult<OttCatalogPage> {
                try {
                    delay(1_000)
                    return OttResult.Success(OttCatalogPage(contentProviderId, page, limit, listOf(item("1")), 0, false))
                } catch (ce: kotlinx.coroutines.CancellationException) {
                    catalogCancelled = true
                    throw ce
                }
            }
            override fun clearCache() { cacheClears++ }
        }

        val controller = OttController(source, this, initialAvailable = true)
        controller.setAccountKey("acct-1")
        controller.loadProviders()
        runCurrent()
        assertTrue(controller.state.value.isLoadingCatalog)

        // Switching account cancels active job, clears cache & old state, then reloads for the new account
        controller.setAccountKey("acct-2")
        controller.onAccountChanged()
        assertTrue(controller.state.value.providers.isEmpty())
        assertTrue(controller.state.value.isLoadingProviders)
        assertEquals(1, cacheClears)
        advanceUntilIdle()
        assertTrue(catalogCancelled)
        assertEquals(2, providerCalls)
        assertEquals(listOf(p1), controller.state.value.providers)

        // Disabling after browsing cancels/resets and keeps subsequent calls idle
        val callsBeforeDisable = providerCalls
        controller.setAvailable(false)
        controller.loadProvidersIfNeeded()
        controller.loadProviders()
        advanceUntilIdle()
        assertFalse(controller.isAvailableFlow.value)
        assertEquals(callsBeforeDisable, providerCalls)
        assertEquals(OttUiState(), controller.state.value)
    }
}
