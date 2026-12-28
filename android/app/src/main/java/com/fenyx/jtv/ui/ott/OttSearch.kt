package com.fenyx.jtv.ui.ott

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import com.fenyx.jtv.ui.components.textStyle
import com.fenyx.jtv.ui.stage.RingRoom
import com.fenyx.jtv.ui.stage.StageHeading
import com.fenyx.jtv.ui.stage.hang
import com.fenyx.jtv.ui.stage.isWideForm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Search's "OTT" choice: videos of every service on the plan. Before anything is typed, what was left halfway. */
@Composable
internal fun OttResults(vm: OttViewModel, query: String, firstFocus: FocusRequester, modifier: Modifier) {
    val state by vm.state.collectAsState()
    val batches by vm.batch.collectAsState()
    val searching by vm.searching.collectAsState()
    val history by OttHistory.entries.collectAsState()
    val available by vm.isAvailable.collectAsState()
    val services = remember(state.providers) { state.services() }
    LaunchedEffect(available) { if (available) vm.loadProvidersIfNeeded() }
    LaunchedEffect(services) { if (services.isNotEmpty()) vm.loadForSearch(services) }

    var found by remember { mutableStateOf<Pair<String, List<OttCatalogItem>>?>(null) }
    LaunchedEffect(query, batches, services) {
        if (query.isEmpty()) { found = null; return@LaunchedEffect }
        if (vm.searchReturn == null) delay(200)
        found = query to withContext(Dispatchers.Default) {
            OttShelves.match(batches.values.flatMap { it.items }, query, services::nameOf).distinctBy(OttController::itemKey).take(100)
        }
    }
    val hits = if (query.isEmpty()) history.map { it.item } else found?.second.orEmpty()
    val busy = searching || state.isLoadingProviders || (query.isNotEmpty() && found?.first != query)
    val c = Jtv.colors
    val tv = Jtv.isTv
    val inset = RingRoom
    val grid = rememberLazyGridState()
    var shownQuery by rememberSaveable { mutableStateOf(query) }
    LaunchedEffect(query) { if (query != shownQuery) { shownQuery = query; grid.scrollToItem(0) } }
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
    Column(modifier) {
        val note = when {
            query.isEmpty() -> if (hits.isEmpty()) stringResource(R.string.ott_search_hint) else null
            hits.isEmpty() -> if (busy) stringResource(R.string.ott_searching) else stringResource(R.string.search_no_match, query)
            else -> null
        }
        if (note != null) { Text(note, style = textStyle(17.sp), color = c.t2, modifier = Modifier.padding(top = 20.dp)); return@Column }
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
    androidx.activity.compose.BackHandler { vm.openedInSearch.value = null }
    androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
        OttDetails(v, state.services().nameOf(v), emptyList(), {}, { onPlay(v) }, { vm.openedInSearch.value = null })
    }
    return true
}
