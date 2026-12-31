package com.fenyx.jtv.ui.search

import com.fenyx.jtv.ui.stage.*
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.items as gridItems
import com.fenyx.jtv.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.fenyx.jtv.data.Channel
import com.fenyx.jtv.data.shownNo
import com.fenyx.jtv.theme.FormFactor
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.components.JtvButton
import com.fenyx.jtv.ui.components.formatTime
import com.fenyx.jtv.ui.components.rememberMinuteClock
import com.fenyx.jtv.ui.components.textStyle
import com.fenyx.jtv.ui.main.MainViewModel

/**
 * Simple, D-pad-friendly channel search over the (collapsed) channel list. Focus lands on the input
 * so the leanback IME opens immediately; results filter live by name so the user rarely types a full
 * word. Selecting a result opens it in the player against the full channel list.
 */
@Composable
fun SearchScreen(
    viewModel: MainViewModel,
    onChannelClick: (Int, String?) -> Unit,
    onTab: ((com.fenyx.jtv.ui.main.PhoneTab) -> Unit)? = null,
    modifier: Modifier = Modifier,
    /** Null while OTT is off: then it is no choice here either. */
    ott: com.fenyx.jtv.ui.ott.OttViewModel? = null,
    onPlayOtt: (com.fenyx.jtv.data.OttCatalogItem) -> Unit = {},
) {
    val c = Jtv.colors
    val isTv = Jtv.isTv
    val isPhone = Jtv.form == FormFactor.Phone
    val displayChannels by viewModel.displayChannels.collectAsState()
    val rawAllChannels by viewModel.allChannels.collectAsState()
    // Every channel, language copies grouped as on Home when that setting is on (#62); the same list
    // (and fallback) the player gets for GROUP_ALL_GLOBAL, so the index below points at the same channel.
    val global by viewModel.global.collectAsState()

    var scope by rememberSaveable { mutableStateOf(SearchIn.All) }
    val inOtt = scope == SearchIn.Ott && ott != null
    val globalSearch = scope != SearchIn.Mine

    val allSorted = remember(global, rawAllChannels, displayChannels) {
        global.channels.ifEmpty { (if (rawAllChannels.isNotEmpty()) rawAllChannels else displayChannels).sortedWith(com.fenyx.jtv.data.ChannelListOrder) }
    }
    val activeChannels = remember(globalSearch, allSorted, rawAllChannels, displayChannels) {
        if (globalSearch && rawAllChannels.isNotEmpty()) allSorted else displayChannels
    }
    val indexMap = remember(activeChannels) { activeChannels.withIndex().associate { (i, c) -> c.id to i } }

    val globalIndexMap = remember(allSorted) { allSorted.withIndex().associate { (i, c) -> c.id to i } }

    val context = androidx.compose.ui.platform.LocalContext.current
    val settings = remember { com.fenyx.jtv.data.SettingsManager(context) }
    val recentIds by settings.recentChannelsFlow.collectAsState(initial = emptyList())
    val favoriteOrder by viewModel.favoriteOrder.collectAsState()

    // Persistent favorites & recents: resolve against all channels so channels in other languages are preserved
    val globalPool = remember(rawAllChannels, displayChannels) {
        if (rawAllChannels.isNotEmpty()) rawAllChannels else displayChannels
    }
    val byId = remember(globalPool) { globalPool.associateBy { it.id } }
    // Grouped language copies show (and play) as their family's one entry.
    val byShownId = remember(allSorted) { allSorted.associateBy { it.id } }
    fun shown(id: String) = byShownId[global.representativeOf(id)] ?: byId[id]
    val recents = remember(recentIds, byId, byShownId, global) { recentIds.mapNotNull(::shown).distinctBy { it.id } }
    val favourites = remember(favoriteOrder, byId, byShownId, global) { favoriteOrder.mapNotNull(::shown).distinctBy { it.id } }

    fun playChannel(hit: Channel) {
        // A saved favourite / recent may be a language copy that is grouped now: play its family's entry.
        val ch = global.representativeOf(hit.id).let { id -> if (id == hit.id) hit else allSorted.firstOrNull { it.id == id } ?: hit }
        if (globalSearch) {
            val idx = indexMap[ch.id] ?: globalIndexMap[ch.id] ?: 0
            onChannelClick(idx, MainViewModel.GROUP_ALL_GLOBAL)
        } else {
            val idx = indexMap[ch.id]
            if (idx != null) {
                onChannelClick(idx, null)
            } else {
                val gIdx = globalIndexMap[ch.id] ?: 0
                onChannelClick(gIdx, MainViewModel.GROUP_ALL_GLOBAL)
            }
        }
    }

    var query by rememberSaveable { mutableStateOf("") }
    var ottSubmittedQuery by rememberSaveable { mutableStateOf("") }
    var ottSubmitSeq by rememberSaveable { mutableIntStateOf(0) }
    var ottFocusSubmitSeq by rememberSaveable { mutableIntStateOf(0) }
    fun submitOtt(raw: String) {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return
        ott?.cancelSuggestions()
        ottSubmittedQuery = trimmed
        ottSubmitSeq++
        if (isTv) ottFocusSubmitSeq = ottSubmitSeq
    }
    // A search from outside the app (assistant "search JTV for …", #34): its words go in the field.
    val askedQuery = com.fenyx.jtv.AppSearch.query.value
    LaunchedEffect(askedQuery) { com.fenyx.jtv.AppSearch.takeQuery()?.let { query = it } }
    val results = remember(query, activeChannels) {
        val q = query.trim()
        if (q.isEmpty()) emptyList()
        else activeChannels.filter { ch ->
            // Match the representative's name, or any collapsed language variant's name, so a hidden
            // feed like "Colors Kannada" is still findable via its "Colors" tile.
            ch.name.contains(q, ignoreCase = true) ||
                viewModel.variantsFor(ch.id).any { it.channel.name.contains(q, ignoreCase = true) }
        }.distinctBy { it.id }.take(150)
    }

    // "Shows": current/next programme titles from the guide already loaded (EPG mode only), debounced
    // and matched off the main thread so typing stays smooth on weak boxes.
    val epgMode by settings.epgModeFlow.collectAsState(initial = false)
    val epgData by viewModel.epgData.collectAsState()
    val scopeById = remember(activeChannels) { activeChannels.associateBy { it.id } }
    var shows by remember { mutableStateOf(emptyList<ShowHit>()) }
    val now = rememberMinuteClock()
    LaunchedEffect(query, epgMode, epgData, scopeById, now) {
        if (!epgMode || query.isBlank()) { shows = emptyList(); return@LaunchedEffect }
        kotlinx.coroutines.delay(250)
        shows = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            matchShows(query, scopeById, epgData, System.currentTimeMillis())
        }
    }

    val opened = ott?.openedInSearch?.collectAsState()?.value
    val fieldFocus = remember { FocusRequester() }
    val firstResultFocus = remember { FocusRequester() }
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    // The words appear in the field while they are spoken; then on a TV the focus goes to the first result.
    var spoken by remember { mutableIntStateOf(0) }
    val voiceControl = rememberVoiceControl(onStart = { keyboard?.hide(); query = ""; ottSubmittedQuery = ""; ottFocusSubmitSeq = 0; ott?.cancelSuggestions() }) { text, final ->
        query = text
        if (final) {
            if (inOtt) submitOtt(text) else spoken++
        }
    }
    val voice = voiceControl.voice
    val canSpeak = voiceControl.available
    fun speak() = voiceControl.toggle()
    // Opening a result ends listening: on a phone the player covers this page, and its sound would be heard as words.
    fun play(ch: Channel) { voice.stop(); playChannel(ch) }
    LaunchedEffect(opened) { if (opened != null) voice.stop() }
    LaunchedEffect(spoken) {
        if (spoken == 0 || !isTv) return@LaunchedEffect
        kotlinx.coroutines.delay(400) // the results are filtered and laid out first
        runCatching { firstResultFocus.requestFocus() }
    }
    // Opened by the remote's Search / mic key (from Home or the player): listen instead of typing. Keyed on
    // the request, so it also fires when the Search tab is already on screen (phone), and only once.
    val voiceReq = viewModel.voiceRequestAt.longValue
    fun voiceJustAsked() = canSpeak && System.currentTimeMillis() - viewModel.voiceRequestAt.longValue < 3_000
    LaunchedEffect(voiceReq) { if (voiceReq != 0L && voiceJustAsked()) speak() }
    LaunchedEffect(Unit) {
        if (opened != null) return@LaunchedEffect // back from the video it opened
        runCatching { fieldFocus.requestFocus() }
        if (voiceJustAsked()) return@LaunchedEffect
        kotlinx.coroutines.delay(50)
        keyboard?.show() // TV: focus alone doesn't open the on-screen keyboard
    }

    // Hold OK / long-press on a result: Watch, and "Replay earlier shows" for catch-up channels.
    var menuChannel by remember { mutableStateOf<Channel?>(null) }
    menuChannel?.let { ch ->
        val actions = buildList {
            add(com.fenyx.jtv.ui.main.ChannelAction(context.getString(R.string.home_watch)) { play(ch) })
            if (ch.isCatchup && onTab != null) add(com.fenyx.jtv.ui.main.ChannelAction(context.getString(R.string.home_action_replay_earlier), context.getString(R.string.home_action_replay_earlier_note)) {
                viewModel.requestGuideFocus(ch.id)
                onTab(com.fenyx.jtv.ui.main.PhoneTab.Guide)
            })
        }
        com.fenyx.jtv.ui.main.ChannelActionsDialog(ch, actions) { menuChannel = null }
    }

    val searchKey = Modifier.onPreviewKeyEvent { e ->
        // The remote's Search / mic key while on this screen: start voice search (or go to the field).
        val code = e.nativeKeyEvent.keyCode
        if (code != android.view.KeyEvent.KEYCODE_SEARCH && code != android.view.KeyEvent.KEYCODE_VOICE_ASSIST) return@onPreviewKeyEvent false
        if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) {
            if (canSpeak) speak() else runCatching { fieldFocus.requestFocus() }
        }
        true
    }
    val q = query.trim()
    // What the keyboard's "Search" key jumps to: the first item shown.
    val firstKey = when {
        q.isNotEmpty() && results.isNotEmpty() -> "r:${results[0].id}"
        q.isNotEmpty() && shows.isNotEmpty() -> showKey(shows[0])
        recents.isNotEmpty() -> "w:${recents[0].id}"
        else -> favourites.firstOrNull()?.let { "f:${it.id}" }
    }
    if (inOtt && com.fenyx.jtv.ui.ott.OttFound(ott, onPlayOtt)) return
    StagePage(modifier.then(searchKey), com.fenyx.jtv.ui.main.PhoneTab.Search, onTab, stringResource(R.string.search_title)) {
        Row(Modifier.widthIn(max = 720.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(1f)) {
                StageField(
                    query, {
                        voice.stop()
                        if (it != query) { ottSubmittedQuery = ""; ottFocusSubmitSeq = 0 }
                        query = it
                    },
                    Modifier.focusRequester(fieldFocus).onPreviewKeyEvent { e ->
                        if (!inOtt || (e.key != Key.Enter && e.key != Key.NumPadEnter)) return@onPreviewKeyEvent false
                        if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) {
                            keyboard?.hide()
                            submitOtt(query)
                        }
                        true
                    },
                    placeholder = stringResource(when {
                        voice.phase == VoicePhase.Listening -> R.string.search_speak_prompt
                        voice.active -> R.string.search_voice_wait
                        voice.problem != null -> voice.problem!!
                        inOtt -> R.string.ott_search_placeholder
                        else -> R.string.search_placeholder
                    }),
                    // "Search" on the keyboard closes it and moves to the first result.
                    keyboard = KeyboardOptions(imeAction = ImeAction.Search),
                    actions = KeyboardActions(onSearch = {
                        keyboard?.hide()
                        if (inOtt) submitOtt(query)
                        else if (firstKey != null) runCatching { firstResultFocus.requestFocus() }
                    }),
                    openKeyboard = false,
                    leading = {
                        if (voice.active) Icon(ImageVector.vectorResource(R.drawable.ic_mic), contentDescription = null, tint = c.tx,
                            // It grows with the voice: a sign that it hears.
                            modifier = Modifier.size(24.dp).graphicsLayer { val s = 1f + 0.35f * voice.level; scaleX = s; scaleY = s })
                        else Icon(Icons.Default.Search, contentDescription = null, tint = c.t2, modifier = Modifier.size(24.dp))
                        Spacer(Modifier.width(12.dp))
                    },
                )
            }
            if (canSpeak) JtvButton(stringResource(if (voice.active) R.string.search_voice_stop else R.string.search_speak), { speak() }, icon = ImageVector.vectorResource(R.drawable.ic_mic))
        }
        Spacer(Modifier.height(8.dp))
        // Every channel Jio has, only the languages chosen in Settings, or the videos of the OTT services.
        StageChoice(
            listOfNotNull(SearchIn.All to stringResource(R.string.search_scope_global), SearchIn.Mine to stringResource(R.string.search_scope_filtered),
                (SearchIn.Ott to stringResource(R.string.nav_ott)).takeIf { ott != null }),
            if (scope == SearchIn.Ott && !inOtt) SearchIn.All else scope, { scope = it },
        )
        if (inOtt) {
            com.fenyx.jtv.ui.ott.OttResults(
                ott, q, ottSubmittedQuery, ottSubmitSeq, ottFocusSubmitSeq, { ottFocusSubmitSeq = 0 },
                firstResultFocus, Modifier.weight(1f).fillMaxWidth(),
                onSelectQuery = { s -> voice.stop(); query = s; submitOtt(s) },
            )
            return@StagePage
        }

        if (q.isEmpty() && recents.isEmpty() && favourites.isEmpty()) {
            Text(stringResource(R.string.search_type_hint), style = textStyle(17.sp), color = c.t2, modifier = Modifier.padding(top = 24.dp))
            return@StagePage
        }
        // In the owner's order: search results, then Recently watched, then Favourites.
        val gridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()
        LaunchedEffect(q, recents.size, favourites.size) { gridState.scrollToItem(0) }
        val wide = isWideForm
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().hang(if (wide) RingRoom else 10.dp)) {
            // The same cards as Live TV on wide screens, the same rows on a phone.
            val cols = if (Jtv.isTv) 5 else if (wide) com.fenyx.jtv.ui.main.gridColumns(maxWidth.value, 156f, 4f, 2, 6) else 1
            val inset = if (wide) RingRoom else 10.dp
            LazyVerticalGrid(
                GridCells.Fixed(cols), Modifier.fillMaxSize().focusRestorer(), gridState,
                contentPadding = PaddingValues(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp), horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                fun heading(tag: String, title: String) = item(key = "h:$tag", span = { GridItemSpan(maxLineSpan) }, contentType = "header") {
                    StageHeading(title, Modifier.padding(start = inset))
                }
                @Composable
                fun Hit(key: String, ch: Channel, show: ShowHit?) {
                    LaunchedEffect(ch.id, epgMode) { if (epgMode) { kotlinx.coroutines.delay(200); viewModel.fetchNativeEpgIfMissing(ch.id) } }
                    val program = show?.program ?: epgData[ch.id]?.firstOrNull { it.startMs <= now && now < it.stopMs }
                    val note = show?.let {
                        if (it.live) stringResource(R.string.search_show_now, ch.name, formatTime(it.program.stopMs))
                        else stringResource(R.string.search_show_next, ch.name, formatTime(it.program.startMs))
                    }
                    val m = if (key == firstKey) Modifier.focusRequester(firstResultFocus) else Modifier
                    val star = ch.id in favoriteOrder
                    if (wide) StageCard(ch, if (show == null) ch.shownNo else 0, program?.posterUrl, star, false, { play(ch) }, { menuChannel = ch }, m,
                        label = show?.program?.title ?: ch.name, note = note)
                    else StageRow(ch, if (show == null) ch.shownNo else 0, program, now, star, false, { play(ch) }, { menuChannel = ch }, m, note = note)
                }
                fun section(tag: String, title: String, list: List<Channel>) {
                    if (list.isEmpty()) return
                    heading(tag, title)
                    gridItems(list, key = { "$tag:${it.id}" }, contentType = { "channel" }) { ch -> Hit("$tag:${ch.id}", ch, null) }
                }
                if (q.isNotEmpty()) {
                    if (results.isEmpty() && shows.isEmpty()) item(key = "none", span = { GridItemSpan(maxLineSpan) }, contentType = "note") {
                        Text(stringResource(R.string.search_no_match, q), style = textStyle(17.sp), color = c.t2, modifier = Modifier.padding(start = inset, top = 20.dp))
                    }
                    section("r", context.resources.getQuantityString(R.plurals.search_results, results.size, results.size), results)
                    if (shows.isNotEmpty()) {
                        heading("s", context.getString(R.string.search_shows))
                        gridItems(shows, key = { showKey(it) }, contentType = { "channel" }) { hit -> Hit(showKey(hit), hit.channel, hit) }
                    }
                }
                section("w", context.getString(R.string.search_recently_watched), recents)
                section("f", context.getString(R.string.search_favourites), favourites)
            }
        }
    }
}

/** Where Search looks. */
private enum class SearchIn { All, Mine, Ott }

private fun showKey(h: ShowHit) = "s:${h.channel.id}:${h.program.startMs}"
