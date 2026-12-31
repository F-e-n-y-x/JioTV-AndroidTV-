package com.fenyx.jtv.ui.ott

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.itemsIndexed as rowItemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.fenyx.jtv.R
import com.fenyx.jtv.data.OttCatalogItem
import com.fenyx.jtv.data.OttHistory
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.components.JtvButton
import com.fenyx.jtv.ui.components.textStyle
import com.fenyx.jtv.ui.stage.RingRoom
import com.fenyx.jtv.ui.stage.StageHeading
import com.fenyx.jtv.ui.stage.hang
import com.fenyx.jtv.ui.stage.isWideForm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Terminal-safe busy state for submitted OTT search (avoids spinning forever when providers are empty or failed). */
internal fun isOttSearchBusy(
    hasSubmitted: Boolean,
    isLoadingProviders: Boolean,
    hasServices: Boolean,
    remoteBusy: Boolean,
    fallbackActive: Boolean,
    localSearching: Boolean,
    matchesCurrentSubmission: Boolean,
): Boolean {
    if (!hasSubmitted) return false
    if (isLoadingProviders) return true
    if (!hasServices) return false
    return remoteBusy || (fallbackActive && localSearching) || !matchesCurrentSubmission
}

/** Search's "OTT" choice: videos of every service on the plan. Before anything is typed, what was left halfway. */
@Composable
internal fun OttResults(
    vm: OttViewModel,
    query: String,
    submittedQuery: String,
    submitSeq: Int,
    focusSubmitSeq: Int,
    onFocusConsumed: () -> Unit,
    firstFocus: FocusRequester,
    modifier: Modifier,
    onSelectQuery: (String) -> Unit = {},
) {
    val state by vm.state.collectAsState()
    val batches by vm.batch.collectAsState()
    val searching by vm.searching.collectAsState()
    val history by OttHistory.entries.collectAsState()
    val available by vm.isAvailable.collectAsState()
    val services = remember(state.providers) { state.services() }
    LaunchedEffect(available) { if (available) vm.loadProvidersIfNeeded() }

    var suggestions by remember { mutableStateOf<List<String>>(emptyList()) }
    var handledSubmitSeq by rememberSaveable { mutableIntStateOf(submitSeq) }
    var dismissedQuery by rememberSaveable { mutableStateOf<String?>(null) }
    // Typing triggers searchauto only; explicit submissions cancel/dismiss pending suggestions.
    LaunchedEffect(query, submitSeq) {
        if (submitSeq != handledSubmitSeq) {
            handledSubmitSeq = submitSeq
            dismissedQuery = submittedQuery.ifEmpty { query }
            vm.cancelSuggestions()
            suggestions = emptyList()
            return@LaunchedEffect
        }
        if (query.length < 2) {
            vm.cancelSuggestions()
            suggestions = emptyList()
            if (query.isEmpty()) dismissedQuery = null
            return@LaunchedEffect
        }
        if (dismissedQuery == query || vm.searchReturn != null) {
            suggestions = emptyList()
            return@LaunchedEffect
        }
        if (dismissedQuery != null) dismissedQuery = null
        delay(250)
        val res = vm.searchSuggestions(query) ?: return@LaunchedEffect
        suggestions = if (res is com.fenyx.jtv.data.OttResult.Success) res.data else emptyList()
    }

    var found by remember { mutableStateOf<Triple<Int, String, List<OttCatalogItem>>?>(null) }
    var remoteBusy by remember { mutableStateOf(false) }
    var fallbackLocal by remember { mutableStateOf<Pair<Int, String>?>(null) }
    // Global search runs strictly on explicit submit (Enter/Search, suggestion click, or final voice).
    LaunchedEffect(submittedQuery, submitSeq, services) {
        if (submittedQuery.isEmpty()) {
            vm.cancelGlobalSearch()
            found = null
            remoteBusy = false
            fallbackLocal = null
            return@LaunchedEffect
        }
        if (services.isEmpty()) {
            remoteBusy = false
            fallbackLocal = null
            found = null
            return@LaunchedEffect
        }
        found = null
        fallbackLocal = null
        remoteBusy = true
        val res = vm.searchGlobal(submittedQuery, services) ?: return@LaunchedEffect
        remoteBusy = false
        when (res) {
            is com.fenyx.jtv.data.OttResult.Success -> {
                fallbackLocal = null
                found = Triple(submitSeq, submittedQuery, res.data)
            }
            is com.fenyx.jtv.data.OttResult.Failure -> {
                if (res.error is com.fenyx.jtv.data.OttError.AuthExpired) {
                    fallbackLocal = null
                    found = Triple(submitSeq, submittedQuery, emptyList())
                } else {
                    fallbackLocal = submitSeq to submittedQuery
                    vm.loadForSearch(services)
                }
            }
        }
    }
    // Local progressive fallback only when the submitted remote global search request fails.
    LaunchedEffect(submittedQuery, submitSeq, batches, services, fallbackLocal) {
        if (submittedQuery.isEmpty() || fallbackLocal != (submitSeq to submittedQuery)) return@LaunchedEffect
        found = Triple(submitSeq, submittedQuery, withContext(Dispatchers.Default) {
            OttShelves.match(batches.values.flatMap { it.items }, submittedQuery, services::nameOf).distinctBy(OttController::itemKey).take(100)
        })
    }
    val hasSubmitted = submittedQuery.isNotEmpty()
    val matchesSubmission = found?.first == submitSeq && found?.second == submittedQuery
    val hits = when {
        query.isEmpty() -> history.map { it.item }
        hasSubmitted && matchesSubmission -> found?.third.orEmpty()
        else -> emptyList()
    }
    val busy = isOttSearchBusy(
        hasSubmitted = hasSubmitted,
        isLoadingProviders = state.isLoadingProviders,
        hasServices = services.isNotEmpty(),
        remoteBusy = remoteBusy,
        fallbackActive = fallbackLocal == (submitSeq to submittedQuery),
        localSearching = searching,
        matchesCurrentSubmission = matchesSubmission,
    )
    val c = Jtv.colors
    val tv = Jtv.isTv
    val inset = RingRoom
    val grid = rememberLazyGridState()
    var shownSubmit by rememberSaveable { mutableIntStateOf(submitSeq) }
    LaunchedEffect(submitSeq, query.isEmpty()) {
        if (query.isEmpty() || submitSeq != shownSubmit) { shownSubmit = submitSeq; grid.scrollToItem(0) }
    }
    // Back from a video: to its card, not to the keyboard.
    var backTo by remember { mutableStateOf<String?>(null) }
    val backFocus = remember { FocusRequester() }
    LaunchedEffect(hits) {
        val at = hits.indexOfFirst { OttController.itemKey(it) == vm.searchReturn }
        if (at < 0) return@LaunchedEffect
        backTo = vm.searchReturn
        vm.searchReturn = null
        grid.scrollToItem(if (at < 5) 0 else at + 1)
        if (tv) repeat(3) { withFrameNanos { }; if (runCatching { backFocus.requestFocus(FocusDirection.Enter) }.getOrDefault(false)) return@LaunchedEffect }
    }
    // Move TV focus to the first rendered result only after the submitted query resolves and user hasn't resumed typing.
    LaunchedEffect(focusSubmitSeq, hasSubmitted, submitSeq, submittedQuery, busy, hits.size, query, vm.searchReturn) {
        if (!tv || focusSubmitSeq == 0 || focusSubmitSeq != submitSeq || !hasSubmitted || busy || hits.isEmpty() || vm.searchReturn != null) return@LaunchedEffect
        if (!matchesSubmission || query != submittedQuery) return@LaunchedEffect
        repeat(3) {
            withFrameNanos { }
            if (runCatching { firstFocus.requestFocus() }.getOrDefault(false)) {
                onFocusConsumed()
                return@LaunchedEffect
            }
        }
        onFocusConsumed()
    }
    Column(modifier) {
        if (query.isNotEmpty() && suggestions.isNotEmpty()) {
            LazyRow(
                Modifier.fillMaxWidth().hang(inset).padding(top = 8.dp, bottom = 2.dp).focusRestorer(),
                contentPadding = PaddingValues(horizontal = inset),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                rowItemsIndexed(suggestions, key = { _, s -> "sug:$s" }) { i, s ->
                    JtvButton(
                        s,
                        onClick = { suggestions = emptyList(); onSelectQuery(s) },
                        modifier = Modifier.widthIn(max = 280.dp)
                            .then(if (i == 0 && hits.isEmpty()) Modifier.focusRequester(firstFocus) else Modifier),
                        icon = Icons.Default.Search,
                    )
                }
            }
        }
        val note = when {
            query.isEmpty() -> if (hits.isEmpty()) stringResource(R.string.ott_search_hint) else null
            !hasSubmitted -> if (suggestions.isEmpty()) stringResource(R.string.ott_search_hint) else null
            hits.isEmpty() -> when {
                busy -> stringResource(R.string.ott_searching)
                services.isEmpty() -> state.error?.let { formatOttError(it).first } ?: stringResource(R.string.ott_no_providers_title)
                else -> stringResource(R.string.search_no_match, submittedQuery)
            }
            else -> null
        }
        if (note != null) { Text(note, style = textStyle(17.sp), color = c.t2, modifier = Modifier.padding(top = 20.dp)); return@Column }
        if (!hasSubmitted && query.isNotEmpty()) return@Column
        val title = when {
            query.isEmpty() -> stringResource(R.string.ott_continue)
            busy -> stringResource(R.string.ott_searching)
            else -> pluralStringResource(R.plurals.ott_search_results, hits.size, hits.size)
        }
        LazyVerticalGrid(
            // Services mix films and clips here: one shape for all, so the rows stay even.
            GridCells.Adaptive(if (isWideForm) 168.dp else 160.dp), Modifier.fillMaxWidth().weight(1f).hang(inset).focusRestorer(), grid,
            contentPadding = PaddingValues(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            item(key = "title", span = { GridItemSpan(maxLineSpan) }) { StageHeading(title, Modifier.padding(start = inset)) }
            itemsIndexed(hits, key = { _, v -> OttController.itemKey(v) }, contentType = { _, _ -> "card" }) { i, v ->
                OttCard(v, Modifier.fillMaxWidth().then(if (i == 0) Modifier.focusRequester(firstFocus) else Modifier)
                    .then(if (OttController.itemKey(v) == backTo) Modifier.focusRequester(backFocus) else Modifier), false, {},
                    { vm.searchReturn = OttController.itemKey(v); vm.openedInSearch.value = v })
            }
        }
    }
}

/** The video opened from the results, over the page. */
@Composable
internal fun OttFound(vm: OttViewModel, onPlay: (OttCatalogItem) -> Unit): Boolean {
    val item by vm.openedInSearch.collectAsState()
    val state by vm.state.collectAsState()
    val v = item ?: return false
    var detailed by remember(v.id, v.providerId) { mutableStateOf(v) }
    LaunchedEffect(v.id, v.providerId) {
        val enriched = vm.enrichSearchItem(v)
        if (vm.openedInSearch.value?.id == v.id && vm.openedInSearch.value?.providerId == v.providerId) {
            detailed = enriched
        }
    }
    androidx.activity.compose.BackHandler { vm.openedInSearch.value = null }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
        OttDetails(detailed, state.services().nameOf(detailed), emptyList(), {}, { onPlay(detailed) }, { vm.openedInSearch.value = null })
    }
    return true
}
