package com.fenyx.jtv.ui.ott

import com.fenyx.jtv.data.OttCatalogItem
import com.fenyx.jtv.data.OttCatalogPage
import com.fenyx.jtv.data.OttError
import com.fenyx.jtv.data.OttFilterGroup
import com.fenyx.jtv.data.OttHistory
import com.fenyx.jtv.data.OttProvider
import com.fenyx.jtv.data.OttResult
import com.fenyx.jtv.data.OttStreamType
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class OttShelvesTest {
    private fun clip(id: Int, cup: String? = null, sport: String? = null, title: String = "Clip $id", type: String = "Video", service: String = "A") = OttCatalogItem(
        id = "$id", title = title, subtitle = null, description = cup, imageUrl = null, streamType = OttStreamType.VOD, providerId = service,
        channelId = null, contentId = "$id", subCategoryId = null, contentType = type, tags = listOfNotNull(sport),
    )

    private class Source(val pages: Int, val failing: MutableSet<Int> = mutableSetOf(), val make: (String, Int) -> OttCatalogItem) : OttDataSource {
        val asked = ArrayList<Pair<String, Int>>()
        override suspend fun fetchProviders(): OttResult<List<OttProvider>> = OttResult.Success(emptyList())
        override suspend fun fetchProviderFilters(contentProviderId: String): OttResult<List<OttFilterGroup>> = OttResult.Success(emptyList())
        override suspend fun fetchCatalogPage(contentProviderId: String, page: Int, limit: Int, selectedFilters: Map<String, String>): OttResult<OttCatalogPage> {
            asked += contentProviderId to page
            if (page in failing) return OttResult.Failure(OttError.NetworkFailure("x"))
            val items = if (page < pages) List(limit) { make(contentProviderId, page * limit + it) } else emptyList()
            return OttResult.Success(OttCatalogPage(contentProviderId, page, limit, items, unsupportedCount = 0, hasMore = page < pages - 1))
        }
        override fun clearCache() {}
    }

    @Test fun clipsStandInRowsByTournament() {
        val items = List(20) { clip(it, if (it % 2 == 0) "Big Bash" else if (it < 5) "Cup" else null) }
        val rows = OttShelves.rowsOf(items, "Newest")
        assertEquals(listOf("Newest", "Big Bash"), rows.map { it.title }) // "Cup" has two only
        assertEquals(15, rows[0].items.size)
        assertTrue(rows[0].hasMore)
        assertEquals(20, OttShelves.rowsOf(items, "Newest", whole = true)[0].items.size)
    }

    @Test fun filmsAreNotGroupedByTheirStory() =
        assertEquals(1, OttShelves.rowsOf(List(6) { clip(it, "Same story", type = "Movie") }, "Newest").size)

    @Test fun sportsAreWordsButNewsKeywordsAreNot() {
        val sport = List(10) { clip(it, sport = "cricket") } + List(4) { clip(20 + it, sport = "football") } + clip(30)
        assertEquals(listOf("Cricket", "Football"), OttShelves.kindsOf(sport))
        assertEquals(emptyList<String>(), OttShelves.kindsOf(List(30) { clip(it, sport = "word$it") }))
        assertEquals(emptyList<String>(), OttShelves.kindsOf(List(5) { clip(it, sport = "cricket") }))
    }

    @Test fun searchTakesEveryWordAndPutsTitlesFirst() {
        val a = clip(1, "Sydney Sixers tour"); val b = clip(2, title = "Sixers in Sydney"); val c = clip(3, title = "Sixers"); val d = clip(4, sport = "hockey", service = "B")
        val all = listOf(a, b, c, d)
        assertEquals(listOf(b, a), OttShelves.match(all, " sydney sixers ") { null })
        assertEquals(listOf(d), OttShelves.match(all, "HOCKEY") { null })
        assertEquals(listOf(d), OttShelves.match(all, "fancode") { if (it.providerId == "B") "FanCode" else "Other" })
        assertTrue(OttShelves.match(all, "  ") { null }.isEmpty())
    }

    @Test fun searchReadsDeeperWithoutReadingTwice() = runTest {
        val src = Source(pages = 6) { s, n -> clip(n, service = s) }
        val shelves = OttShelves(src, this)
        shelves.loadBatch("A"); advanceUntilIdle()
        assertEquals(120, shelves.batch.value.getValue("A").items.size)
        shelves.loadForSearch(listOf("A", "B")); advanceUntilIdle()
        assertEquals(180, shelves.batch.value.getValue("A").items.size)
        assertEquals(180, shelves.batch.value.getValue("B").items.size)
        assertEquals(src.asked.size, src.asked.toSet().size)
        assertFalse(shelves.searching.value)
    }

    @Test fun aPageThatFailedIsAskedForAgain() = runTest {
        val src = Source(pages = 4, failing = mutableSetOf(1)) { s, n -> clip(n, service = s) }
        val shelves = OttShelves(src, this)
        shelves.loadBatch("A"); advanceUntilIdle()
        assertEquals(30, shelves.batch.value.getValue("A").items.size)
        src.failing.clear()
        shelves.loadBatch("A"); advanceUntilIdle()
        assertEquals(120, shelves.batch.value.getValue("A").items.size)
    }

    @Test fun continueWatchingKeepsOnlyWhatIsHalfway() {
        val v = clip(1); val w = clip(2); val min = 60_000L
        var list = OttHistory.after(emptyList(), v, 5_000, 10 * min)
        assertTrue(list.isEmpty())
        list = OttHistory.after(list, v, min, 10 * min)
        list = OttHistory.after(list, w, 2 * min, 10 * min)
        assertEquals(listOf(w, v), list.map { it.item })
        list = OttHistory.after(list, v, 5 * min, 10 * min)
        assertEquals(listOf(v, w), list.map { it.item })
        assertEquals(0.5f, list[0].progress)
        assertEquals(listOf(w), OttHistory.after(list, v, 97 * min / 10, 10 * min).map { it.item })
        assertEquals(list, OttHistory.after(list, v, min, 0)) // live: no length
        assertEquals(20, (1..30).fold(emptyList<OttHistory.Entry>()) { l, i -> OttHistory.after(l, clip(i), min, 10 * min) }.size)
    }

    @Test
    fun `services take turns in a mixed row`() {
        fun v(id: String) = OttCatalogItem(id, id, null, null, null, OttStreamType.PROVIDER, "p", id, id, null)
        val row = OttShelves.mix(listOf(listOf(v("a1"), v("a2"), v("a3")), emptyList(), listOf(v("b1"))), max = 3)
        assertEquals(listOf("a1", "b1", "a2"), row.map { it.id })
    }

    @Test fun jioResultsAndOwnFindsAreOneListWithoutRepeats() {
        fun v(id: String, content: String, service: String = "p") = OttCatalogItem(id, id, null, null, null, OttStreamType.PROVIDER, service, id, content, null)
        val jio = listOf(v("c1", "c1"), v("c2", "c2"))
        val own = listOf(v("p-c2", "c2"), v("clip", "c9"), v("q-c1", "c1", service = "q"))
        assertEquals(listOf("c1", "c2", "clip", "q-c1"), OttShelves.joined(jio, own).map { it.id })
        assertEquals(own, OttShelves.joined(emptyList(), own)) // Jio didn't answer
    }
}
