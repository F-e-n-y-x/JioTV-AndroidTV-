package com.fenyx.jtv.ui.ott

import androidx.compose.runtime.Immutable
import com.fenyx.jtv.data.OttCatalogItem
import com.fenyx.jtv.data.OttResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit

/**
 * What the OTT page shows beyond one service's own catalogue: the newest of every service (the page's Home), and a
 * larger batch of a clip service (sports, news) to group by tournament or programme, which Jio has no filter for.
 */
internal class OttShelves(private val source: OttDataSource, private val scope: CoroutineScope) {
    private val _newest = MutableStateFlow<Map<String, OttSection>>(emptyMap())
    /** By service: its newest videos. */
    val newest: StateFlow<Map<String, OttSection>> = _newest.asStateFlow()

    @Immutable
    data class Batch(val items: List<OttCatalogItem>, val pages: Int, val more: Boolean)

    private val _batch = MutableStateFlow<Map<String, Batch>>(emptyMap())
    /** By service: its newest clips, or all that search has looked through. */
    val batch: StateFlow<Map<String, Batch>> = _batch.asStateFlow()

    private val _searching = MutableStateFlow(false)
    /** More videos are still being read for a search. */
    val searching: StateFlow<Boolean> = _searching.asStateFlow()

    private val growing = HashMap<String, Mutex>()
    private val jobs = HashMap<String, Job>()
    private val three = Semaphore(3)

    fun loadNewest(providerId: String, name: String, retry: Boolean = false) {
        val have = _newest.value[providerId]
        if (have != null && !(retry && have.status == OttSectionStatus.ERROR)) return
        val row = OttSection("new:$providerId", name, emptyMap(), emptyList(), status = OttSectionStatus.LOADING)
        _newest.update { it + (providerId to row) }
        jobs["n$providerId"] = scope.launch {
            val r = three.withPermit { source.fetchCatalogPage(providerId, 0, NEWEST, emptyMap()) }
            _newest.update {
                it + (providerId to when (r) {
                    is OttResult.Success -> r.data.items.distinctBy(OttController::itemKey).let { l ->
                        row.copy(items = l, hasMore = r.data.hasMore || l.isNotEmpty(), status = if (l.isEmpty()) OttSectionStatus.EMPTY else OttSectionStatus.LOADED)
                    }
                    is OttResult.Failure -> row.copy(status = OttSectionStatus.ERROR, error = r.error)
                })
            }
        }
    }

    fun loadBatch(providerId: String) {
        if (jobs["b$providerId"]?.isActive == true) return
        jobs["b$providerId"] = scope.launch { grow(providerId, BATCH_PAGES) }
    }

    /** Reads every service's newest videos, deeper step by step, so results show while the rest still loads. */
    fun loadForSearch(providerIds: List<String>, /** Of these (the free ones) only the newest. */ shallow: List<String> = emptyList()) {
        if (jobs["search"]?.isActive == true) return
        jobs["search"] = scope.launch {
            _searching.value = true
            try {
                for (pages in BATCH_PAGES..SEARCH_PAGES step BATCH_PAGES) coroutineScope { providerIds.forEach { launch { grow(it, pages) } } }
                coroutineScope { shallow.forEach { launch { grow(it, 1) } } }
            } finally {
                _searching.value = false
            }
        }
    }

    private suspend fun grow(providerId: String, pages: Int) = growing.getOrPut(providerId) { Mutex() }.withLock {
        val have = _batch.value[providerId]
        if (have != null && have.items.isNotEmpty() && (have.pages >= pages || !have.more)) return@withLock
        val from = have?.pages?.takeIf { have.items.isNotEmpty() } ?: 0
        val got = coroutineScope {
            (from until pages).map { p -> async { three.withPermit { source.fetchCatalogPage(providerId, p, BATCH_SIZE, emptyMap()) } } }.awaitAll()
        }.map { (it as? OttResult.Success)?.data }
        // Up to the first page that didn't load: the rest is asked for again next time.
        val whole = got.takeWhile { it != null }.filterNotNull()
        val items = (have?.items.orEmpty() + whole.flatMap { it.items }).distinctBy(OttController::itemKey)
        _batch.update { it + (providerId to Batch(items, from + whole.size, whole.size < got.size || whole.lastOrNull()?.hasMore == true)) }
    }

    fun clear() {
        jobs.values.forEach { it.cancel() }
        jobs.clear()
        _newest.value = emptyMap()
        _batch.value = emptyMap()
        growing.clear()
    }

    companion object {
        private const val NEWEST = 20
        private const val BATCH_SIZE = 30
        private const val BATCH_PAGES = 4
        private const val SEARCH_PAGES = 12
        private const val ROW = 15
        private const val MIN_GROUP = 3

        /**
         * Clips as rows: the newest, then one row per tournament or programme. Services write its name where a film
         * has its story, so a text several clips share is a name.
         */
        fun rowsOf(items: List<OttCatalogItem>, newestTitle: String, /** All of them in the first row: nothing else opens the rest. */ whole: Boolean = false): List<OttSection> {
            if (items.isEmpty()) return emptyList()
            val groups = items.filter { it.isClip && !it.description.isNullOrBlank() }.groupBy { it.description!!.trim() }.filterValues { it.size >= MIN_GROUP }
            return listOf(OttSection("newest", newestTitle, emptyMap(), if (whole) items else items.take(ROW), hasMore = !whole)) +
                groups.map { (name, list) -> OttSection("group:$name", name, emptyMap(), list) }
        }

        /** The newest of several services in one row, one of each in turn. */
        fun mix(rows: List<List<OttCatalogItem>>, max: Int = NEWEST): List<OttCatalogItem> =
            (0 until (rows.maxOfOrNull { it.size } ?: 0)).flatMap { i -> rows.mapNotNull { it.getOrNull(i) } }.distinctBy(OttController::itemKey).take(max)

        /** Jio's results, then what JTV found itself; a video both have only once. */
        fun joined(jio: List<OttCatalogItem>, own: List<OttCatalogItem>, max: Int = 100): List<OttCatalogItem> =
            (jio + own).distinctBy { "${it.providerId}:${it.contentId ?: it.id}".lowercase() }.distinctBy(OttController::itemKey).take(max)

        /** Videos with every word of [query] in their title, tournament, keywords, genres or service; titles first. */
        fun match(items: List<OttCatalogItem>, query: String, serviceOf: (OttCatalogItem) -> String?): List<OttCatalogItem> {
            val words = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) return emptyList()
            val (inTitle, others) = items.filter { i ->
                val text = (listOf(i.title, i.subtitle, i.description, serviceOf(i)) + i.tags + i.genres).filterNotNull().joinToString(" ")
                words.all { text.contains(it, ignoreCase = true) }
            }.partition { i -> words.all { i.title.contains(it, ignoreCase = true) } }
            return inTitle + others
        }

        /** The sports of a sports service, most videos first; empty when the keywords are no such thing (news). */
        fun kindsOf(items: List<OttCatalogItem>): List<String> {
            val counts = items.mapNotNull { it.kind }.groupingBy { it }.eachCount()
            val kinds = counts.filterValues { it >= MIN_GROUP }.entries.sortedByDescending { it.value }.map { it.key }
            return if (kinds.size in 2..8 && kinds.sumOf { counts.getValue(it) } >= items.size * 6 / 10) kinds else emptyList()
        }
    }
}

/** The first keyword, "cricket" as "Cricket". */
internal val OttCatalogItem.kind: String? get() = tags.firstOrNull()?.takeIf { it.isNotBlank() }?.replaceFirstChar { it.uppercase() }
