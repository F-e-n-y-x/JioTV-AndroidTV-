package com.fenyx.jtv.ui.main

import com.fenyx.jtv.R
import com.fenyx.jtv.data.userText
import com.fenyx.jtv.i18n.UiText
import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.fenyx.jtv.data.Channel
import com.fenyx.jtv.data.JioApiClient
import com.fenyx.jtv.data.SettingsManager
import com.fenyx.jtv.data.FavoriteOrder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit

/** True when a channel's all-past guide may be refetched: never tried, or last tried an hour or more ago. */
internal fun pastGuideRefetchDue(lastMs: Long?, nowMs: Long): Boolean =
    lastMs == null || nowMs - lastMs >= 60 * 60_000L

class MainViewModel(application: Application) : AndroidViewModel(application) {

    /** When the remote's Search / mic key last opened Search: it then starts listening right away (#34). */
    val voiceRequestAt = androidx.compose.runtime.mutableLongStateOf(0L)
    fun requestVoiceSearch() { voiceRequestAt.longValue = System.currentTimeMillis() }

    /** A user-visible message in the app language (the application resources follow it; see AppLocale). */
    private fun str(@androidx.annotation.StringRes id: Int, vararg args: Any): String =
        getApplication<Application>().getString(id, *args)


    companion object {
        // Sentinel category values for the Home sidebar. Real Jio categories never collide with these.
        const val GROUP_ALL: String = "__ALL__"
        const val GROUP_FAVORITES: String = "__FAVORITES__"
        const val GROUP_RECENT: String = "__RECENT__"
        const val GROUP_ALL_GLOBAL: String = "__ALL_GLOBAL__"
        /** Every channel whose name ends in HD / FHD / UHD / 4K, from every category (#45). */
        const val GROUP_HD: String = "__HD__"
    }

    private val settingsManager = SettingsManager(application)
    private val epgRepository = com.fenyx.jtv.data.EpgRepository(application)
    val epgSyncStatus = epgRepository.syncStatus

    private val _epgData = MutableStateFlow<Map<String, List<com.fenyx.jtv.data.EpgProgram>>>(emptyMap())
    val epgData: StateFlow<Map<String, List<com.fenyx.jtv.data.EpgProgram>>> = _epgData.asStateFlow()

    private val _favoriteChannels = MutableStateFlow<Set<String>>(emptySet())
    val favoriteChannels: StateFlow<Set<String>> = _favoriteChannels.asStateFlow()

    /** Favorite ids in the user's chosen order (the Favorites category is shown in this order). */
    private val _favoriteOrder = MutableStateFlow<List<String>>(emptyList())
    val favoriteOrder: StateFlow<List<String>> = _favoriteOrder.asStateFlow()

    /** Settings → Categories, applied by every screen that lists categories. */
    val categoryPrefs: StateFlow<com.fenyx.jtv.data.CategoryPrefs> = settingsManager.categoryPrefsFlow
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, com.fenyx.jtv.data.CategoryPrefs())

    private val _allChannels = MutableStateFlow<List<Channel>>(emptyList())
    val allChannels: StateFlow<List<Channel>> = _allChannels.asStateFlow()

    // Channels as shown in the UI: language-variant collapsing is applied here when enabled, so every
    // consumer (grid, per-group player list, index maps) sees the same collapsed list.
    private val _displayChannels = MutableStateFlow<List<Channel>>(emptyList())
    /** Collapsed all-channels list (reactive) — used by Search. */
    val displayChannels: StateFlow<List<Channel>> = _displayChannels.asStateFlow()

    @Volatile
    private var variantMap: Map<String, List<com.fenyx.jtv.data.ChannelLanguage.Variant>> = emptyMap()

    /** Language feeds collapsed under the given representative channel id ([] when it isn't a family). */
    fun variantsFor(channelId: String): List<com.fenyx.jtv.data.ChannelLanguage.Variant> =
        variantMap[channelId] ?: _global.value.variants[channelId] ?: emptyList()

    // Every channel (no language / plan filter), grouped like Home when "Group language versions" is on:
    // Search and the player list opened from it ([GROUP_ALL_GLOBAL]) use this, so they don't list
    // History TV18 HD / Hindi / Tamil / Telugu separately (#62).
    private val _global = MutableStateFlow(GroupedGlobal.EMPTY)
    val global: StateFlow<GroupedGlobal> = _global.asStateFlow()

    private val _channels = MutableStateFlow<List<Channel>>(emptyList())
    val channels: StateFlow<List<Channel>> = _channels.asStateFlow()

    private val _groups = MutableStateFlow<List<String>>(emptyList())
    val groups: StateFlow<List<String>> = _groups.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _selectedGroup = MutableStateFlow<String?>(null)
    val selectedGroup: StateFlow<String?> = _selectedGroup.asStateFlow()

    private val _filteredChannels = MutableStateFlow<List<Channel>>(emptyList())
    val filteredChannels: StateFlow<List<Channel>> = _filteredChannels.asStateFlow()

    private var hasLoaded: Boolean = false

    // "Refresh from Server" button state (server mode).
    private val _serverRefreshing = MutableStateFlow(false)
    val serverRefreshing: StateFlow<Boolean> = _serverRefreshing.asStateFlow()
    private val _serverRefreshMsg = MutableStateFlow<String?>(null)
    val serverRefreshMsg: StateFlow<String?> = _serverRefreshMsg.asStateFlow()

    // In-app update state
    private val _updateInfo = MutableStateFlow<com.fenyx.jtv.data.AppUpdateManager.UpdateInfo?>(null)
    val updateInfo: StateFlow<com.fenyx.jtv.data.AppUpdateManager.UpdateInfo?> = _updateInfo.asStateFlow()

    private val _isCheckingUpdate = MutableStateFlow(false)
    val isCheckingUpdate: StateFlow<Boolean> = _isCheckingUpdate.asStateFlow()

    private val _isDownloadingUpdate = MutableStateFlow(false)
    val isDownloadingUpdate: StateFlow<Boolean> = _isDownloadingUpdate.asStateFlow()

    private val _updateDownloadProgress = MutableStateFlow(0f)
    val updateDownloadProgress: StateFlow<Float> = _updateDownloadProgress.asStateFlow()

    private val _updateDownloadedBytes = MutableStateFlow(0L)
    val updateDownloadedBytes: StateFlow<Long> = _updateDownloadedBytes.asStateFlow()

    private val _updateTotalBytes = MutableStateFlow(0L)
    val updateTotalBytes: StateFlow<Long> = _updateTotalBytes.asStateFlow()

    private val _updateStatusMessage = MutableStateFlow<String?>(null)
    val updateStatusMessage: StateFlow<String?> = _updateStatusMessage.asStateFlow()

    private val _updateError = MutableStateFlow<String?>(null)
    val updateError: StateFlow<String?> = _updateError.asStateFlow()

    private val _downloadedApkFile = MutableStateFlow<java.io.File?>(null)
    val downloadedApkFile: StateFlow<java.io.File?> = _downloadedApkFile.asStateFlow()

    /** Recently watched channel ids, newest first (written by the player on every tune). */
    private val _recentIds = MutableStateFlow<List<String>>(emptyList())
    val recentIds: StateFlow<List<String>> = _recentIds.asStateFlow()

    val hiddenLanguages: StateFlow<Set<String>> = settingsManager.hiddenLanguagesFlow
        .stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.Eagerly, emptySet())

    fun getAllLanguagesWithCounts(): Map<String, Int> {
        val all = _allChannels.value
        return if (all.isEmpty()) emptyMap()
        else all.flatMap { ch -> com.fenyx.jtv.data.ChannelLanguage.channelSupportedLanguages(ch).map { it.ifBlank { "Other" } } }
            .groupingBy { it }.eachCount()
    }

    fun setHiddenLanguages(hidden: Set<String>) {
        viewModelScope.launch { settingsManager.setHiddenLanguages(hidden) }
    }

    init {
        viewModelScope.launch {
            settingsManager.recentChannelsFlow.distinctUntilChanged().collect { _recentIds.value = it }
        }
        viewModelScope.launch {
            settingsManager.favoriteOrderFlow.distinctUntilChanged().collect { order ->
                _favoriteOrder.value = order
                _favoriteChannels.value = order.toSet()
            }
        }
        // Apply language filtering and language-variant collapsing.
        viewModelScope.launch {
            combine(
                _allChannels,
                settingsManager.groupLanguageVariantsFlow.distinctUntilChanged(),
                settingsManager.hiddenLanguagesFlow.distinctUntilChanged(),
                combine(settingsManager.hideNotInPlanFlow, settingsManager.notInPlanIdsFlow) { on, ids -> if (on) ids else null }
            ) { all, groupOn, hiddenLangs, notInPlan ->
                // Own-playlist channels skip both filters: they're the user's own pick (and often carry no language).
                val langFiltered = if (hiddenLangs.isEmpty()) all else all.filter { ch ->
                    ch.source.isNotEmpty() || com.fenyx.jtv.data.ChannelLanguage.channelSupportedLanguages(ch).any { it !in hiddenLangs }
                }
                // null = switch off. Hides Jio's paid add-ons and the channels Jio said aren't in the plan.
                val filtered = if (notInPlan == null) langFiltered
                    else langFiltered.filterNot { it.source.isEmpty() && (it.businessType == "premium" || it.id in notInPlan) }
                val effective = if (filtered.isEmpty()) all else filtered
                val pair = if (groupOn && effective.isNotEmpty()) com.fenyx.jtv.data.ChannelLanguage.collapse(effective)
                else effective to emptyMap<String, List<com.fenyx.jtv.data.ChannelLanguage.Variant>>()
                pair
            }.flowOn(kotlinx.coroutines.Dispatchers.Default).collect { (display, map) ->
                variantMap = map
                _displayChannels.value = display
                val validGroups = withHdGroup(display.map { it.group }.distinct().sorted(), display)
                if (validGroups.isNotEmpty()) _groups.value = validGroups
            }
        }
        viewModelScope.launch {
            combine(_allChannels, settingsManager.groupLanguageVariantsFlow.distinctUntilChanged()) { all, groupOn -> groupedGlobal(all, groupOn) }
                .flowOn(kotlinx.coroutines.Dispatchers.Default).collect { _global.value = it }
        }
        // Playlists or the JioTV switch changed (Settings, the phone page, a restored backup): reload the
        // list from one place. The first value is skipped: the normal startup load covers it.
        viewModelScope.launch {
            var before: List<com.fenyx.jtv.data.Playlist>? = null
            combine(settingsManager.playlistsFlow, settingsManager.jioEnabledFlow) { p, j -> p to j }
                .distinctUntilChanged().collect { (now, _) ->
                    val prev = before
                    before = now
                    if (prev == null) return@collect
                    // New or re-pointed playlists download now; the rest use their saved copy.
                    val force = now.filter { p -> prev.none { it.id == p.id && it.sourceUrl() == p.sourceUrl() && it.userAgent == p.userAgent } }.mapTo(HashSet()) { it.id }
                    reloadSources(force)
                    // Another guide or time shift: the programmes shown so far are the old ones.
                    now.filter { p -> prev.any { it.id == p.id && (it.guideLinks != p.guideLinks || it.guideShiftMin != p.guideShiftMin) } }.forEach(::forgetGuide)
                }
        }
        // Settings → Reload playlists: saved copies older than this download again, at start and on this
        // interval while the app stays open (links with tokens that expire after hours, #71).
        viewModelScope.launch {
            combine(settingsManager.playlistReloadMinFlow, settingsManager.playlistsFlow) { min, list ->
                com.fenyx.jtv.data.CustomPlaylist.freshMs = min * 60_000L
                // A playlist can have its own time: look as often as the shortest one asks.
                list.filter { it.enabled }.map { it.freshMs(min * 60_000L) }.filter { it != Long.MAX_VALUE }.minOrNull() ?: (min * 60_000L)
            }.distinctUntilChanged().collectLatest { ms ->
                while (true) {
                    delay(ms)
                    if (hasLoaded && settingsManager.playlistsFlow.first().any { it.enabled }) runCatching { reloadSources(emptySet()) }
                }
            }
        }
        // Compute filtered/sorted channels reactively in the ViewModel (not in Compose)
        viewModelScope.launch {
            combine(_displayChannels, _selectedGroup, _favoriteOrder, _recentIds) { all, group, order, recent ->
                // Recents only matter for the Recent category; other groups ignore them (the StateFlow
                // dedups an identical list, so a zap doesn't recompose the home list).
                channelsFor(all, group, order, if (group == GROUP_RECENT) recent else emptyList())
            }.flowOn(kotlinx.coroutines.Dispatchers.Default).collect { _filteredChannels.value = it }
        }
        // NOTE: EPG is intentionally NOT fetched here. Downloading + parsing the XMLTV file on every
        // launch hammered the CPU on low-end TVs and slowed boot. MainScreen triggers fetchEpg() only
        // when EPG mode is enabled, and Settings offers a manual refresh.

        // Server mode: keep credentials fresh in the BACKGROUND. The app boots instantly on the cached
        // credentials (never blocks on the network); this quietly re-pulls the server's centrally
        // refreshed token once shortly after launch and every few hours, so a rotating shared token
        // never breaks playback and the user never has to re-run setup. Failures are ignored — the
        // cached credentials keep working until the next attempt, and a stream 401 also self-heals.
        viewModelScope.launch {
            val mode = settingsManager.setupModeFlow.first()
            if (mode == "server" || mode == "jtv") {
                while (true) {
                    // Signed out since the last pass: don't pull credentials back in.
                    if (settingsManager.authDataFlow.first() != null) syncServerCredentialsQuietly()
                    kotlinx.coroutines.delay(3 * 60 * 60 * 1000L) // every 3h while the app is open
                }
            }
        }

        // Quiet background update check, late enough that its pop-up doesn't land on the user while
        // they're still finding a channel right after launch.
        viewModelScope.launch {
            kotlinx.coroutines.delay(30_000L)
            checkForUpdates(manual = false)
        }
    }

    private suspend fun syncServerCredentialsQuietly() {
        if (settingsManager.authDataFlow.first() == null) return // signed out
        val mode = settingsManager.setupModeFlow.first()
        val urls = com.fenyx.jtv.data.ServerClient.candidateUrls(mode, settingsManager.serverUrlFlow.first())
        if (urls.all { it.isBlank() }) return
        val tok = settingsManager.serverTokenFlow.first()
        // A server without the credentials endpoint (404) answers the same every time: remember that
        // for this server + token and stop asking on every launch. A new server or token tries again.
        val serverKey = (urls + tok).joinToString("|").hashCode().toString()
        val flags = getApplication<Application>().getSharedPreferences("server_sync", android.content.Context.MODE_PRIVATE)
        if (flags.getString("creds_404_for", null) == serverKey) return
        com.fenyx.jtv.data.ServerClient.fetchCredentials(urls, tok)
            .onSuccess { kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { settingsManager.saveAuthData(it) } }
            .onFailure { e ->
                if (e.message?.contains("404") == true) flags.edit().putString("creds_404_for", serverKey).apply()
            }
    }

    /**
     * "Refresh from Server" button: forces the server to refresh the Jio token (POST /api/refresh),
     * pulls the fresh credentials, and force-reloads the channel list. Surfaces status via
     * [serverRefreshing] / [serverRefreshMsg].
     */
    fun refreshFromServer() {
        if (_serverRefreshing.value) return
        viewModelScope.launch {
            _serverRefreshing.value = true
            _serverRefreshMsg.value = null
            val mode = settingsManager.setupModeFlow.first()
            val urls = com.fenyx.jtv.data.ServerClient.candidateUrls(mode, settingsManager.serverUrlFlow.first())
            val tok = settingsManager.serverTokenFlow.first()
            com.fenyx.jtv.data.ServerClient.refreshCredentials(urls, tok)
                .onSuccess { auth ->
                    kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { settingsManager.saveAuthData(auth) }
                    // Also force a fresh channel-list pull from the network.
                    val app = getApplication<Application>()
                    val result = JioApiClient.getMobileChannelList(app, forceNetwork = true)
                    result.getOrNull()?.takeIf { it.isNotEmpty() }?.let { publishChannels(it) }
                    _serverRefreshMsg.value = str(R.string.home_refreshed)
                }
                .onFailure { _serverRefreshMsg.value = it.userText(UiText.of(R.string.home_refresh_failed)).resolve(getApplication()) }
            _serverRefreshing.value = false
            kotlinx.coroutines.delay(4000)
            _serverRefreshMsg.value = null
        }
    }

    /** Get all channels (unfiltered, collapsed) for the player's channel switching */
    fun getAllChannels(): List<Channel> = _displayChannels.value

    /** Get channels filtered by group for channel switching within a category, sorted by favorites */
    fun getChannelsByGroup(group: String?): List<Channel> =
        channelsFor(_displayChannels.value, group, _favoriteOrder.value, if (group == GROUP_RECENT) _recentIds.value else emptyList())

    /**
     * One ordering rule for the grid AND the player's zapping list: the Favorites category follows the
     * user's saved order; every other category puts favorites first (in that same order), then the
     * rest by channel number.
     */
    private fun channelsFor(all: List<Channel>, group: String?, order: List<String>, recent: List<String> = emptyList()): List<Channel> {
        if (group == GROUP_RECENT) {
            val byId = all.associateBy { it.id }
            return recent.mapNotNull { byId[it] }
        }
        if (group == GROUP_FAVORITES) {
            // Persistent Favorites: Resolve against ALL channels so favorited channels
            // remain visible even when their language is filtered out from Live TV!
            val pool = if (_allChannels.value.isNotEmpty()) _allChannels.value else all
            return FavoriteOrder.sortedFavorites(pool, order) { it.id }
        }
        if (group == GROUP_ALL_GLOBAL) {
            return _global.value.channels.ifEmpty { _allChannels.value.sortedWith(com.fenyx.jtv.data.ChannelListOrder) }
        }
        val list = when (group) {
            null, GROUP_ALL -> all
            GROUP_HD -> all.filter { isHdName(it.name) }
            else -> all.filter { it.group == group }
        }
        if (order.isEmpty()) return list.sortedWith(com.fenyx.jtv.data.ChannelListOrder)
        val rank = order.withIndex().associate { (i, id) -> id to i }
        return list.sortedWith(compareBy<Channel> { rank[it.id] ?: Int.MAX_VALUE }.then(com.fenyx.jtv.data.ChannelListOrder))
    }

    // ── Favorites editing ──

    fun toggleFavorite(channelId: String) {
        viewModelScope.launch { settingsManager.toggleFavoriteChannel(channelId) }
    }

    /**
     * Saves a new order for the favorites currently shown. The in-memory order is updated first so
     * the grid doesn't flash back to the old order while DataStore writes.
     */
    fun saveFavoriteOrder(visibleIds: List<String>) {
        val merged = FavoriteOrder.merge(_favoriteOrder.value, visibleIds)
        if (merged == _favoriteOrder.value) return
        _favoriteOrder.value = merged
        viewModelScope.launch { settingsManager.setFavoriteOrder(merged) }
    }

    /** Groups favorites by category (categories in first-appearance order, stable inside each). */
    fun groupFavoritesByCategory() {
        val visible = FavoriteOrder.sortedFavorites(_displayChannels.value, _favoriteOrder.value) { it.id }
        saveFavoriteOrder(FavoriteOrder.groupByCategory(visible) { it.group }.map { it.id })
    }

    private val _pickedSource = MutableStateFlow<String?>(null)
    /** The source Home and the guide show: "" = JioTV, else a playlist's id; null = never picked. */
    val pickedSource: StateFlow<String?> = _pickedSource.asStateFlow()

    /** Shows [source] from now on, starting with all its channels. */
    fun pickSource(source: String) {
        rememberSource(source)
        if (_selectedGroup.value != GROUP_ALL) setSelectedGroup(GROUP_ALL)
    }

    private fun rememberSource(source: String) {
        if (_pickedSource.value == source) return
        _pickedSource.value = source
        viewModelScope.launch { settingsManager.setHomeSource(source) }
    }

    fun setSelectedGroup(group: String?) {
        // A source's own category can only be open under that source.
        if (group != null && !isSharedCategory(group)) rememberSource(sourceOfGroup(group))
        _selectedGroup.value = group
        // Persist to DataStore
        group?.let {
            viewModelScope.launch {
                settingsManager.setLastSelectedCategory(it)
            }
        }
    }

    private suspend fun publishChannels(parsedChannels: List<Channel>) {
        _allChannels.value = parsedChannels
        _channels.value = parsedChannels
        _groups.value = withHdGroup(parsedChannels.map { it.group }.distinct().sorted(), parsedChannels)
        hasLoaded = true

        // Restore last selected category (accepting the "All"/"Favorites" pseudo-categories),
        // defaulting new users to "All" so the first screen shows everything.
        if (_selectedGroup.value == null) {
            val lastCategory = settingsManager.lastSelectedCategoryFlow.first()
            if (_pickedSource.value == null) _pickedSource.value = settingsManager.homeSourceFlow.first()
            val groups = _groups.value
            _selectedGroup.value = when {
                lastCategory == GROUP_ALL || lastCategory == GROUP_FAVORITES -> lastCategory
                lastCategory != null && groups.contains(lastCategory) -> lastCategory
                else -> GROUP_ALL
            }
        }
    }

    fun fetchChannels(port: Int = 0) {
        // Skip if already loaded with data
        if (hasLoaded && _allChannels.value.isNotEmpty()) {
            Log.d("MainViewModel", "Channels already loaded, skipping fetch")
            return
        }
        // Loading from the moment it's asked for, not only on the network path: start-with-last-channel
        // read "not loading + no channels" before the saved list arrived and gave up (#38).
        _isLoading.value = true

        viewModelScope.launch {
            _error.value = null
            val app = getApplication<Application>()
            if (!settingsManager.jioEnabledFlow.first()) { loadPlaylistsOnly(); return@launch }

            // 1) Instant load from disk so the UI appears immediately (no network wait on boot).
            // readChannelCache is now a suspend fun that handles its own IO dispatch internally
            // (including loading Zee channels without runBlocking deadlock risk).
            val cached = JioApiClient.readChannelCache(app)
            val cacheFresh = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { JioApiClient.isChannelCacheFresh(app) }
            if (cached != null) {
                publishChannels(cached)
                _isLoading.value = false
                Log.d("MainViewModel", "Loaded ${cached.size} channels from cache (fresh=$cacheFresh)")
            } else {
                _isLoading.value = true
            }

            // 2) Revalidate over the network only when there is no cache or it's stale.
            if (cached == null || !cacheFresh) {
                val result = JioApiClient.getMobileChannelList(app, forceNetwork = true)
                if (result.isSuccess) {
                    val parsedChannels = result.getOrNull() ?: emptyList()
                    if (parsedChannels.isNotEmpty()) {
                        publishChannels(parsedChannels)
                    } else if (cached == null) {
                        _error.value = str(R.string.home_no_channels_found)
                    }
                } else if (cached == null) {
                    _error.value = result.exceptionOrNull().userText(UiText.of(R.string.home_error_with_detail, result.exceptionOrNull()?.message.orEmpty())).resolve(getApplication())
                }
            }

            _isLoading.value = false

            // 3) The fresh cache was built from the saved third-party playlists/tokens; refresh those
            // now that the list is on screen, and re-publish only if something changed.
            if (cached != null && cacheFresh) {
                val current = _allChannels.value
                val refreshed = runCatching { JioApiClient.refreshThirdPartyChannels(app, current) }.getOrNull()
                if (refreshed != null && refreshed != current && _allChannels.value === current) publishChannels(refreshed)
            }
        }
    }

    /** JioTV off: the list is JiotvPlus(CNCVerse) (when enabled) + own playlists (saved copies first, then network). */
    private suspend fun loadPlaylistsOnly() {
        val app = getApplication<Application>()
        val saved = com.fenyx.jtv.data.ZeeRepository.loadCncVerseChannels(app, network = false) +
            com.fenyx.jtv.data.CustomPlaylist.load(app, network = false)
        if (saved.isNotEmpty()) publishChannels(saved)
        _isLoading.value = saved.isEmpty()
        publishChannels(
            com.fenyx.jtv.data.ZeeRepository.loadCncVerseChannels(app, network = true) +
                com.fenyx.jtv.data.CustomPlaylist.load(app, network = true)
        )
        _isLoading.value = false
    }

    private val _playlistsLoading = MutableStateFlow(false)
    /** True while playlists are being (re)loaded after a change in Settings or from the phone page. */
    val playlistsLoading: StateFlow<Boolean> = _playlistsLoading.asStateFlow()

    /**
     * The one place the list is rebuilt after a source change: JioTV (with its bundled extras) only when
     * it is on, plus every enabled playlist; [force] = playlist ids to download now.
     */
    /** Settings → a playlist → Reload now: the playlist and its guide. */
    fun reloadPlaylist(p: com.fenyx.jtv.data.Playlist) {
        viewModelScope.launch {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.fenyx.jtv.data.PlaylistGuide.expire(getApplication(), p.id) }
            reloadSources(setOf(p.id))
            forgetGuide(p)
        }
    }

    /** Playlist [p]'s programmes are read again by the next screen that shows them. */
    private fun forgetGuide(p: com.fenyx.jtv.data.Playlist) {
        pendingEpg.keys.filter(p::ownsChannelId).forEach { pendingEpg.remove(it) }
        _epgData.value = _epgData.value.filterKeys { !p.ownsChannelId(it) }
    }

    /** Saves [p] over the stored playlist with its id; a playlist removed meanwhile stays removed. */
    fun updatePlaylist(p: com.fenyx.jtv.data.Playlist) {
        viewModelScope.launch {
            val list = settingsManager.playlistsFlow.first()
            if (list.any { it.id == p.id && it != p }) settingsManager.setPlaylists(list.map { if (it.id == p.id) p else it })
        }
    }

    private suspend fun reloadSources(force: Set<String>) {
        val app = getApplication<Application>()
        _playlistsLoading.value = true
        try {
            if (force.isNotEmpty()) com.fenyx.jtv.data.CustomPlaylist.load(app, network = true, force = force)
            if (!settingsManager.jioEnabledFlow.first()) {
                publishChannels(
                    com.fenyx.jtv.data.ZeeRepository.loadCncVerseChannels(app, network = true) +
                        com.fenyx.jtv.data.CustomPlaylist.load(app, network = true)
                )
                return
            }
            val jio = _allChannels.value.filter { it.source.isEmpty() && !com.fenyx.jtv.data.CustomPlaylist.isCustom(it.channelNumber) }
            if (jio.isEmpty()) {
                // JioTV just turned on (or nothing loaded yet): the full load adds the playlists too.
                hasLoaded = false
                fetchChannels()
                return
            }
            val merged = runCatching { JioApiClient.refreshThirdPartyChannels(app, jio) }.getOrNull() ?: return
            publishChannels(merged)
        } finally {
            _playlistsLoading.value = false
        }
    }

    fun fetchEpg(forceRefresh: Boolean = false) {
        viewModelScope.launch {
            if (!settingsManager.jioEnabledFlow.first()) return@launch // the guide file is Jio's
            val url = settingsManager.epgUrlFlow.first()
            val data = epgRepository.getEpgData(url, forceRefresh)
            
            // Merge with existing native EPG data so we don't wipe it out
            val newData = data.toMutableMap()
            _epgData.value.forEach { (channelId, programs) ->
                if (!newData.containsKey(channelId)) {
                    newData[channelId] = programs
                }
            }
            _epgData.value = newData
        }
    }

    private val fetchingEpgChannels = mutableSetOf<String>()
    // Cap concurrent native-EPG requests: scrolling the EPG list fast used to fire one network call
    // per newly-visible row, flooding a weak TV with dozens of parallel connections.
    private val epgFetchSemaphore = kotlinx.coroutines.sync.Semaphore(4)

    // Guide data for the visible rows arrives one channel at a time. Publishing each one separately
    // re-laid-out the whole list ~15 times in a row on weak TVs; collect them and publish at most every
    // 250 ms instead (one update per batch).
    private val pendingEpg = java.util.concurrent.ConcurrentHashMap<String, List<com.fenyx.jtv.data.EpgProgram>>()
    private var epgFlushJob: kotlinx.coroutines.Job? = null
    private fun queueEpg(channelId: String, programs: List<com.fenyx.jtv.data.EpgProgram>) {
        pendingEpg[channelId] = programs
        if (epgFlushJob?.isActive == true) return
        epgFlushJob = viewModelScope.launch {
            kotlinx.coroutines.delay(250)
            val batch = HashMap(pendingEpg); batch.keys.forEach { pendingEpg.remove(it) }
            if (batch.isNotEmpty()) {
                val cur = _epgData.value
                // Keep any earlier days a catch-up fetch already merged in for that channel.
                _epgData.value = cur + batch.mapValues { (id, progs) ->
                    cur[id].orEmpty().filter { it.stopMs <= progs.first().startMs } + progs
                }
            }
            if (pendingEpg.isNotEmpty()) { epgFlushJob = null; pendingEpg.entries.firstOrNull()?.let { (k, v) -> queueEpg(k, v) } }
        }
    }

    fun fetchNativeEpgIfMissing(channelId: String) {
        val currentData = _epgData.value[channelId]
        // Only earlier catch-up days loaded (no programme reaching now) still counts as missing.
        val nowMs = System.currentTimeMillis()
        // An all-past guide (a TV left on overnight) refetches, at most once an hour per channel.
        val missing = currentData.isNullOrEmpty() ||
            (currentData.none { it.stopMs > nowMs } && pastGuideRefetchDue(pastOnlyChecked[channelId], nowMs))
                .also { if (it) pastOnlyChecked[channelId] = nowMs }
        if (missing && !fetchingEpgChannels.contains(channelId)) {
            fetchingEpgChannels.add(channelId)
            viewModelScope.launch {
                try {
                    // Own playlists: their guide file, off the permits (its first download can take a minute).
                    if (com.fenyx.jtv.data.CustomPlaylist.isCustom(channelId)) {
                        val programs = com.fenyx.jtv.data.PlaylistGuide.programs(getApplication(), channelId)
                        if (programs.isNotEmpty()) queueEpg(channelId, programs)
                        return@launch
                    }
                    epgFetchSemaphore.withPermit {
                        com.fenyx.jtv.data.StreamFirst.await()
                        var programs = epgRepository.getNativeEpgForChannel(channelId)
                        // Jio's "today" (offset 0) lags for hours after midnight and ends before now;
                        // then its "tomorrow" is the real today.
                        if (programs.none { it.stopMs > System.currentTimeMillis() }) {
                            programs = (programs + epgRepository.getNativeEpgForChannel(channelId, offset = 1))
                                .distinctBy { it.startMs }.sortedBy { it.startMs }
                        }
                        if (programs.isNotEmpty()) queueEpg(channelId, programs)
                    }
                } finally {
                    fetchingEpgChannels.remove(channelId)
                }
            }
        }
    }

    // ── Catch-up: older guide days, and "Replay earlier shows" from a channel's options ──

    /** "channelId:offset" pairs already fetched (or in flight) for past days. */
    private val pastEpgFetched = HashSet<String>()
    /** Channel id → when its all-past guide was last refetched. */
    private val pastOnlyChecked = HashMap<String, Long>()

    /**
     * Fetches Jio's guide for an earlier day ([offset] -1 … -6) of a catch-up channel and merges it
     * into [epgData] (de-duplicated by start time, sorted). Once per channel and day per session.
     */
    fun fetchPastEpgIfMissing(channelId: String, offset: Int) {
        if (offset >= 0 || offset < com.fenyx.jtv.data.Catchup.OLDEST_OFFSET) return
        val key = "$channelId:$offset"
        if (!pastEpgFetched.add(key)) return
        viewModelScope.launch {
            val programs = epgFetchSemaphore.withPermit { epgRepository.getNativeEpgForChannel(channelId, offset) }
            if (programs.isEmpty()) { pastEpgFetched.remove(key); return@launch }
            val merged = HashMap<Long, com.fenyx.jtv.data.EpgProgram>()
            programs.forEach { merged[it.startMs] = it }
            _epgData.value[channelId]?.forEach { merged[it.startMs] = it }
            _epgData.value = _epgData.value + (channelId to merged.values.sortedBy { it.startMs })
        }
    }

    /** Set by "Replay earlier shows": the guide opens on this channel's row, a little back in time. */
    private val _guideFocusChannel = MutableStateFlow<String?>(null)
    val guideFocusChannel: StateFlow<String?> = _guideFocusChannel.asStateFlow()
    fun requestGuideFocus(channelId: String) { _guideFocusChannel.value = channelId }
    fun consumeGuideFocus() { _guideFocusChannel.value = null }

    fun retry() {
        hasLoaded = false
        fetchChannels()
    }

    /** Settings → Stable or beta. Forgets what the other choice found, then looks again. */
    fun setBetaUpdates(beta: Boolean) {
        viewModelScope.launch {
            if (settingsManager.betaUpdatesFlow.first() == beta) return@launch
            settingsManager.setBetaUpdates(beta)
            _updateInfo.value = null
            _updateStatusMessage.value = null
            _downloadedApkFile.value = null
            com.fenyx.jtv.data.AutoUpdater.forget()
            checkForUpdates(manual = true)
        }
    }

    fun checkForUpdates(manual: Boolean = false) {
        if (_isCheckingUpdate.value || _isDownloadingUpdate.value) return
        viewModelScope.launch {
            _isCheckingUpdate.value = true
            _updateError.value = null
            if (manual) _updateStatusMessage.value = str(R.string.home_update_checking)
            val app = getApplication<Application>()
            val beta = settingsManager.betaUpdatesFlow.first()
            val result = com.fenyx.jtv.data.AppUpdateManager.checkForUpdate(app, beta)
            // Changed between stable and beta meanwhile: this answer is for the other choice.
            if (settingsManager.betaUpdatesFlow.first() != beta) {
                _isCheckingUpdate.value = false
                checkForUpdates(manual)
                return@launch
            }
            result.onSuccess { info ->
                // Automatic updates (#80): the background check downloads and installs it quietly
                // instead of showing the pop-up; the manual check still shows it.
                if (!manual && info != null && info.isUpdateAvailable && autoUpdateQuietly(info, beta)) {
                    _isCheckingUpdate.value = false
                    return@launch
                }
                _updateInfo.value = info
                if (info != null && info.isUpdateAvailable) {
                    _updateStatusMessage.value = str(R.string.home_update_available, info.versionName)
                } else if (manual) {
                    _updateStatusMessage.value = str(R.string.home_update_up_to_date)
                }
            }.onFailure { err ->
                if (manual) {
                    _updateError.value = str(R.string.home_update_check_failed)
                    _updateStatusMessage.value = str(R.string.home_update_check_failed)
                }
            }
            _isCheckingUpdate.value = false
        }
    }

    /** True when Automatic updates took [info] over (downloading it in the background). */
    private suspend fun autoUpdateQuietly(info: com.fenyx.jtv.data.AppUpdateManager.UpdateInfo, beta: Boolean): Boolean {
        if (!com.fenyx.jtv.data.AutoUpdater.supported || !settingsManager.autoUpdateFlow.first()) return false
        val app = getApplication<Application>()
        // Android still has to ask once on this device: the usual pop-up comes first (it can be skipped), and
        // its Update button makes later updates silent.
        if (!com.fenyx.jtv.data.AutoUpdater.installerOfRecord(app)) return false
        viewModelScope.launch {
            _isDownloadingUpdate.value = true
            val download = com.fenyx.jtv.data.AppUpdateManager.downloadApk(app, info.downloadUrl) { _, _, _ -> }
            _isDownloadingUpdate.value = false
            if (settingsManager.betaUpdatesFlow.first() != beta) { checkForUpdates(manual = false); return@launch }
            download.onSuccess { com.fenyx.jtv.data.AutoUpdater.install(app, it) }
                .onFailure { _updateInfo.value = info } // fall back to the usual pop-up
        }
        return true
    }

    /** The Update button. With Automatic updates on, JTV installs it itself, so the next ones need no question. */
    private fun installUpdate(context: android.content.Context, apk: java.io.File) {
        viewModelScope.launch {
            val own = com.fenyx.jtv.data.AutoUpdater.supported && settingsManager.autoUpdateFlow.first()
            if (!own || !com.fenyx.jtv.data.AutoUpdater.installNow(context, apk)) com.fenyx.jtv.data.AppUpdateManager.installApk(context, apk)
        }
    }

    fun downloadAndInstallUpdate(context: android.content.Context) {
        val info = _updateInfo.value ?: return
        if (_isDownloadingUpdate.value) return

        // If already downloaded and exists, trigger install directly
        val existingFile = _downloadedApkFile.value
        if (existingFile != null && existingFile.exists()) {
            installUpdate(context, existingFile)
            return
        }

        viewModelScope.launch {
            _isDownloadingUpdate.value = true
            _updateError.value = null
            _updateDownloadProgress.value = 0f
            _updateDownloadedBytes.value = 0L
            _updateTotalBytes.value = info.apkSize
            _updateStatusMessage.value = str(R.string.home_update_downloading)

            val result = com.fenyx.jtv.data.AppUpdateManager.downloadApk(
                context = context,
                downloadUrl = info.downloadUrl,
                onProgress = { downloaded, total, progress ->
                    _updateDownloadedBytes.value = downloaded
                    _updateTotalBytes.value = total
                    _updateDownloadProgress.value = progress
                }
            )

            result.onSuccess { file ->
                _downloadedApkFile.value = file
                _isDownloadingUpdate.value = false
                _updateStatusMessage.value = str(R.string.home_update_downloaded)
                installUpdate(context, file)
            }.onFailure { err ->
                _isDownloadingUpdate.value = false
                _updateError.value = str(R.string.home_update_download_failed)
                _updateStatusMessage.value = str(R.string.home_update_download_failed)
            }
        }
    }

    // ── Faster first play ──
    // Resolve a channel's stream link before it's opened: the channel the user rests on in the list
    // (TV focus, after a short pause) and, at launch, the last-watched channel + first favourites.
    // Network only (no player); uses the same short-lived cache the zap prefetch uses.
    private var focusPrefetchJob: kotlinx.coroutines.Job? = null
    fun prefetchSoon(channelId: String, delayMs: Long = 300) {
        focusPrefetchJob?.cancel()
        focusPrefetchJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            kotlinx.coroutines.delay(delayMs)
            prefetchNow(channelId)
            preloadRested(channelId)
        }
    }

    /** Beyond the link: the manifest, DRM keys and first seconds, into the player that will show it. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    private suspend fun preloadRested(channelId: String) {
        val app = getApplication<android.app.Application>()
        val own = com.fenyx.jtv.data.CustomPlaylist.isCustom(channelId)
        val auth = settingsManager.authDataFlow.first() ?: if (own) null else return
        val mode = settingsManager.fastZapModeFlow.first()
        if (!com.fenyx.jtv.data.FastZap.mayPreloadNow(mode, com.fenyx.jtv.player.ZapPreloader.meteredNow(app))) return
        val config = com.fenyx.jtv.player.WarmPlayer.Config(settingsManager.tunnelingFlow.first(),
            settingsManager.hardwareDecoderFlow.first(), settingsManager.playbackBufferSecFlow.first(), mode)
        val quality = settingsManager.defaultQualityFlow.first()
        val language = settingsManager.defaultLanguageFlow.first()
        val feed = feedToPlay(channelId)
        val ownData = if (own) com.fenyx.jtv.data.CustomPlaylist.preloadData(app, feed) else null
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
            if (!com.fenyx.jtv.player.WarmPlayer.prepare(app, config, quality, language)) return@withContext
            val sd = (if (own) ownData else auth?.let { JioApiClient.peekPrefetched(feed, it) }) ?: return@withContext com.fenyx.jtv.player.WarmPlayer.dropPreload()
            com.fenyx.jtv.player.WarmPlayer.preload(app, feed, displayChannels.value.firstOrNull { it.id == channelId }?.name.orEmpty(), sd)
            kotlinx.coroutines.delay(com.fenyx.jtv.player.WarmPlayer.KEEP_MS)
            com.fenyx.jtv.player.WarmPlayer.dropPreload()
        }
    }
    private suspend fun prefetchNow(channelId: String) {
        val auth = settingsManager.authDataFlow.first() ?: return
        runCatching { JioApiClient.prefetchStreamUrl(getApplication(), feedToPlay(channelId), auth) }
    }

    /** The feed the player will open for [channelId]: the user's audio language of a multi-language channel. */
    private suspend fun feedToPlay(channelId: String): String {
        val language = settingsManager.defaultLanguageFlow.first()
        return variantsFor(channelId).firstOrNull { it.langCode == language }?.channel?.id ?: channelId
    }
    private var launchWarmDone = false
    fun warmLikelyChannels() {
        if (launchWarmDone) return
        launchWarmDone = true
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val ids = buildList {
                settingsManager.lastChannelIdFlow.first()?.let { add(it) }
                addAll(_favoriteOrder.value.take(2))
            }.distinct().take(3)
            ids.forEach { prefetchNow(it) }
        }
    }
}
