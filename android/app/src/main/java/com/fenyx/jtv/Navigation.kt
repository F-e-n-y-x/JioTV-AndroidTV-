package com.fenyx.jtv

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.animation.togetherWith
import androidx.compose.ui.Alignment
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import androidx.compose.ui.platform.LocalContext
import com.fenyx.jtv.data.SettingsManager
import com.fenyx.jtv.ui.ott.name
import com.fenyx.jtv.ui.ott.part
import com.fenyx.jtv.theme.FormFactor
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.login.LoginScreen
import com.fenyx.jtv.ui.main.MainScreen
import com.fenyx.jtv.ui.main.MainViewModel
import com.fenyx.jtv.ui.main.PhoneTab
import com.fenyx.jtv.ui.main.groupsOf
import com.fenyx.jtv.ui.main.ofSource
import com.fenyx.jtv.ui.main.sourceIn
import com.fenyx.jtv.ui.settings.SettingsScreen
import com.fenyx.jtv.ui.player.TvPlayerScreen
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

// Sentinel for "the persisted setup mode hasn't loaded yet" so we don't flash the chooser on launch.
private const val SETUP_LOADING = "__loading__"

@Composable
private fun LoadingScreen() {
    androidx.compose.foundation.layout.Box(
        modifier = Modifier.fillMaxSize().background(com.fenyx.jtv.theme.Jtv.colors.bg),
        contentAlignment = Alignment.Center
    ) {
        androidx.compose.material3.CircularProgressIndicator(color = com.fenyx.jtv.theme.Jtv.colors.acc)
    }
}

/**
 * Phone/tablet player session. The player lives OUTSIDE NavDisplay (in [PlayerHost], drawn above it)
 * so it can shrink into the in-app mini player and keep playing while the user browses. TV keeps the
 * [Player] nav entry instead (Back leaves the player there, as before).
 */
@Immutable
private data class PlayerSession(
    val channelIndex: Int,
    val group: String?,
    val mini: Boolean = false,
    /** Bumped on every open, so an already-running player retunes instead of being rebuilt. */
    val token: Int = 0,
    /** Catch-up: replay this programme (null = live). */
    val catchup: com.fenyx.jtv.data.CatchupRequest? = null,
)

private val PlayerSessionSaver = Saver<MutableState<PlayerSession?>, Any>(
    save = { st ->
        val s = st.value
        if (s == null) arrayListOf<Any?>()
        else arrayListOf<Any?>(s.channelIndex, s.group, s.mini, s.token, ArrayList(com.fenyx.jtv.ui.player.catchupToList(s.catchup)))
    },
    restore = { v ->
        val l = v as List<*>
        mutableStateOf(
            if (l.size < 4) null
            else PlayerSession(
                l[0] as Int, l[1] as String?, l[2] as Boolean, l[3] as Int,
                catchup = (l.getOrNull(4) as? List<*>)?.let { com.fenyx.jtv.ui.player.catchupFromList(it) },
            )
        )
    },
)

/**
 * Bottom space the phone mini bar takes (0 when there is none). A State read only by [TopLevel], so a
 * minimise / expand re-lays out the tab screen and nothing else.
 */
/** Non-zero while the player is minimised (phone bar height). Screens read it to keep content clear. */
val LocalMiniBarInset = staticCompositionLocalOf<State<Dp>> { mutableStateOf(0.dp) }

internal fun isOttVisible(jioEnabled: Boolean?, ottEnabled: Boolean?): Boolean =
    (jioEnabled == true) && (ottEnabled == true)

internal fun isOttStartupBlocked(jioEnabled: Boolean?): Boolean =
    jioEnabled == null

internal data class OttLifecycleSnapshot(
    val active: Boolean = false,
    val sessionAccountKey: String? = null,
)

internal data class OttLifecyclePlan(
    val next: OttLifecycleSnapshot,
    val clearRepoCaches: Boolean = false,
    val disposeViewModel: Boolean = false,
)

internal fun planOttLifecycle(
    previous: OttLifecycleSnapshot,
    jioEnabled: Boolean?,
    ottEnabled: Boolean?,
    sessionAccountKey: String?,
): OttLifecyclePlan {
    val active = isOttVisible(jioEnabled, ottEnabled) && sessionAccountKey != null
    if (active) {
        val accountChanged = previous.sessionAccountKey != null && previous.sessionAccountKey != sessionAccountKey
        return OttLifecyclePlan(
            next = OttLifecycleSnapshot(
                active = true,
                sessionAccountKey = sessionAccountKey,
            ),
            clearRepoCaches = accountChanged,
            disposeViewModel = accountChanged,
        )
    }
    // Keep restored/previous OTT state untouched while preferences are still loading unless the user logged out.
    if (jioEnabled == null || ottEnabled == null) {
        if (sessionAccountKey == null && previous.active) {
            return OttLifecyclePlan(
                next = OttLifecycleSnapshot(),
                clearRepoCaches = true,
                disposeViewModel = true,
            )
        }
        return OttLifecyclePlan(next = previous)
    }
    val wasActive = previous.active
    return OttLifecyclePlan(
        next = OttLifecycleSnapshot(),
        clearRepoCaches = wasActive && sessionAccountKey == null,
        disposeViewModel = wasActive,
    )
}

internal fun sanitizeOttBackStackIfKnown(
    keys: List<NavKey>,
    jioEnabled: Boolean?,
    ottEnabled: Boolean?,
): List<NavKey>? {
    if (jioEnabled == null || ottEnabled == null) return null
    if (jioEnabled && ottEnabled) return null
    val cleaned = keys.filterNot { it is Ott || it is OttPlayer }
    return cleaned.ifEmpty { listOf(Main) }
}

/** Phone: a top-level screen above the bottom tab bar. Tablet: beside the nav rail. TV: as-is. */
@Composable
private fun TopLevel(
    tab: PhoneTab?,
    onTab: (PhoneTab) -> Unit,
    content: @Composable (Modifier) -> Unit,
) {
    when (if (Jtv.isPhoneLandscape) FormFactor.Tablet else Jtv.form) {
        FormFactor.Phone -> {
            val inset = LocalMiniBarInset.current
            // Live TV's and OTT's picture runs up under the status bar; the other tabs start below it.
            Column(Modifier.fillMaxSize().then(
                if (tab == PhoneTab.Live || tab == PhoneTab.Ott) Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
                else Modifier.safeDrawingPadding()
            )) {
                // Room for the docked mini bar, read in layout only (no recomposition on toggle).
                Box(Modifier.weight(1f).miniInsetPadding(inset)) { content(Modifier) }
                com.fenyx.jtv.ui.main.PhoneBottomBar(tab, onTab)
            }
        }
        FormFactor.Tablet -> Row(Modifier.fillMaxSize().safeDrawingPadding()) {
            com.fenyx.jtv.ui.main.TabletNavRail(tab, onTab)
            Box(Modifier.weight(1f)) { content(Modifier) }
        }
        FormFactor.Tv -> content(Modifier.safeDrawingPadding())
    }
}

/** Bottom padding from a State, applied in the layout phase. */
private fun Modifier.miniInsetPadding(inset: State<Dp>): Modifier = this.layout { measurable, constraints ->
    val pad = inset.value.roundToPx()
    val p = measurable.measure(constraints.offset(vertical = -pad))
    layout(p.width, constraints.constrainHeight(p.height + pad)) { p.place(0, 0) }
}

/** One OTT model for the OTT tab and Search. */
@Composable
private fun ottVm(owner: androidx.lifecycle.ViewModelStoreOwner, key: String?): com.fenyx.jtv.ui.ott.OttViewModel = viewModel(
    viewModelStoreOwner = owner, key = key,
    factory = androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.getInstance(LocalContext.current.applicationContext as android.app.Application),
)

@Composable
fun MainNavigation() {
    val context = LocalContext.current
    val settingsManager = androidx.compose.runtime.remember { SettingsManager(context) }
    val authData by settingsManager.authDataFlow.collectAsState(initial = null)
    // JioTV as a source (Settings → Playlists); off = own playlists only, no sign-in needed.
    val jioEnabled by settingsManager.jioEnabledFlow.collectAsState(initial = null)
    val ottEnabled by settingsManager.ottEnabledFlow.collectAsState(initial = null)
    val ottVisible = isOttVisible(jioEnabled, ottEnabled)
    val playlistGuides by com.fenyx.jtv.data.CustomPlaylist.guides.collectAsState()

    val backStack = rememberNavBackStack(Main)
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val mainViewModel: MainViewModel = viewModel()
    val ottSessionAccountKey = authData?.let { "${it.crmid}:${it.uniqueId}:${it.userId}" }
    androidx.compose.runtime.LaunchedEffect(ottSessionAccountKey) { com.fenyx.jtv.data.OttHistory.open(context.applicationContext, ottSessionAccountKey) }
    val ottActive = ottVisible && ottSessionAccountKey != null
    // Scoped owner so disabling OTT or switching/clearing accounts disposes OttViewModel and cancels its collectors/jobs.
    val ottVmOwner = remember(ottActive, ottSessionAccountKey) {
        if (!ottActive) null else object : androidx.lifecycle.ViewModelStoreOwner {
            override val viewModelStore = androidx.lifecycle.ViewModelStore()
        }
    }
    androidx.compose.runtime.DisposableEffect(ottVmOwner) {
        onDispose { ottVmOwner?.viewModelStore?.clear() }
    }
    val ottLifecycle = remember { mutableStateOf(OttLifecycleSnapshot()) }
    androidx.compose.runtime.LaunchedEffect(jioEnabled, ottEnabled, ottSessionAccountKey) {
        val plan = planOttLifecycle(
            previous = ottLifecycle.value,
            jioEnabled = jioEnabled,
            ottEnabled = ottEnabled,
            sessionAccountKey = ottSessionAccountKey,
        )
        ottLifecycle.value = plan.next
        if (plan.clearRepoCaches) {
            com.fenyx.jtv.data.OttRepository.clearAccountCache(context)
        }
        sanitizeOttBackStackIfKnown(backStack, jioEnabled, ottEnabled)?.let { cleaned ->
            if (cleaned != backStack.toList()) {
                backStack.clear()
                backStack.addAll(cleaned)
            }
        }
    }
    // Never pop the root: a double Back on a slow box (the fading-out screen still gets the key) used to
    // empty the stack and crash with "NavDisplay backstack cannot be empty".
    val pop: () -> Unit = { if (backStack.size > 1) backStack.removeAt(backStack.lastIndex) }
    // Phone tabs replace each other on top of Live TV (Back from a tab returns to Live TV).
    val onTab: (PhoneTab) -> Unit = { tab ->
        while (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
        when (tab) {
            PhoneTab.Live -> {}
            PhoneTab.Guide -> backStack.add(Guide)
            PhoneTab.Ott -> if (ottVisible) backStack.add(Ott)
            PhoneTab.Search -> backStack.add(Search)
            PhoneTab.Settings -> backStack.add(Settings)
        }
    }

    // Phone/tablet player session (null = no player). Held as a State and never read here, so opening,
    // minimising or expanding recomposes only the host (and TopLevel's inset), not the nav screens.
    val isTv = Jtv.isTv
    val session = rememberSaveable(saver = PlayerSessionSaver) { mutableStateOf<PlayerSession?>(null) }
    val playOtt: (com.fenyx.jtv.data.OttCatalogItem) -> Unit = { item ->
        if (!isTv) session.value = null
        if (backStack.lastOrNull() !is OttPlayer) {
            backStack.add(
                OttPlayer(
                    id = item.id,
                    title = item.title,
                    subtitle = item.subtitle,
                    description = item.description,
                    imageUrl = item.imageUrl,
                    streamType = item.streamType.wireValue,
                    providerId = item.providerId,
                    channelId = item.channelId,
                    contentId = item.contentId,
                    subCategoryId = item.subCategoryId,
                    contentType = item.contentType,
                    durationText = item.durationText,
                    clickElapsedMs = android.os.SystemClock.elapsedRealtime(),
                )
            )
        }
    }
    val miniBarInset = remember {
        derivedStateOf { if (session.value?.mini == true) com.fenyx.jtv.ui.player.MiniBarHeight else 0.dp }
    }

    /**
     * THE way to start playback of a channel: [group] the list it was picked from (null = all) and
     * [index] relative to it: favourites / all-global index inside their own list, null or any other
     * group index `displayChannels` (see `playIndex`). TV pushes the Player screen; phone/tablet open (or retune) the player
     * host in its expanded state — the same running player is reused if one is already up (mini).
     */
    fun openPlayer(index: Int, group: String?, catchup: com.fenyx.jtv.data.CatchupRequest? = null) {
        if (isTv) {
            // Guarantee only one Player ever lives on TV backStack
            while (backStack.any { it is Player }) {
                val idx = backStack.indexOfFirst { it is Player }
                if (idx >= 0) backStack.removeAt(idx) else break
            }
            backStack.add(Player(channelIndex = index, group = group, catchup = catchup))
        } else {
            val prev = session.value
            session.value = PlayerSession(index, group, mini = false, token = (prev?.token ?: 0) + 1, catchup = catchup)
        }
        // TV home screen "Watch Next": the live channel just opened (zaps follow via lastChannelId below).
        if (catchup == null) {
            val list = if (group == MainViewModel.GROUP_FAVORITES || group == MainViewModel.GROUP_ALL_GLOBAL)
                mainViewModel.getChannelsByGroup(group) else mainViewModel.displayChannels.value
            list.getOrNull(index)?.let { ch -> scope.launch { com.fenyx.jtv.data.WatchNext.publish(context, ch) } }
        }
    }

    val autoplayLastChannel by settingsManager.autoplayLastChannelFlow.collectAsState(initial = null)
    val lastChannelId by settingsManager.lastChannelIdFlow.collectAsState(initial = null)
    val lastChannelGroup by settingsManager.lastChannelGroupFlow.collectAsState(initial = null)
    // Saveable: an activity recreate (app language, device type) must not autoplay over Settings.
    val hasAutoPlayed = androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }
    // Autoplay asks for the channel load once; a load that ends empty then falls through to home.
    val autoplayFetchRequested = androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf(false) }
    // Use the COLLAPSED (display) list the player actually navigates, and wait for it to be populated
    // before autoplaying — otherwise autoplay fired against the raw list (wrong index) or before the
    // collapse ran (0 channels), which is what caused the black "0 channels / Loading…" screen on boot.
    val allChannels by mainViewModel.displayChannels.collectAsState()
    val isLoading by mainViewModel.isLoading.collectAsState()

    androidx.compose.runtime.LaunchedEffect(autoplayLastChannel, lastChannelId, allChannels, isLoading) {
        android.util.Log.d("Autoplay", "on=$autoplayLastChannel last=$lastChannelId list=${allChannels.size} loading=$isLoading done=${hasAutoPlayed.value}")
        when (autoplayLastChannel) {
            true -> {
                // The state copy starts as null; read the stored value so a not-yet-loaded id isn't taken as "none saved" (#38).
                val lastChannelId = lastChannelId ?: settingsManager.lastChannelIdFlow.first()
                when {
                    hasAutoPlayed.value -> { /* already handled */ }
                    // No channel was ever saved (or auth was cleared) -> don't hang on the spinner,
                    // just show the home screen.
                    lastChannelId == null -> hasAutoPlayed.value = true
                    // Kick off the channel load (served from cache when fresh, so this is fast).
                    allChannels.isEmpty() && !isLoading && !autoplayFetchRequested.value -> {
                        autoplayFetchRequested.value = true
                        mainViewModel.fetchChannels()
                    }
                    allChannels.isNotEmpty() -> {
                        hasAutoPlayed.value = true
                        val inGroup = lastChannelId?.let { id ->
                            lastChannelGroup?.let {
                                com.fenyx.jtv.ui.main.playIndex(id, it, mainViewModel.getChannelsByGroup(it), allChannels)
                            }
                        }
                        val channelIndex = allChannels.indexOfFirst { it.id == lastChannelId }
                        // A favourite/global channel may be absent from displayChannels (e.g. language filter): still open it.
                        val idx = inGroup ?: channelIndex.takeIf { it >= 0 }
                        android.util.Log.i("Autoplay", "last=$lastChannelId group=$lastChannelGroup found=${idx != null} list=${allChannels.size}")
                        if (idx != null && session.value == null) {
                            // Group no longer holds the channel (e.g. unfavourited): play it from all.
                            openPlayer(idx, if (inGroup != null) lastChannelGroup else null)
                        }
                    }
                    // Load finished but produced no channels (e.g. offline first run) -> fall through
                    // to the home screen instead of spinning forever.
                    // The shown list is filtered off the main thread and can lag the loaded one: wait for it (#38).
                    !isLoading && mainViewModel.allChannels.value.isEmpty() -> hasAutoPlayed.value = true
                }
            }
            false -> hasAutoPlayed.value = true
            else -> { /* null: setting not loaded yet */ }
        }
    }

    // ── LAN sync: "Play on TV" from a paired phone opens the player on that channel. ──
    androidx.compose.runtime.LaunchedEffect(Unit) {
        com.fenyx.jtv.sync.LanSync.playRequests.collect { channelId ->
            val index = mainViewModel.displayChannels.value.indexOfFirst { it.id == channelId }
            if (index >= 0) {
                // TV: replace a player already on top instead of stacking a second one.
                if (backStack.lastOrNull() is Player) backStack.removeAt(backStack.lastIndex)
                openPlayer(index, null)
            }
        }
    }

    // ── TV home screen "Watch Next" ──
    // Each later tune (zaps inside the player too) refreshes the entry. The first value is the channel
    // saved before this start, already published then; openPlayer covers re-opening that same channel.
    androidx.compose.runtime.LaunchedEffect(Unit) {
        settingsManager.lastChannelIdFlow.drop(1).filterNotNull().collectLatest { id ->
            val ch = mainViewModel.allChannels.value.firstOrNull { it.id == id }
                ?: mainViewModel.displayChannels.value.firstOrNull { it.id == id }
            if (ch != null) com.fenyx.jtv.data.WatchNext.publish(context, ch)
        }
    }
    // Opening that entry launches MainActivity with WatchNext.ACTION_PLAY (cold start: the activity's
    // intent; already running: onNewIntent). Played once signed in, channels are loaded and autoplay is done.
    val deepLinkId = remember { mutableStateOf<String?>(null) }
    androidx.compose.runtime.DisposableEffect(context) {
        val activity = context as? androidx.activity.ComponentActivity
        fun take(i: android.content.Intent?) {
            if (i?.action != com.fenyx.jtv.data.WatchNext.ACTION_PLAY) return
            deepLinkId.value = i.getStringExtra(com.fenyx.jtv.data.WatchNext.EXTRA_CHANNEL_ID)
            i.action = null // consumed: an activity re-creation must not replay it
        }
        take(activity?.intent)
        val listener = androidx.core.util.Consumer<android.content.Intent> { take(it) }
        activity?.addOnNewIntentListener(listener)
        onDispose { activity?.removeOnNewIntentListener(listener) }
    }
    androidx.compose.runtime.LaunchedEffect(deepLinkId.value, allChannels, hasAutoPlayed.value, authData != null, jioEnabled) {
        val id = deepLinkId.value ?: return@LaunchedEffect
        if ((authData == null && jioEnabled != false) || !hasAutoPlayed.value || allChannels.isEmpty()) return@LaunchedEffect
        deepLinkId.value = null
        // Autoplay already opened this very channel: keep it, don't retune.
        if (id == lastChannelId && (session.value != null || backStack.any { it is Player })) return@LaunchedEffect
        val idx = allChannels.indexOfFirst { it.id == id }
        if (idx >= 0) openPlayer(idx, null)
        else {
            // Hidden by the language filter: play it from the full list, as Search does.
            val g = mainViewModel.getChannelsByGroup(MainViewModel.GROUP_ALL_GLOBAL).indexOfFirst { it.id == id }
            if (g >= 0) openPlayer(g, MainViewModel.GROUP_ALL_GLOBAL)
        }
    }

    // Search started outside the screens (#34): the Search / mic key no screen took, or a search intent.
    // Opened once signed in and past autoplay, the same way the player's Search button does.
    val searchAsk by AppSearch.pending.collectAsState()
    androidx.compose.runtime.LaunchedEffect(searchAsk, hasAutoPlayed.value, authData != null, jioEnabled) {
        val req = searchAsk ?: return@LaunchedEffect
        if ((authData == null && jioEnabled != false) || !hasAutoPlayed.value) return@LaunchedEffect
        AppSearch.pending.value = null
        if (req.query != null) AppSearch.query.value = req.query else mainViewModel.requestVoiceSearch()
        if (isTv) {
            if (backStack.lastOrNull() !is Search) {
                if (backStack.lastOrNull() is Player) pop() // like the player's Search button: Back then goes to Live
                backStack.add(Search)
            }
        } else {
            session.value = session.value?.copy(mini = true)
            onTab(PhoneTab.Search)
        }
    }

    // Signing out ends any player session (it must not reappear after the next sign-in) and removes
    // the Watch Next entry.
    val hadAuth = remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(authData) {
        if (authData != null) hadAuth.value = true
        else if (hadAuth.value) {
            session.value = null; hadAuth.value = false
            backStack.removeAll { it is Player || it is Ott || it is OttPlayer } // TV: the old player must not come back on Back after signing in again
            if (backStack.isEmpty()) backStack.add(Main)
            com.fenyx.jtv.data.WatchNext.clear(context)
        }
    }

    // Onboarding router. When not logged in, pick the setup flow from the chosen method:
    //  - not chosen yet (first boot) -> Setup chooser
    //  - "phone" -> OTP LoginScreen (with a way back to the chooser)
    //  - "server" -> ServerSetupScreen (pull shared credentials)
    val setupMode by settingsManager.setupModeFlow.collectAsState(initial = SETUP_LOADING)
    // Simple / Advanced (Settings → Mode); not chosen = Advanced.
    val uiMode by settingsManager.uiModeFlow.collectAsState(initial = null)

    if (isOttStartupBlocked(jioEnabled)) {
        LoadingScreen()
    } else if (authData == null && jioEnabled == true) {
        // Sign-in is only needed for JioTV. Skip = own playlists only (JioTV off, back on in Settings;
        // the playlists are untouched either way).
        when (setupMode) {
            SETUP_LOADING -> LoadingScreen()
            null -> com.fenyx.jtv.ui.setup.SetupScreen(
                onChoosePhone = { scope.launch { settingsManager.setSetupMode("phone") } },
                onChooseServer = { scope.launch { settingsManager.setSetupMode("server") } },
                onChooseJtv = { scope.launch { settingsManager.setSetupMode("jtv") } },
                onSkip = { scope.launch { settingsManager.setJioEnabled(false) } },
                modifier = Modifier.safeDrawingPadding()
            )
            // NOTE: no safeDrawingPadding here — the setup screen paints its own full-bleed background
            // and top-anchors its content, so the page must NOT get the IME inset (that's what pushed
            // the whole screen up when the keyboard opened).
            "server" -> com.fenyx.jtv.ui.setup.ServerSetupScreen(
                onBack = { scope.launch { settingsManager.setSetupMode(null) } }
            )
            "jtv" -> com.fenyx.jtv.ui.setup.ServerSetupScreen(
                jtvMode = true,
                onBack = { scope.launch { settingsManager.setSetupMode(null) } }
            )
            else -> LoginScreen(
                onChangeMethod = { scope.launch { settingsManager.setSetupMode(null) } },
                modifier = Modifier.safeDrawingPadding()
            )
        }
    } else if (autoplayLastChannel == null || (autoplayLastChannel == true && !hasAutoPlayed.value)) {
        // Show blank loading screen while evaluating autoplay
        LoadingScreen()
    } else Box(Modifier.fillMaxSize()) {
      androidx.compose.runtime.CompositionLocalProvider(
          LocalMiniBarInset provides miniBarInset,
          com.fenyx.jtv.ui.main.LocalSimpleMode provides (
              uiMode == SettingsManager.UI_SIMPLE ||
              (jioEnabled == false && playlistGuides.isEmpty())
          ),
          com.fenyx.jtv.ui.main.LocalOttVisible provides ottVisible,
      ) {
        NavDisplay(
            backStack = backStack,
            onBack = pop,
            // One short cross-fade for every screen change — forward, Back, tab switch AND the system
            // predictive-back gesture (which otherwise shrinks the page), so going home always looks the same.
            transitionSpec = { androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(150)) togetherWith androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120)) },
            popTransitionSpec = { androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(150)) togetherWith androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120)) },
            predictivePopTransitionSpec = { _ -> androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(150)) togetherWith androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(120)) },
            // While the player is expanded it covers everything: skip drawing the screens under it
            // (read in the draw phase only, so this never recomposes them).
            modifier = Modifier.fillMaxSize().drawWithContent { if (session.value?.mini != false) drawContent() },
            entryProvider =
                entryProvider {
                entry<Main> {
                  TopLevel(PhoneTab.Live, onTab) { m ->
                    MainScreen(
                        onChannelClick = { index, group -> openPlayer(index, group) },
                        onSettingsClick = {
                            backStack.add(Settings)
                        },
                        onSearchClick = {
                            backStack.add(Search)
                        },
                        onGuideClick = { backStack.add(Guide) },
                        ottVisible = ottVisible,
                        onOttClick = { if (ottVisible) backStack.add(Ott) },
                        viewModel = mainViewModel,
                        modifier = m
                    )
                  }
                }
                entry<Guide> {
                  TopLevel(PhoneTab.Guide, onTab) { m ->
                    com.fenyx.jtv.ui.guide.GuideScreen(
                        viewModel = mainViewModel,
                        onPlay = { index, group -> openPlayer(index, group) },
                        onOpenSettings = { onTab(PhoneTab.Settings) },
                        modifier = m,
                        onTab = onTab,
                        onReplay = { index, group, cu -> openPlayer(index, group, cu) }, // catch-up
                    )
                  }
                }
                entry<Search> {
                  TopLevel(PhoneTab.Search, onTab) { m ->
                    com.fenyx.jtv.ui.search.SearchScreen(
                        viewModel = mainViewModel,
                        onTab = onTab,
                        onChannelClick = { index, group -> openPlayer(index, group) },
                        modifier = m,
                        ott = if (ottVisible && ottVmOwner != null) ottVm(ottVmOwner, ottSessionAccountKey) else null,
                        onPlayOtt = playOtt,
                    )
                  }
                }
                entry<Settings> {
                  TopLevel(PhoneTab.Settings, onTab) { m ->
                    SettingsScreen(
                        modifier = m,
                        mainViewModel = mainViewModel,
                        onBack = pop,
                        onTab = onTab
                    )
                  }
                }
                entry<Ott> {
                    if (!ottVisible || ottVmOwner == null) {
                        LoadingScreen()
                        androidx.compose.runtime.LaunchedEffect(jioEnabled, ottEnabled) {
                            sanitizeOttBackStackIfKnown(backStack, jioEnabled, ottEnabled)?.let { cleaned ->
                                backStack.clear()
                                backStack.addAll(cleaned)
                            }
                        }
                    } else {
                        val ottViewModel = ottVm(ottVmOwner, ottSessionAccountKey)
                        TopLevel(PhoneTab.Ott, onTab) { m ->
                            com.fenyx.jtv.ui.ott.OttCatalogScreen(
                                onTab = onTab,
                                onBack = pop,
                                onPlayItem = playOtt,
                                modifier = m,
                                ottViewModel = ottViewModel,
                            )
                        }
                    }
                }
                entry<OttPlayer> { ottArgs ->
                    if (!ottVisible) {
                        LoadingScreen()
                        androidx.compose.runtime.LaunchedEffect(ottVisible) {
                            sanitizeOttBackStackIfKnown(backStack, jioEnabled, ottEnabled)?.let { cleaned ->
                                backStack.clear()
                                backStack.addAll(cleaned)
                            }
                        }
                    } else {
                        if (isTv) {
                            val view = androidx.compose.ui.platform.LocalView.current
                            androidx.compose.runtime.DisposableEffect(Unit) {
                                val window = (view.context as? android.app.Activity)?.window
                                val ctl = window?.let { androidx.core.view.WindowInsetsControllerCompat(it, view) }
                                ctl?.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                                ctl?.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                                onDispose {
                                    if (!com.fenyx.jtv.theme.DeviceKind.isTv(context)) {
                                        ctl?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                                    }
                                }
                            }
                        }
                        val item = com.fenyx.jtv.data.OttCatalogItem(
                            id = ottArgs.id,
                            title = ottArgs.title,
                            subtitle = ottArgs.subtitle,
                            description = ottArgs.description,
                            imageUrl = ottArgs.imageUrl,
                            streamType = com.fenyx.jtv.data.OttStreamType.entries.firstOrNull {
                                it.wireValue == ottArgs.streamType
                            } ?: com.fenyx.jtv.data.OttStreamType.UNSUPPORTED,
                            providerId = ottArgs.providerId,
                            channelId = ottArgs.channelId,
                            contentId = ottArgs.contentId,
                            subCategoryId = ottArgs.subCategoryId,
                            contentType = ottArgs.contentType,
                            durationText = ottArgs.durationText,
                        )
                        val dummyChannel = com.fenyx.jtv.data.Channel(
                            id = item.id,
                            name = item.name,
                            logoUrl = item.imageUrl ?: "",
                            group = listOfNotNull(item.part, item.description?.takeIf { item.isClip }, item.durationText).joinToString(", ").ifEmpty { item.subtitle } ?: androidx.compose.ui.res.stringResource(R.string.nav_ott),
                            streamUrl = "",
                            language = "",
                            isDrm = false,
                            channelNumber = 0,
                            isCatchup = false,
                        )
                        TvPlayerScreen(
                            channels = listOf(dummyChannel),
                            initialIndex = 0,
                            allChannelsByGroup = emptyMap(),
                            groups = emptyList(),
                            onBack = pop,
                            onSettings = { backStack.add(Settings) },
                            isActive = backStack.lastOrNull() == ottArgs,
                            ottItem = item,
                        )
                    }
                }
                // TV only (phone/tablet use the PlayerHost below). Unchanged from before the mini player.
                entry<Player> { playerArgs ->
                    val view = androidx.compose.ui.platform.LocalView.current
                    androidx.compose.runtime.DisposableEffect(Unit) {
                        val window = (view.context as? android.app.Activity)?.window
                        val ctl = window?.let { androidx.core.view.WindowInsetsControllerCompat(it, view) }
                        ctl?.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                        ctl?.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                        onDispose {
                            if (!com.fenyx.jtv.theme.DeviceKind.isTv(context)) {
                                ctl?.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
                            }
                        }
                    }
                    val isTop = backStack.lastOrNull() == playerArgs
                    PlayerForChannel(
                        channelIndex = playerArgs.channelIndex,
                        group = playerArgs.group,
                        catchup = playerArgs.catchup, // catch-up
                        mainViewModel = mainViewModel,
                        onBack = pop,
                        onSettings = { backStack.add(Settings) },
                        // Remote buttons: Guide / Search replace the player (Back then goes to Live).
                        onRemoteScreen = { a ->
                            pop()
                            if (a == com.fenyx.jtv.data.RemoteAction.Search) mainViewModel.requestVoiceSearch()
                            backStack.add(if (a == com.fenyx.jtv.data.RemoteAction.Search) Search else Guide)
                        },
                        isActive = isTop,
                    )
                }
            },
        )
      }
        if (!isTv) PlayerHost(
            session = session,
            mainViewModel = mainViewModel,
            onSettings = { onTab(PhoneTab.Settings) },
            onRemoteScreen = { a ->
                if (a == com.fenyx.jtv.data.RemoteAction.Search) mainViewModel.requestVoiceSearch()
                onTab(if (a == com.fenyx.jtv.data.RemoteAction.Search) PhoneTab.Search else PhoneTab.Guide)
            },
        )
    }
}

/**
 * Phone/tablet player layer, drawn above NavDisplay. Composes [TvPlayerScreen] ONCE per session and
 * keeps it composed while minimised, so the ExoPlayer and its effects keep running (no rebuffer).
 * Expanded = the player page or full screen (the player handles the system bars); mini = phone bar docked above the tab bar,
 * or a 360dp card at the bottom-right on tablet (system bars shown).
 */
@Composable
private fun BoxScope.PlayerHost(
    session: MutableState<PlayerSession?>,
    mainViewModel: MainViewModel,
    onSettings: () -> Unit,
    onRemoteScreen: (com.fenyx.jtv.data.RemoteAction) -> Unit = {},
) {
    val s = session.value ?: return
    val mini = s.mini
    val phone = Jtv.isPhonePortrait

    // System bars: the player itself hides them, and only in true full screen (phone landscape, tablet
    // full screen). The portrait phone page and the tablet page keep them (see TvPlayerScreen).

    val frame = when {
        !mini -> Modifier
        phone -> Modifier.align(Alignment.BottomCenter)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(bottom = com.fenyx.jtv.ui.main.PhoneBottomBarHeight)
        else -> Modifier.align(Alignment.BottomEnd)
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(16.dp)
    }
    PlayerForChannel(
        channelIndex = s.channelIndex,
        group = s.group,
        mainViewModel = mainViewModel,
        onBack = { session.value = null },
        onSettings = {
            session.value = session.value?.copy(mini = true)
            onSettings()
        },
        mini = mini,
        onMinimize = { session.value = session.value?.copy(mini = true) },
        onExpand = { session.value = session.value?.copy(mini = false) },
        openToken = s.token,
        catchup = s.catchup, // catch-up
        modifier = frame,
        onRemoteScreen = { a ->
            session.value = session.value?.copy(mini = true)
            onRemoteScreen(a)
        },
    )
}

/** Builds the player's channel lists for one channel/group and shows [TvPlayerScreen]. */
@Composable
private fun PlayerForChannel(
    channelIndex: Int,
    group: String?,
    mainViewModel: MainViewModel,
    onBack: () -> Unit,
    onSettings: () -> Unit,
    mini: Boolean = false,
    onMinimize: (() -> Unit)? = null,
    onExpand: () -> Unit = {},
    openToken: Int = 0,
    catchup: com.fenyx.jtv.data.CatchupRequest? = null, // catch-up
    modifier: Modifier = Modifier,
    onRemoteScreen: (com.fenyx.jtv.data.RemoteAction) -> Unit = {},
    isActive: Boolean = true,
) {
    val groups by mainViewModel.groups.collectAsState()
    // Reactive (not a one-shot snapshot) so if the player is opened while the collapsed
    // list is still being built, it recomposes and fills in — no more Settings-and-back
    // workaround to recover from a "0 channels" launch.
    val allChannels by mainViewModel.displayChannels.collectAsState()

    // Memoize the expensive per-group grouping + index lookups so they run once per
    // channel-list change, not on every recomposition (this was a real source of
    // player-open / settings-open lag: it re-filtered all ~1300 channels for every group).
    // Favorites is offered as the first category inside the player too, so CH+/CH- and
    // the category list follow the user's own favorites order. The order is snapshotted
    // per channel-list change (NOT keyed on favorites): toggling a favorite mid-playback
    // would otherwise reshuffle the zapping list under the current index and jump channels.
    val whole = remember(group, allChannels) {
        if (group != null) mainViewModel.getChannelsByGroup(group)
        else allChannels
    }
    // [channelIndex] counts in the whole list; what the player then offers is the channel's own source only
    // (JioTV with JiotvPlus, or that playlist). Kept while this channel's player is open: the lists can change.
    val opened = remember(channelIndex, group, openToken) { arrayOfNulls<com.fenyx.jtv.data.Channel>(1) }
    val target = (if (group == MainViewModel.GROUP_FAVORITES || group == MainViewModel.GROUP_ALL_GLOBAL) whole else allChannels).getOrNull(channelIndex)
    if (opened[0] == null) opened[0] = target
    val source = opened[0]?.source
    val settings = androidx.compose.ui.platform.LocalContext.current.let { c -> remember(c) { com.fenyx.jtv.data.SettingsManager(c.applicationContext) } }
    val simple = settings.uiModeFlow.collectAsState(initial = null).value == com.fenyx.jtv.data.SettingsManager.UI_SIMPLE
    val channels = remember(whole, source, simple) { whole.ofSource(sourceIn(group, source, simple)) }
    val catPrefs by mainViewModel.categoryPrefs.collectAsState()
    val playerGroups = remember(groups, allChannels, catPrefs, source) {
        val own = groupsOf(source, groups)
        val base = if (mainViewModel.favoriteOrder.value.isEmpty()) own else listOf(MainViewModel.GROUP_FAVORITES) + own
        catPrefs.arrange(base, MainViewModel.GROUP_ALL)
    }
    val allChannelsByGroup = remember(playerGroups, allChannels, source, simple) {
        playerGroups.associateWith { g -> mainViewModel.getChannelsByGroup(g).ofSource(sourceIn(g, source, simple)) }
    }
    val openedId = opened[0]?.id
    val filteredIndex = remember(channels, openedId) {
        channels.indexOfFirst { it.id == openedId }.takeIf { it >= 0 } ?: channelIndex.coerceIn(0, (channels.size - 1).coerceAtLeast(0))
    }
    val variantsFor = remember(mainViewModel) { { id: String -> mainViewModel.variantsFor(id) } }

    TvPlayerScreen(
        channels = channels,
        initialIndex = filteredIndex,
        allChannelsByGroup = allChannelsByGroup,
        groups = playerGroups,
        onBack = onBack,
        onSettings = onSettings,
        variantsFor = variantsFor,
        initialGroup = group,
        source = source,
        modifier = modifier,
        mini = mini,
        onMinimize = onMinimize,
        onExpand = onExpand,
        openToken = openToken,
        catchup = catchup, // catch-up
        onRemoteScreen = onRemoteScreen,
        isActive = isActive,
    )
}
