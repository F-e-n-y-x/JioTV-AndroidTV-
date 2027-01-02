package com.fenyx.jtv.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

// A corrupt settings file (power cut mid-write on a TV box) resets to defaults instead of crashing every launch.
val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "settings",
    corruptionHandler = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler { androidx.datastore.preferences.core.emptyPreferences() }
)

class SettingsManager(private val context: Context) {
    companion object {
        private val DEFAULT_LANGUAGE = stringPreferencesKey("default_language")
        private val DEFAULT_QUALITY = stringPreferencesKey("default_quality")
        private val HARDWARE_DECODER = booleanPreferencesKey("hardware_decoder")
        private val TUNNELING = booleanPreferencesKey("tunneling_enabled")
        private val PLAYBACK_BUFFER_SEC = intPreferencesKey("playback_buffer_sec")
        private val VOICE_BOOST = intPreferencesKey("voice_boost")          // 0=off,1=low,2=medium,3=high,4=max
        private val AUDIO_NORMALIZE = booleanPreferencesKey("audio_normalize")
        private val LAST_SELECTED_CATEGORY = stringPreferencesKey("last_selected_category")
        private val HOME_SOURCE = stringPreferencesKey("home_source")
        private val LAST_UPDATE_CHECK = stringPreferencesKey("last_update_check_timestamp")
        private val PLAYER_RESIZE_MODE = intPreferencesKey("player_resize_mode")
        // Channels that keep their own picture size (PictureSizes); the rest use PLAYER_RESIZE_MODE.
        private val CHANNEL_PICTURE_SIZES = stringPreferencesKey("channel_picture_sizes")
        
        // Collapse per-language duplicate channels (e.g. "Star Sports 1 Hindi/Tamil/Telugu") into one.
        // _v2: switch grouping back on once for everyone (it was easy to turn off by a stray tap).
        private val GROUP_LANGUAGE_VARIANTS = booleanPreferencesKey("group_language_variants_v2")
        // Settings → "Hide channels not in my plan", and the ids Jio answered "not in your plan" (3012) for.
        private val HIDE_NOT_IN_PLAN = booleanPreferencesKey("hide_not_in_plan")
        private val NOT_IN_PLAN_IDS = stringPreferencesKey("not_in_plan_ids")

        private val EPG_MODE = booleanPreferencesKey("epg_mode")
        // Live TV page: false = list (default), true = grid.
        private val CHANNEL_GRID = booleanPreferencesKey("channel_grid_view")
        private val HOME_LIST = booleanPreferencesKey("home_simple_list")
        // TV player channel browser: "panel" (two-pane, default) or "strip" (the old tile strip).
        private val PLAYER_BROWSER_STYLE = stringPreferencesKey("player_browser_style")
        private val EPG_URL = stringPreferencesKey("epg_url")
        // Beta-35 test builds' single own-playlist link; moved into PLAYLISTS on first read.
        private val CUSTOM_PLAYLIST_URL = stringPreferencesKey("custom_playlist_url")
        // The user's own playlists (JSON list of Playlist). In the backup without passwords.
        private val PLAYLISTS = stringPreferencesKey("playlists")
        // Set when the user explicitly toggles the built-in JiotvPlus(CNCVerse) source (on by default).
        private val CNCVERSE_ENABLED = booleanPreferencesKey("cncverse_enabled")
        // JioTV as a source: off for people who skipped setup to use only their own playlists.
        private val JIO_ENABLED = booleanPreferencesKey("jio_enabled")
        private val OTT_ENABLED = booleanPreferencesKey("ott_enabled")
        private val remoteKeysKey = stringPreferencesKey("remote_keys")
        private val pipKey = booleanPreferencesKey("pip_on_leave")
        private val FAVORITE_CHANNELS = stringPreferencesKey("favorite_channels")
        // When the favourites list last changed (wall clock ms). LAN sync: the newer list wins.
        private val FAVORITES_UPDATED_AT = longPreferencesKey("favorites_updated_at")
        
        private val AUTH_SSO_TOKEN = stringPreferencesKey("auth_sso_token")
        private val AUTH_AUTH_TOKEN = stringPreferencesKey("auth_auth_token")
        private val AUTH_REFRESH_TOKEN = stringPreferencesKey("auth_refresh_token")
        // Phone-mode sign-in number: lets JioApiClient rebuild a session Jio has ended without a new OTP.
        private val AUTH_MOBILE = stringPreferencesKey("auth_mobile")
        private val AUTH_CRMID = stringPreferencesKey("auth_crmid")
        private val AUTH_UNIQUE_ID = stringPreferencesKey("auth_unique_id")
        private val AUTH_DEVICE_ID = stringPreferencesKey("auth_device_id")
        private val AUTH_USER_ID = stringPreferencesKey("auth_user_id")

        private val AUTOPLAY_LAST_CHANNEL = booleanPreferencesKey("autoplay_last_channel")
        private val UP_IS_NEXT_CHANNEL = booleanPreferencesKey("up_is_next_channel")
        private val OPEN_ON_START = stringPreferencesKey("open_on_start")
        private val IGNORED_UPDATE = stringPreferencesKey("ignored_update_version")
        private val CATEGORY_ORDER = stringPreferencesKey("category_order")
        private val CATEGORY_HIDDEN = stringPreferencesKey("category_hidden")
        private val HIDDEN_CHANNEL_LANGUAGES = stringPreferencesKey("hidden_channel_languages")
        private val LAST_CHANNEL_ID = stringPreferencesKey("last_channel_id")
        private val LAST_CHANNEL_GROUP = stringPreferencesKey("last_channel_group")

        // Onboarding / account source. setupMode: null = not chosen yet, "phone" = OTP login,
        // "server" = pull credentials from a JTV proxy server.
        private val SETUP_MODE = stringPreferencesKey("setup_mode")
        private val SERVER_URL = stringPreferencesKey("server_url")
        private val SERVER_TOKEN = stringPreferencesKey("server_token")

        // v2 appearance: "system" | "dark" | "light". Absent = system on phone/tablet, dark on TV.
        private val THEME_MODE = stringPreferencesKey("theme_mode")
        // v2 accent colour key (see theme/Jtv.kt ACCENTS); absent = white.
        private val ACCENT = stringPreferencesKey("accent")
        // Recently watched channel ids, newest first (comma-joined, capped).
        private val RECENT_CHANNELS = stringPreferencesKey("recent_channels")
        private const val RECENT_MAX = 12
        // Settings → Mode: "simple" | "advanced"; absent = advanced.
        private val UI_MODE = stringPreferencesKey("ui_mode")
        const val UI_SIMPLE = "simple"
        const val UI_ADVANCED = "advanced"
        // Simple mode's own list/grid choice (Settings → Channel view); absent = grid.
        private val SIMPLE_GRID = booleanPreferencesKey("simple_channel_grid")
        // Settings → Channel number wait: how long typed digits wait for the next one (#48).
        private val NUMBER_WAIT_MS = intPreferencesKey("channel_number_wait_ms")
        // Settings → Fast channel switching (FastZap): auto / on / off. Not in backups: it suits a device.
        private val FAST_ZAP_MODE = stringPreferencesKey("fast_zap_mode")
        // Settings → Reload playlists: minutes between downloads of each playlist (#71).
        private val PLAYLIST_RELOAD_MIN = intPreferencesKey("playlist_reload_min")
        const val PLAYLIST_RELOAD_DEFAULT_MIN = 720
        val PLAYLIST_RELOAD_CHOICES_MIN = listOf(30, 60, 180, 360, 720)
        fun playlistReloadMin(stored: Int?): Int = stored?.takeIf { it in PLAYLIST_RELOAD_CHOICES_MIN } ?: PLAYLIST_RELOAD_DEFAULT_MIN
        const val NUMBER_WAIT_DEFAULT_MS = 3_000
        val NUMBER_WAIT_CHOICES_MS = listOf(1_500, 3_000, 5_000)

        /** The stored wait, or the default when absent or not one of the choices. */
        fun numberWaitMs(stored: Int?): Int = stored?.takeIf { it in NUMBER_WAIT_CHOICES_MS } ?: NUMBER_WAIT_DEFAULT_MS

        internal fun browserPanelFlow(store: DataStore<Preferences>): Flow<Boolean> =
            store.data.map { it[PLAYER_BROWSER_STYLE] != "strip" }.distinctUntilChanged()

        internal fun gridPickedFlow(store: DataStore<Preferences>): Flow<Boolean> =
            store.data.map { it[CHANNEL_GRID] != null }.distinctUntilChanged()

        internal fun ottEnabledFlow(store: DataStore<Preferences>): Flow<Boolean> =
            store.data.map { it[OTT_ENABLED] ?: false }.distinctUntilChanged()

        internal suspend fun setOttEnabled(store: DataStore<Preferences>, enabled: Boolean) {
            store.edit { it[OTT_ENABLED] = enabled }
        }

        // Allow-list: a new setting is backed up only once it is added here. Never sign-in, server, pairing
        // or plan data (the file sits in public Downloads), and not device-only choices (open on start).
        private val backupStrings = listOf(
            DEFAULT_LANGUAGE, DEFAULT_QUALITY, LAST_SELECTED_CATEGORY, PLAYER_BROWSER_STYLE, EPG_URL,
            CATEGORY_ORDER, CATEGORY_HIDDEN, HIDDEN_CHANNEL_LANGUAGES, THEME_MODE, ACCENT, RECENT_CHANNELS,
            LAST_CHANNEL_ID, LAST_CHANNEL_GROUP, remoteKeysKey, UI_MODE, CHANNEL_PICTURE_SIZES,
        )
        private val backupBooleans = listOf(
            HARDWARE_DECODER, TUNNELING, AUDIO_NORMALIZE, GROUP_LANGUAGE_VARIANTS, HIDE_NOT_IN_PLAN, EPG_MODE,
            CHANNEL_GRID, HOME_LIST, SIMPLE_GRID, AUTOPLAY_LAST_CHANNEL, UP_IS_NEXT_CHANNEL, pipKey, OTT_ENABLED,
        )
        private val backupInts = listOf(PLAYBACK_BUFFER_SEC, VOICE_BOOST, PLAYER_RESIZE_MODE, NUMBER_WAIT_MS, PLAYLIST_RELOAD_MIN)

        internal fun exportBooleanSettings(p: Preferences): Map<String, Boolean> = buildMap {
            backupBooleans.forEach { k -> p[k]?.let { put(k.name, it) } }
        }

        internal fun importBooleanSettings(
            p: androidx.datastore.preferences.core.MutablePreferences,
            values: Map<String, Any?>,
        ): Int {
            var n = 0
            backupBooleans.forEach { k -> (values[k.name] as? Boolean)?.let { p[k] = it; n++ } }
            return n
        }

        internal suspend fun exportSettings(store: DataStore<Preferences>): org.json.JSONObject {
            val p = store.data.first()
            return org.json.JSONObject().apply {
                backupStrings.forEach { k -> p[k]?.let { put(k.name, it) } }
                exportBooleanSettings(p).forEach { (k, v) -> put(k, v) }
                backupInts.forEach { k -> p[k]?.let { put(k.name, it) } }
                // Without passwords: the backup file sits in Downloads in plain text.
                Playlist.listFromJson(p[PLAYLISTS]).takeIf { it.isNotEmpty() }?.let { put(PLAYLISTS.name, Playlist.listToJson(it, withPasswords = false)) }
            }
        }

        internal suspend fun importSettings(store: DataStore<Preferences>, json: org.json.JSONObject): Int {
            var n = 0
            store.edit { p ->
                backupStrings.forEach { k -> (json.opt(k.name) as? String)?.let { p[k] = it; n++ } }
                n += importBooleanSettings(p, backupBooleans.associate { it.name to json.opt(it.name) })
                backupInts.forEach { k -> (json.opt(k.name) as? Int)?.let { p[k] = it; n++ } }
                (json.opt(PLAYLISTS.name) as? org.json.JSONArray)?.let { a ->
                    val merged = mergeRestoredPlaylists(Playlist.listFromJson(p[PLAYLISTS]), Playlist.listFromJson(a.toString()))
                    p[PLAYLISTS] = Playlist.listToJson(merged.map(Playlist::normalized)).toString(); n++
                }
            }
            return n
        }
    }

    val uiModeFlow: Flow<String?> = context.dataStore.data.map { it[UI_MODE] }.distinctUntilChanged()

    val simpleGridFlow: Flow<Boolean> = context.dataStore.data.map { it[SIMPLE_GRID] ?: true }.distinctUntilChanged()

    suspend fun setSimpleGrid(grid: Boolean) {
        context.dataStore.edit { it[SIMPLE_GRID] = grid }
    }

    suspend fun setUiMode(mode: String) {
        context.dataStore.edit { it[UI_MODE] = mode }
    }

    val recentChannelsFlow: Flow<List<String>> = context.dataStore.data.map { p ->
        p[RECENT_CHANNELS]?.split(',')?.filter { it.isNotBlank() } ?: emptyList()
    }.distinctUntilChanged()

    val accentFlow: Flow<String?> = context.dataStore.data.map { it[ACCENT] }.distinctUntilChanged()

    suspend fun setAccent(key: String) {
        context.dataStore.edit { it[ACCENT] = key }
    }

    val themeModeFlow: Flow<String?> = context.dataStore.data.map { it[THEME_MODE] }.distinctUntilChanged()

    suspend fun setThemeMode(mode: String) {
        context.dataStore.edit { it[THEME_MODE] = mode }
    }

    val setupModeFlow: Flow<String?> = context.dataStore.data.map { it[SETUP_MODE] }.distinctUntilChanged()
    val serverUrlFlow: Flow<String> = context.dataStore.data.map { it[SERVER_URL] ?: "" }.distinctUntilChanged()
    val serverTokenFlow: Flow<String> = context.dataStore.data.map { it[SERVER_TOKEN] ?: "" }.distinctUntilChanged()

    suspend fun setSetupMode(mode: String?) {
        context.dataStore.edit { prefs ->
            if (mode == null) prefs.remove(SETUP_MODE) else prefs[SETUP_MODE] = mode
        }
    }

    suspend fun setServerConfig(url: String, token: String) {
        context.dataStore.edit { prefs ->
            prefs[SERVER_URL] = url
            prefs[SERVER_TOKEN] = token
        }
    }

    val defaultLanguageFlow: Flow<String> = context.dataStore.data.map { preferences ->
        preferences[DEFAULT_LANGUAGE] ?: "hi"
    }.distinctUntilChanged()

    val defaultQualityFlow: Flow<String> = context.dataStore.data.map { preferences ->
        preferences[DEFAULT_QUALITY] ?: "auto"
    }.distinctUntilChanged()

    val hardwareDecoderFlow: Flow<Boolean> = context.dataStore.data.map { preferences ->
        preferences[HARDWARE_DECODER] ?: true
    }.distinctUntilChanged()

    // Off by default: tunneling causes random black screens on many Amlogic/MediaTek TVs.
    val tunnelingFlow: Flow<Boolean> = context.dataStore.data.map { preferences ->
        preferences[TUNNELING] ?: false
    }.distinctUntilChanged()

    // Max playback buffer in seconds. Higher = smoother (rides out network/CDN jitter) at the cost of
    // more RAM and slightly higher channel-zap time. Default 60s.
    val playbackBufferSecFlow: Flow<Int> = context.dataStore.data.map { preferences ->
        preferences[PLAYBACK_BUFFER_SEC] ?: 60
    }.distinctUntilChanged()

    // Audio enhancement (applied via AudioEffects on the player session). Defaults to 2 (Medium) so
    // dialogue is clearer out of the box; users who explicitly set a level (incl. 0/Off) keep theirs.
    val voiceBoostFlow: Flow<Int> = context.dataStore.data.map { preferences ->
        preferences[VOICE_BOOST] ?: 2
    }.distinctUntilChanged()
    val audioNormalizeFlow: Flow<Boolean> = context.dataStore.data.map { preferences ->
        preferences[AUDIO_NORMALIZE] ?: false
    }.distinctUntilChanged()

    /** The source picked on Home: "" = JioTV, else a playlist's id; null = never picked. */
    val homeSourceFlow: Flow<String?> = context.dataStore.data.map { it[HOME_SOURCE] }.distinctUntilChanged()

    suspend fun setHomeSource(source: String) { context.dataStore.edit { it[HOME_SOURCE] = source } }

    val lastSelectedCategoryFlow: Flow<String?> = context.dataStore.data.map { preferences ->
        preferences[LAST_SELECTED_CATEGORY]
    }.distinctUntilChanged()

    val lastUpdateCheckFlow: Flow<Long> = context.dataStore.data.map { preferences ->
        preferences[LAST_UPDATE_CHECK]?.toLongOrNull() ?: 0L
    }.distinctUntilChanged()

    val playerResizeModeFlow: Flow<Int> = context.dataStore.data.map { preferences ->
        preferences[PLAYER_RESIZE_MODE] ?: 0 // Default: RESIZE_MODE_FIT
    }.distinctUntilChanged()

    val pictureSizesFlow: Flow<PictureSizes> = context.dataStore.data.map { it[PLAYER_RESIZE_MODE] to it[CHANNEL_PICTURE_SIZES] }
        .distinctUntilChanged().map { (usual, own) -> PictureSizes.decode(usual, own) }

    suspend fun updatePictureSizes(change: (PictureSizes) -> PictureSizes) {
        context.dataStore.edit { p ->
            val old = PictureSizes.decode(p[PLAYER_RESIZE_MODE], p[CHANNEL_PICTURE_SIZES])
            val new = change(old)
            if (new.usual != old.usual) p[PLAYER_RESIZE_MODE] = new.usual
            if (new.own.isEmpty()) p.remove(CHANNEL_PICTURE_SIZES) else p[CHANNEL_PICTURE_SIZES] = new.encodeOwn()
        }
    }

    // On by default: most users want one tile per channel and pick language in the player.
    val groupLanguageVariantsFlow: Flow<Boolean> = context.dataStore.data.map { preferences ->
        preferences[GROUP_LANGUAGE_VARIANTS] ?: true
    }.distinctUntilChanged()

    // On unless switched off: home and the player show each show's picture, which comes with the guide.
    val epgModeFlow: Flow<Boolean> = context.dataStore.data.map { preferences ->
        preferences[EPG_MODE] ?: true
    }.distinctUntilChanged()

    val channelGridFlow: Flow<Boolean> = context.dataStore.data.map { preferences ->
        preferences[CHANNEL_GRID] ?: false
    }.distinctUntilChanged()

    /** False until List or Grid was picked: a wide touch screen then shows pictures, a phone its list. */
    val channelGridPickedFlow: Flow<Boolean> = gridPickedFlow(context.dataStore)

    /** TV: Live TV as a plain list instead of pictures (#82). */
    val homeListFlow: Flow<Boolean> = context.dataStore.data.map { it[HOME_LIST] ?: false }.distinctUntilChanged()

    suspend fun setHomeList(list: Boolean) {
        context.dataStore.edit { it[HOME_LIST] = list }
    }

    /** TV player, Left: the list at the side unless the picture strip was picked. */
    val playerBrowserPanelFlow: Flow<Boolean> = browserPanelFlow(context.dataStore)

    suspend fun setPlayerBrowserPanel(panel: Boolean) {
        context.dataStore.edit { preferences -> preferences[PLAYER_BROWSER_STYLE] = if (panel) "panel" else "strip" }
    }

    val epgUrlFlow: Flow<String> = context.dataStore.data.map { preferences ->
        preferences[EPG_URL] ?: "https://avkb.short.gy/epg.xml.gz"
    }.distinctUntilChanged()

    val cncVerseEnabledFlow: Flow<Boolean> = context.dataStore.data.map { p ->
        p[CNCVERSE_ENABLED] ?: true
    }.distinctUntilChanged()

    suspend fun setCncVerseEnabled(enabled: Boolean) {
        context.dataStore.edit { s ->
            s[CNCVERSE_ENABLED] = enabled
        }
    }

    val playlistsFlow: Flow<List<Playlist>> = context.dataStore.data.map { p ->
        Playlist.listFromJson(p[PLAYLISTS]).ifEmpty {
            // Shown until the next write; [setPlaylists] then stores it for good.
            p[CUSTOM_PLAYLIST_URL]?.takeIf { it.isNotBlank() }?.let { listOf(Playlist(id = "p1", name = "My playlist", url = it, ids = 1).normalized()) }.orEmpty()
        }
    }.distinctUntilChanged()

    suspend fun setPlaylists(list: List<Playlist>) {
        context.dataStore.edit {
            it[PLAYLISTS] = Playlist.listToJson(list.map(Playlist::normalized)).toString()
            it.remove(CUSTOM_PLAYLIST_URL)
        }
    }

    /**
     * Removes [p] and, in the same write, its channels from favourites, recents and the last channel:
     * its number block goes to the next playlist added, so its old ids would otherwise point there.
     */
    suspend fun removePlaylist(p: Playlist) {
        context.dataStore.edit { s ->
            val rest = Playlist.listFromJson(s[PLAYLISTS]).ifEmpty {
                s[CUSTOM_PLAYLIST_URL]?.takeIf { it.isNotBlank() }?.let { listOf(Playlist(id = "p1", name = "My playlist", url = it, ids = 1).normalized()) }.orEmpty()
            }.filterNot { it.id == p.id }
            s[PLAYLISTS] = Playlist.listToJson(rest).toString()
            s.remove(CUSTOM_PLAYLIST_URL)
            val favs = parseFavorites(s[FAVORITE_CHANNELS])
            val keptFavs = withoutPlaylist(favs, p)
            if (keptFavs.size != favs.size) {
                s[FAVORITE_CHANNELS] = keptFavs.joinToString(",")
                s[FAVORITES_UPDATED_AT] = System.currentTimeMillis()
            }
            s[RECENT_CHANNELS]?.let { r -> s[RECENT_CHANNELS] = withoutPlaylist(r.split(',').filter { it.isNotBlank() }, p).joinToString(",") }
            if (s[LAST_CHANNEL_ID]?.let(p::ownsChannelId) == true) s.remove(LAST_CHANNEL_ID)
        }
    }

    /**
     * Playlist [playlistId] moved from the old 50000-99999 numbering: its favourites, recents and last
     * channel follow ([moved] = old id -> new id) and it is marked as moved, in one write. Runs once: a
     * playlist already moved (or removed) is left alone. Not stamped as a favourites change (LAN sync):
     * the user changed nothing.
     */
    suspend fun migratePlaylistIds(playlistId: String, moved: Map<String, String>) {
        context.dataStore.edit { s ->
            val list = Playlist.listFromJson(s[PLAYLISTS]).ifEmpty {
                s[CUSTOM_PLAYLIST_URL]?.takeIf { it.isNotBlank() }?.let { listOf(Playlist(id = "p1", name = "My playlist", url = it, ids = 1).normalized()) }.orEmpty()
            }
            if (list.none { it.id == playlistId && it.ids < Playlist.IDS_CURRENT }) return@edit
            s[FAVORITE_CHANNELS]?.let { f -> s[FAVORITE_CHANNELS] = migrateIds(parseFavorites(f), moved).joinToString(",") }
            s[RECENT_CHANNELS]?.let { r -> s[RECENT_CHANNELS] = migrateIds(r.split(',').filter { it.isNotBlank() }, moved).joinToString(",") }
            s[LAST_CHANNEL_ID]?.let { id -> moved[id]?.let { s[LAST_CHANNEL_ID] = it } }
            s[PLAYLISTS] = Playlist.listToJson(list.map { if (it.id == playlistId) it.copy(ids = Playlist.IDS_CURRENT) else it }).toString()
            s.remove(CUSTOM_PLAYLIST_URL)
        }
    }

    /** Null until loaded (the sign-in gate waits for it); true unless the user turned JioTV off. */
    val jioEnabledFlow: Flow<Boolean> = context.dataStore.data.map { it[JIO_ENABLED] ?: true }.distinctUntilChanged()

    suspend fun setJioEnabled(on: Boolean) {
        context.dataStore.edit { it[JIO_ENABLED] = on }
    }

    val ottEnabledFlow: Flow<Boolean> = ottEnabledFlow(context.dataStore)

    suspend fun setOttEnabled(enabled: Boolean) {
        setOttEnabled(context.dataStore, enabled)
    }

    val autoplayLastChannelFlow: Flow<Boolean> = context.dataStore.data.map { preferences ->
        preferences[AUTOPLAY_LAST_CHANNEL] ?: false
    }.distinctUntilChanged()

    /** In the player, Up goes to the next channel number (1 → 2 → 3), like CH+ (issue #5). */
    val upIsNextChannelFlow: Flow<Boolean> = context.dataStore.data.map { preferences ->
        preferences[UP_IS_NEXT_CHANNEL] ?: true
    }.distinctUntilChanged()

    /** Settings → Categories: order and hidden ones, stored as newline-separated keys. */
    val categoryPrefsFlow: Flow<CategoryPrefs> = context.dataStore.data.map { p ->
        CategoryPrefs(
            order = p[CATEGORY_ORDER]?.split('\n')?.filter { it.isNotEmpty() }.orEmpty(),
            hidden = p[CATEGORY_HIDDEN]?.split('\n')?.filter { it.isNotEmpty() }?.toSet().orEmpty(),
        )
    }.distinctUntilChanged()

    suspend fun setCategoryPrefs(prefs: CategoryPrefs) {
        context.dataStore.edit {
            it[CATEGORY_ORDER] = prefs.order.joinToString("\n")
            it[CATEGORY_HIDDEN] = prefs.hidden.joinToString("\n")
        }
    }

    /** The update version the user chose to ignore: no automatic popup for it (Settings still offers it). */
    val ignoredUpdateFlow: Flow<String?> = context.dataStore.data.map { it[IGNORED_UPDATE] }

    suspend fun setIgnoredUpdate(version: String) {
        context.dataStore.edit { it[IGNORED_UPDATE] = version }
    }

    /** Open JTV when the TV turns on: AutoStart.OFF / BOOT / WAKE. */
    val openOnStartFlow: Flow<String> = context.dataStore.data.map { it[OPEN_ON_START] ?: com.fenyx.jtv.AutoStart.OFF }

    suspend fun setOpenOnStart(mode: String) {
        context.dataStore.edit { it[OPEN_ON_START] = mode }
    }

    /** Typing a channel number (Home and player): wait this long for another digit; OK tunes at once. */
    val numberWaitMsFlow: Flow<Int> = context.dataStore.data.map { numberWaitMs(it[NUMBER_WAIT_MS]) }.distinctUntilChanged()

    /** How often own playlists are downloaded again, in minutes (also while the app stays open). */
    val playlistReloadMinFlow: Flow<Int> = context.dataStore.data.map { playlistReloadMin(it[PLAYLIST_RELOAD_MIN]) }.distinctUntilChanged()

    suspend fun setPlaylistReloadMin(min: Int) {
        context.dataStore.edit { it[PLAYLIST_RELOAD_MIN] = playlistReloadMin(min) }
    }

    suspend fun setNumberWaitMs(ms: Int) {
        context.dataStore.edit { it[NUMBER_WAIT_MS] = numberWaitMs(ms) }
    }

    /** Settings → Fast channel switching: [FastZap.MODE_AUTO] (default), [FastZap.MODE_ON] or [FastZap.MODE_OFF]. */
    val fastZapModeFlow: Flow<String> = context.dataStore.data.map { FastZap.mode(it[FAST_ZAP_MODE]) }.distinctUntilChanged()

    suspend fun setFastZapMode(mode: String) {
        context.dataStore.edit { it[FAST_ZAP_MODE] = FastZap.mode(mode) }
    }

    suspend fun setUpIsNextChannel(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[UP_IS_NEXT_CHANNEL] = enabled
        }
    }

    val lastChannelIdFlow: Flow<String?> = context.dataStore.data.map { preferences ->
        preferences[LAST_CHANNEL_ID]
    }.distinctUntilChanged()

    val lastChannelGroupFlow: Flow<String?> = context.dataStore.data.map { preferences ->
        preferences[LAST_CHANNEL_GROUP]
    }.distinctUntilChanged()

    /** Languages hidden by the user in Settings → Channels → Channel Languages. */
    val hiddenLanguagesFlow: Flow<Set<String>> = context.dataStore.data.map { preferences ->
        preferences[HIDDEN_CHANNEL_LANGUAGES]?.split('\n')?.filter { it.isNotBlank() }?.toSet().orEmpty()
    }.distinctUntilChanged()

    suspend fun setHiddenLanguages(languages: Set<String>) {
        context.dataStore.edit { preferences ->
            preferences[HIDDEN_CHANNEL_LANGUAGES] = languages.joinToString("\n")
        }
    }

    /**
     * Favorites in the user's chosen order. The same comma-joined key has always been written in
     * insertion order, so existing installs keep their favorites (oldest first) with no migration.
     */
    val favoriteOrderFlow: Flow<List<String>> = context.dataStore.data.map { preferences ->
        parseFavorites(preferences[FAVORITE_CHANNELS])
    }

    val favoriteChannelsFlow: Flow<Set<String>> = favoriteOrderFlow.map { it.toSet() }

    /** Favourites plus when they last changed, for LAN sync. */
    val favoritesSnapshotFlow: Flow<com.fenyx.jtv.sync.FavoritesSnapshot> = context.dataStore.data.map { p ->
        com.fenyx.jtv.sync.FavoritesSnapshot(parseFavorites(p[FAVORITE_CHANNELS]), p[FAVORITES_UPDATED_AT] ?: 0L)
    }

    /**
     * Applies favourites that came from another device, keeping their timestamp, but only when they are
     * newer than ours (checked inside the same transaction). Returns true when they were applied.
     */
    suspend fun applySyncedFavorites(ids: List<String>, updatedAt: Long): Boolean {
        var applied = false
        context.dataStore.edit { p ->
            if (updatedAt > (p[FAVORITES_UPDATED_AT] ?: 0L)) {
                p[FAVORITE_CHANNELS] = ids.filter { it.isNotBlank() }.distinct().joinToString(",")
                p[FAVORITES_UPDATED_AT] = updatedAt
                applied = true
            }
        }
        return applied
    }

    private fun stampFavorites(p: androidx.datastore.preferences.core.MutablePreferences) {
        p[FAVORITES_UPDATED_AT] = com.fenyx.jtv.sync.FavoritesSync.nextStamp(p[FAVORITES_UPDATED_AT] ?: 0L, System.currentTimeMillis())
    }

    val authDataFlow: Flow<JioApiClient.AuthData?> = context.dataStore.data.map { preferences ->
        val ssoToken = preferences[AUTH_SSO_TOKEN]
        if (ssoToken.isNullOrEmpty()) {
            null
        } else {
            JioApiClient.AuthData(
                ssoToken = ssoToken,
                authToken = preferences[AUTH_AUTH_TOKEN] ?: "",
                crmid = preferences[AUTH_CRMID] ?: "",
                uniqueId = preferences[AUTH_UNIQUE_ID] ?: "",
                deviceId = preferences[AUTH_DEVICE_ID] ?: "",
                userId = preferences[AUTH_USER_ID] ?: "",
                refreshToken = preferences[AUTH_REFRESH_TOKEN] ?: ""
            )
        }
    }

    suspend fun setDefaultLanguage(language: String) {
        context.dataStore.edit { preferences ->
            preferences[DEFAULT_LANGUAGE] = language
        }
    }

    suspend fun setDefaultQuality(quality: String) {
        context.dataStore.edit { preferences ->
            preferences[DEFAULT_QUALITY] = quality
        }
    }

    suspend fun setHardwareDecoder(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[HARDWARE_DECODER] = enabled
        }
    }

    suspend fun setTunneling(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[TUNNELING] = enabled
        }
    }

    suspend fun setPlaybackBufferSec(seconds: Int) {
        context.dataStore.edit { preferences ->
            preferences[PLAYBACK_BUFFER_SEC] = seconds
        }
    }

    suspend fun setVoiceBoost(level: Int) {
        context.dataStore.edit { preferences -> preferences[VOICE_BOOST] = level }
    }

    suspend fun setAudioNormalize(enabled: Boolean) {
        context.dataStore.edit { preferences -> preferences[AUDIO_NORMALIZE] = enabled }
    }

    suspend fun setLastSelectedCategory(category: String) {
        context.dataStore.edit { preferences ->
            preferences[LAST_SELECTED_CATEGORY] = category
        }
    }

    suspend fun setLastUpdateCheck(timestamp: Long) {
        context.dataStore.edit { preferences ->
            preferences[LAST_UPDATE_CHECK] = timestamp.toString()
        }
    }

    suspend fun setPlayerResizeMode(mode: Int) {
        context.dataStore.edit { preferences ->
            preferences[PLAYER_RESIZE_MODE] = mode
        }
    }

    suspend fun setGroupLanguageVariants(enabled: Boolean) {
        context.dataStore.edit { preferences -> preferences[GROUP_LANGUAGE_VARIANTS] = enabled }
    }

    val hideNotInPlanFlow: Flow<Boolean> = context.dataStore.data.map { it[HIDE_NOT_IN_PLAN] ?: false }.distinctUntilChanged()

    /** Turning it off also forgets the learned ids, so channels a plan upgrade added come back. */
    suspend fun setHideNotInPlan(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[HIDE_NOT_IN_PLAN] = enabled
            if (!enabled) preferences.remove(NOT_IN_PLAN_IDS)
        }
    }

    val notInPlanIdsFlow: Flow<Set<String>> = context.dataStore.data.map { preferences ->
        preferences[NOT_IN_PLAN_IDS]?.split('\n')?.filter { it.isNotBlank() }?.toSet().orEmpty()
    }.distinctUntilChanged()

    suspend fun addNotInPlanChannel(id: String) {
        context.dataStore.edit { preferences ->
            val ids = preferences[NOT_IN_PLAN_IDS]?.split('\n')?.filter { it.isNotBlank() }.orEmpty()
            if (id !in ids) preferences[NOT_IN_PLAN_IDS] = (ids + id).joinToString("\n")
        }
    }

    suspend fun setEpgMode(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[EPG_MODE] = enabled
        }
    }

    suspend fun setChannelGrid(grid: Boolean) {
        context.dataStore.edit { preferences -> preferences[CHANNEL_GRID] = grid }
    }

    suspend fun setEpgUrl(url: String) {
        context.dataStore.edit { preferences ->
            preferences[EPG_URL] = url
        }
    }

    suspend fun setAutoplayLastChannel(enabled: Boolean) {
        context.dataStore.edit { preferences ->
            preferences[AUTOPLAY_LAST_CHANNEL] = enabled
        }
    }

    suspend fun setLastChannelId(id: String) {
        context.dataStore.edit { preferences ->
            preferences[LAST_CHANNEL_ID] = id
            // Same write also maintains "Recently watched" (move to front, de-duplicated, capped).
            val old = preferences[RECENT_CHANNELS]?.split(',')?.filter { it.isNotBlank() } ?: emptyList()
            preferences[RECENT_CHANNELS] = (listOf(id) + old.filter { it != id }).take(RECENT_MAX).joinToString(",")
        }
    }

    suspend fun setLastChannelGroup(group: String?) {
        context.dataStore.edit { preferences ->
            if (group != null) {
                preferences[LAST_CHANNEL_GROUP] = group
            } else {
                preferences.remove(LAST_CHANNEL_GROUP)
            }
        }
    }

    /** Adds the channel to the END of the favorites order, or removes it. */
    suspend fun toggleFavoriteChannel(channelId: String) {
        context.dataStore.edit { preferences ->
            val list = parseFavorites(preferences[FAVORITE_CHANNELS]).toMutableList()
            if (!list.remove(channelId)) list.add(channelId)
            preferences[FAVORITE_CHANNELS] = list.joinToString(",")
            stampFavorites(preferences)
        }
    }

    /** Replaces the whole favorites order (used by the reorder / sort-by-category actions). */
    suspend fun setFavoriteOrder(ids: List<String>) {
        context.dataStore.edit { preferences ->
            val joined = ids.filter { it.isNotBlank() }.distinct().joinToString(",")
            if (joined != preferences[FAVORITE_CHANNELS].orEmpty()) {
                preferences[FAVORITE_CHANNELS] = joined
                stampFavorites(preferences)
            }
        }
    }

    private fun parseFavorites(serialized: String?): List<String> =
        if (serialized.isNullOrEmpty()) emptyList()
        else serialized.split(",").filter { it.isNotBlank() }.distinct()

    suspend fun saveAuthData(authData: JioApiClient.AuthData) {
        context.dataStore.edit { preferences ->
            preferences[AUTH_SSO_TOKEN] = authData.ssoToken
            preferences[AUTH_AUTH_TOKEN] = authData.authToken
            preferences[AUTH_REFRESH_TOKEN] = authData.refreshToken
            preferences[AUTH_CRMID] = authData.crmid
            preferences[AUTH_UNIQUE_ID] = authData.uniqueId
            preferences[AUTH_DEVICE_ID] = authData.deviceId
            preferences[AUTH_USER_ID] = authData.userId
        }
    }

    val authMobileFlow: Flow<String> = context.dataStore.data.map { it[AUTH_MOBILE] ?: "" }

    suspend fun setAuthMobile(mobile: String) {
        context.dataStore.edit { it[AUTH_MOBILE] = mobile }
    }

    suspend fun clearAuthData() {
        OttRepository.clearAccountCache(context)
        context.dataStore.edit { preferences ->
            preferences.remove(AUTH_MOBILE)
            OttLogins.clear(preferences)
            preferences.remove(AUTH_SSO_TOKEN)
            preferences.remove(AUTH_AUTH_TOKEN)
            preferences.remove(AUTH_REFRESH_TOKEN)
            preferences.remove(AUTH_CRMID)
            preferences.remove(AUTH_UNIQUE_ID)
            preferences.remove(AUTH_DEVICE_ID)
            preferences.remove(AUTH_USER_ID)
        }
    }

    // ── Remote buttons (INTERACTION.md §6) and picture-in-picture ──
    /** Settings → Automatic updates (#80). On by default; not in backups (it suits a device). */
    private val autoUpdateKey = booleanPreferencesKey("auto_update")
    val autoUpdateFlow: Flow<Boolean> = context.dataStore.data.map { it[autoUpdateKey] ?: true }.distinctUntilChanged()
    suspend fun setAutoUpdate(enabled: Boolean) {
        context.dataStore.edit { it[autoUpdateKey] = enabled }
    }

    /** Settings → Stable or beta: whether updates may be betas. Not in backups either. */
    private val betaUpdatesKey = booleanPreferencesKey("beta_updates")
    val betaUpdatesFlow: Flow<Boolean> = context.dataStore.data
        .map { it[betaUpdatesKey] ?: AppUpdateManager.betaByDefault(AppUpdateManager.getCurrentVersionName(context)) }.distinctUntilChanged()
    suspend fun setBetaUpdates(beta: Boolean) {
        context.dataStore.edit { it[betaUpdatesKey] = beta }
    }

    /** The custom remote-button map; absent (or unreadable) = the Standard profile = today's keys. */
    val remoteKeyMapFlow: Flow<RemoteKeyMap> = context.dataStore.data.map { p ->
        RemoteKeyMap.fromJson(p[remoteKeysKey]) ?: RemoteKeys.Default
    }.distinctUntilChanged()

    suspend fun setRemoteKeyMap(map: RemoteKeyMap) {
        context.dataStore.edit { it[remoteKeysKey] = map.toJson() }
    }

    /** Reset to default: the stored map is removed, so the built-in Standard profile applies. */
    suspend fun resetRemoteKeyMap() {
        context.dataStore.edit { it.remove(remoteKeysKey) }
    }

    /** Phone/tablet: go into picture-in-picture when leaving the app while a channel plays. On by default. */
    val pipOnLeaveFlow: Flow<Boolean> = context.dataStore.data.map { it[pipKey] ?: true }.distinctUntilChanged()

    suspend fun setPipOnLeave(enabled: Boolean) {
        context.dataStore.edit { it[pipKey] = enabled }
    }

    // ── Settings backup ──

    /** The settings the user changed (absent = default, so it isn't written), as plain JSON values. */
    suspend fun exportSettings(): org.json.JSONObject = exportSettings(context.dataStore)

    /** Applies a backup's settings; a value of the wrong type (an edited file) is skipped. Returns how many. */
    suspend fun importSettings(json: org.json.JSONObject): Int = importSettings(context.dataStore, json)
}
