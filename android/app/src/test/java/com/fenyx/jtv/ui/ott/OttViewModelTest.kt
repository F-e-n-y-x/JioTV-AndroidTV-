package com.fenyx.jtv.ui.ott

import com.fenyx.jtv.data.OttCatalogItem
import com.fenyx.jtv.data.OttCatalogPage
import com.fenyx.jtv.data.OttEntitlementStatus
import com.fenyx.jtv.data.OttError
import com.fenyx.jtv.data.OttFilterGroup
import com.fenyx.jtv.data.OttFilterValue
import com.fenyx.jtv.data.OttProvider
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
                // Return duplicate item on page 1 even with hasMore=true -> loop guard must stop pagination
                else -> OttResult.Success(OttCatalogPage(contentProviderId, page, limit, listOf(item("1")), 0, hasMore = true))
            }
            override fun clearCache() { cacheCleared = true }
        }

        val controller = OttController(source, this, pageSize = 1)
        controller.loadProviders()
        advanceUntilIdle()

        assertEquals(2, controller.state.value.providers.size)
        assertEquals("200", controller.state.value.selectedProvider?.contentProviderId)
        assertEquals(1, controller.state.value.items.size)
        assertTrue(controller.state.value.hasMore)

        // Trigger pagination -> duplicate item forces hasMore = false
        controller.loadNextPage()
        advanceUntilIdle()
        assertEquals(1, controller.state.value.items.size)
        assertFalse(controller.state.value.hasMore)

        // Open details preserves playback identifiers
        controller.openDetails(controller.state.value.items.first())
        assertEquals("sc-1", controller.state.value.selectedItem?.subCategoryId)
        controller.closeDetails()
        assertNull(controller.state.value.selectedItem)

        // Selecting unresolved provider reports UnresolvedProvider without crashing
        controller.selectProvider(p2)
        advanceUntilIdle()
        assertTrue(controller.state.value.error is OttError.UnresolvedProvider)

        // Account clear resets state and clears cache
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

        val controller = OttController(source, this, pageSize = 10)
        controller.loadProviders()
        runCurrent()
        // Immediately switch to p2 while p1 is still delayed
        controller.selectProvider(p2)
        advanceUntilIdle()

        assertEquals("300", controller.state.value.selectedProvider?.contentProviderId)
        assertTrue(controller.state.value.error is OttError.NetworkFailure)
        assertTrue(controller.state.value.items.isEmpty())

        // Retry loads p2 cleanly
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
                    "action" -> listOf(movie1, movie1, movie2) // duplicate movie1 should be deduped
                    "comedy" -> listOf(movie3)
                    else -> listOf(movie1, movie2, movie3)
                }
                return OttResult.Success(OttCatalogPage(contentProviderId, page, limit, items, 0, hasMore = false))
            }
            override fun clearCache() {}
        }

        val controller = OttController(source, this)
        controller.loadProviders()
        advanceUntilIdle()

        val st = controller.state.value
        assertEquals("movies", st.selectedCategory?.key)
        assertEquals(listOf("Shows", "Movies", "All Content"), st.categoryTabs.map { it.label })
        assertEquals(2, st.sections.size)
        assertEquals(listOf("m1", "m2"), st.sections[0].items.map { it.id })

        // More Like This matches shared genre ("Thriller") and excludes self
        val related = controller.moreLikeThisFor(movie1)
        assertEquals(listOf("m2"), related.map { it.id })

        // View All opens grid for the section and closes cleanly
        controller.openViewAll(st.sections[0])
        advanceUntilIdle()
        assertEquals("Action", controller.state.value.viewAllSection?.title)
        assertEquals(listOf("m1", "m2"), controller.state.value.items.map { it.id })

        controller.closeViewAll()
        assertNull(controller.state.value.viewAllSection)

        // Switching category to Shows cancels/replaces sections cleanly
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

        val controller = OttController(source, this, initialSectionsCount = 3)
        controller.loadProviders()
        runCurrent()

        // While initial batch is in flight, all 4 section containers already exist with stable IDs
        val midState = controller.state.value
        assertEquals(4, midState.sections.size)
        val initialIds = midState.sections.map { it.id }
        assertEquals(OttSectionStatus.LOADING, midState.sections[0].status)
        assertEquals(OttSectionStatus.NOT_LOADED, midState.sections[3].status)

        advanceUntilIdle()
        val afterInit = controller.state.value
        assertEquals(initialIds, afterInit.sections.map { it.id })
        assertEquals(OttSectionStatus.LOADED, afterInit.sections[0].status)
        assertEquals(OttSectionStatus.EMPTY, afterInit.sections[1].status)
        assertEquals(OttSectionStatus.ERROR, afterInit.sections[2].status)
        assertEquals(OttSectionStatus.NOT_LOADED, afterInit.sections[3].status)

        // Retry failed section recovers it without disturbing others
        controller.retrySection(afterInit.sections[2].id)
        advanceUntilIdle()
        val afterRetry = controller.state.value
        assertEquals(OttSectionStatus.LOADED, afterRetry.sections[2].status)
        assertEquals(listOf("d1"), afterRetry.sections[2].items.map { it.id })

        // Lazy load 4th section on demand
        controller.ensureSectionLoaded(afterRetry.sections[3].id)
        advanceUntilIdle()
        assertEquals(OttSectionStatus.LOADED, controller.state.value.sections[3].status)
    }

    @Test
    fun strictLazyLoading_loadsOnlyFirstSectionInitially_andClearsBackgroundRefreshFlag() = runTest(testDispatcher) {
        val p1 = OttProvider("Z1", "200", "SonyLIV", null, emptyList(), OttEntitlementStatus.CONFIRMED_ACTIVE)
        val requestedGenres = mutableListOf<String?>()

        val source = object : OttDataSource {
            override suspend fun peekCachedProviders() =
                com.fenyx.jtv.data.OttRepository.CachedSnapshot(listOf(p1), isStale = true)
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

        val controller = OttController(source, this)
        controller.loadProviders()
        advanceUntilIdle()

        // Default strict lazy loading loads only 1 section initially
        assertEquals(listOf("g1"), requestedGenres)
        assertEquals(OttSectionStatus.LOADED, controller.state.value.sections[0].status)
        assertEquals(OttSectionStatus.NOT_LOADED, controller.state.value.sections[1].status)
        // Background refresh flag cleared cleanly even though loadProviderContent ran in parallel
        assertFalse(controller.state.value.isRefreshingInBackground)
    }
}
