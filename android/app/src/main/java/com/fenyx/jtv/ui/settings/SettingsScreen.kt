package com.fenyx.jtv.ui.settings

import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import com.fenyx.jtv.ui.stage.focusFor
import com.fenyx.jtv.i18n.AppLocale
import com.fenyx.jtv.R
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import android.annotation.SuppressLint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import com.fenyx.jtv.ui.stage.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.fenyx.jtv.data.AppUpdateManager
import com.fenyx.jtv.data.EpgSyncStatus
import com.fenyx.jtv.data.SettingsManager
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.components.JtvButton
import com.fenyx.jtv.ui.components.JtvProgress
import com.fenyx.jtv.ui.components.textStyle
import com.fenyx.jtv.ui.main.MainViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Which second-level picker / dialog is open. */
private enum class Sheet { None, Theme, DeviceType, AppLanguage, Accent, ChannelView, HomeStyle, BrowserStyle, StartWith, OpenOnStart, AutoStartPermission, AutoStartNoScreen, Quality, Language, PictureSize, Buffer, FastZap, BetaUpdates, NumberWait, EpgUrl, PlaylistReload, PlaylistAdd, PlaylistWeb, Update, ConfirmSignOut, ConfirmChangeMethod }

/**
 * Settings, v2 "Everyday": a plain two-level list. Section labels, then rows of *label + current
 * value*; choosing a row opens a short list of choices (second level). Destructive actions ask first.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun SettingsScreen(modifier: Modifier = Modifier, mainViewModel: MainViewModel, onBack: (() -> Unit)? = null, onTab: ((com.fenyx.jtv.ui.main.PhoneTab) -> Unit)? = null) {
    val context = LocalContext.current
    val settingsManager = remember { SettingsManager(context) }
    val scope = rememberCoroutineScope()
    val c = Jtv.colors
    val isTv = Jtv.isTv
    val form = Jtv.form

    val language by settingsManager.defaultLanguageFlow.collectAsState(initial = "hi")
    val quality by settingsManager.defaultQualityFlow.collectAsState(initial = "auto")
    val hwDecoder by settingsManager.hardwareDecoderFlow.collectAsState(initial = true)
    val tunneling by settingsManager.tunnelingFlow.collectAsState(initial = false)
    val playbackBufferSec by settingsManager.playbackBufferSecFlow.collectAsState(initial = 60)
    val playlistReloadMin by settingsManager.playlistReloadMinFlow.collectAsState(initial = com.fenyx.jtv.data.SettingsManager.PLAYLIST_RELOAD_DEFAULT_MIN)
    val numberWaitMs by settingsManager.numberWaitMsFlow.collectAsState(initial = com.fenyx.jtv.data.SettingsManager.NUMBER_WAIT_DEFAULT_MS)
    val fastZapMode by settingsManager.fastZapModeFlow.collectAsState(initial = com.fenyx.jtv.data.FastZap.MODE_AUTO)
    val playerResizeMode by settingsManager.playerResizeModeFlow.collectAsState(initial = 0)
    val epgMode by settingsManager.epgModeFlow.collectAsState(initial = false)
    val epgUrl by settingsManager.epgUrlFlow.collectAsState(initial = "https://avkb.short.gy/epg.xml.gz")
    val epgSyncStatus by mainViewModel.epgSyncStatus.collectAsState()
    // Playlists: JioTV as a switchable source + the user's own playlists.
    val playlists by settingsManager.playlistsFlow.collectAsState(initial = emptyList())
    val jioEnabled by settingsManager.jioEnabledFlow.collectAsState(initial = true)
    val ottEnabled by settingsManager.ottEnabledFlow.collectAsState(initial = false)
    val cncVerseEnabled by settingsManager.cncVerseEnabledFlow.collectAsState(initial = true)
    val ottWatching by com.fenyx.jtv.data.OttHistory.entries.collectAsState()
    // What the plan opened, as the OTT page last found it.
    val ottLogins by remember { com.fenyx.jtv.data.OttLogins.flow(context) }.collectAsState(initial = com.fenyx.jtv.data.OttLogins.State())
    val ottServices by androidx.compose.runtime.produceState(emptyList<String>(), ottEnabled, jioEnabled, ottLogins) {
        value = if (ottEnabled && jioEnabled) com.fenyx.jtv.data.OttLogins.merge(com.fenyx.jtv.data.OttRepository.peekCachedProviders(context)?.data.orEmpty().filter { it.isBrowsable }, ottLogins.logins).map { it.name } else emptyList()
    }
    val signedIn = settingsManager.authDataFlow.collectAsState(initial = null).value != null
    val playlistCounts by com.fenyx.jtv.data.CustomPlaylist.counts.collectAsState()
    val playlistGuides by com.fenyx.jtv.data.CustomPlaylist.guides.collectAsState()
    val playlistsLoading by mainViewModel.playlistsLoading.collectAsState()
    var playlistPage by rememberSaveable { mutableStateOf<String?>(null) } // the id of the playlist whose page is open
    fun savePlaylist(p: com.fenyx.jtv.data.Playlist) = scope.launch {
        val list = settingsManager.playlistsFlow.first()
        settingsManager.setPlaylists(if (list.any { it.id == p.id }) list.map { if (it.id == p.id) p else it } else list + p)
    }
    val autoplayLastChannel by settingsManager.autoplayLastChannelFlow.collectAsState(initial = false)
    val openOnStart by settingsManager.openOnStartFlow.collectAsState(initial = com.fenyx.jtv.AutoStart.OFF)
    // Re-checked on every return to the app, so it updates after "Display over other apps".
    var canAutoOpen by remember { mutableStateOf(true) }
    androidx.lifecycle.compose.LifecycleResumeEffect(Unit) {
        canAutoOpen = com.fenyx.jtv.AutoStart.allowed(context)
        onPauseOrDispose { }
    }
    val advancedGrid by settingsManager.channelGridFlow.collectAsState(initial = false)
    val simpleGrid by settingsManager.simpleGridFlow.collectAsState(initial = true)
    val browserPanel by settingsManager.playerBrowserPanelFlow.collectAsState(initial = true)
    val groupLanguageVariants by settingsManager.groupLanguageVariantsFlow.collectAsState(initial = true)
    val hideNotInPlan by settingsManager.hideNotInPlanFlow.collectAsState(initial = false)
    val setupMode by settingsManager.setupModeFlow.collectAsState(initial = null)
    val authMobile by settingsManager.authMobileFlow.collectAsState(initial = "")
    val serverUrl by settingsManager.serverUrlFlow.collectAsState(initial = "")
    val themeMode by settingsManager.themeModeFlow.collectAsState(initial = null)
    val simple = settingsManager.uiModeFlow.collectAsState(initial = null).value == SettingsManager.UI_SIMPLE
    // Each mode keeps its own list/grid choice (Advanced also has the switch on the home screen).
    val homeList by settingsManager.homeListFlow.collectAsState(initial = false)
    val gridPicked by settingsManager.channelGridPickedFlow.collectAsState(initial = true)
    val channelGrid = com.fenyx.jtv.ui.main.showsGrid(false, com.fenyx.jtv.ui.main.isWideHome(), false, simple, simpleGrid, advancedGrid.takeIf { gridPicked })
    val serverRefreshing by mainViewModel.serverRefreshing.collectAsState()
    val serverRefreshMsg by mainViewModel.serverRefreshMsg.collectAsState()

    // Updater states
    val updateInfo by mainViewModel.updateInfo.collectAsState()
    val isCheckingUpdate by mainViewModel.isCheckingUpdate.collectAsState()
    val isDownloadingUpdate by mainViewModel.isDownloadingUpdate.collectAsState()
    val updateDownloadProgress by mainViewModel.updateDownloadProgress.collectAsState()
    val updateDownloadedBytes by mainViewModel.updateDownloadedBytes.collectAsState()
    val updateTotalBytes by mainViewModel.updateTotalBytes.collectAsState()
    val updateStatusMessage by mainViewModel.updateStatusMessage.collectAsState()
    val updateError by mainViewModel.updateError.collectAsState()

    var sheet by remember { mutableStateOf(Sheet.None) }

    // Remote buttons (TV, or a keyboard/D-pad attached) and picture-in-picture (phone/tablet).
    val showRemote = remoteButtonsAvailable()
    val remoteMap by settingsManager.remoteKeyMapFlow.collectAsState(initial = com.fenyx.jtv.data.RemoteKeys.Default)
    var remoteScreen by rememberSaveable { mutableStateOf(false) }
    var ottLoginsScreen by rememberSaveable { mutableStateOf(false) }
    var categoriesScreen by rememberSaveable { mutableStateOf(false) }
    var languagesScreen by rememberSaveable { mutableStateOf(false) }
    val categoryGroups by mainViewModel.groups.collectAsState()
    val showPip = !isTv && com.fenyx.jtv.ui.player.Pip.supported(context)
    val pipOnLeave by settingsManager.pipOnLeaveFlow.collectAsState(initial = true)
    val autoUpdate by settingsManager.autoUpdateFlow.collectAsState(initial = true)
    val betaUpdates by settingsManager.betaUpdatesFlow.collectAsState(initial = false)

    // LAN sync ("Devices")
    val syncDevices by com.fenyx.jtv.sync.LanSync.devices.collectAsState()
    val deviceName by com.fenyx.jtv.sync.LanSync.deviceName.collectAsState()
    val autoSync by com.fenyx.jtv.sync.LanSync.autoSync.collectAsState()
    val syncStatus by com.fenyx.jtv.sync.LanSync.status.collectAsState()
    var showPairFlow by remember { mutableStateOf(false) }
    var showNameDialog by remember { mutableStateOf(false) }
    var forgetDevice by remember { mutableStateOf<com.fenyx.jtv.sync.LanSync.Device?>(null) }


    val bufferOptions = listOf(
        30 to stringResource(R.string.settings_buffer_30),
        60 to stringResource(R.string.settings_buffer_60),
        90 to stringResource(R.string.settings_buffer_90),
        120 to stringResource(R.string.settings_buffer_120)
    )
    val fastZapOptions = listOf(
        com.fenyx.jtv.data.FastZap.MODE_AUTO to stringResource(R.string.settings_fast_zap_auto),
        com.fenyx.jtv.data.FastZap.MODE_ON to stringResource(R.string.settings_fast_zap_on),
        com.fenyx.jtv.data.FastZap.MODE_OFF to stringResource(R.string.settings_fast_zap_off),
    )
    val playlistReloadOptions = listOf(
        720 to stringResource(R.string.playlist_reload_12h),
        360 to stringResource(R.string.playlist_reload_6h),
        180 to stringResource(R.string.playlist_reload_3h),
        60 to stringResource(R.string.playlist_reload_1h),
        30 to stringResource(R.string.playlist_reload_30m),
    )
    val numberWaitOptions = listOf(
        1_500 to stringResource(R.string.settings_number_wait_1_5),
        3_000 to stringResource(R.string.settings_number_wait_3),
        5_000 to stringResource(R.string.settings_number_wait_5),
    )
    val languages = listOf(
        "hi" to stringResource(R.string.settings_lang_hi), "en" to stringResource(R.string.settings_lang_en),
        "ta" to stringResource(R.string.settings_lang_ta), "te" to stringResource(R.string.settings_lang_te),
        "kn" to stringResource(R.string.settings_lang_kn), "ml" to stringResource(R.string.settings_lang_ml),
        "bn" to stringResource(R.string.settings_lang_bn), "mr" to stringResource(R.string.settings_lang_mr),
        "gu" to stringResource(R.string.settings_lang_gu), "pa" to stringResource(R.string.settings_lang_pa),
        "or" to stringResource(R.string.settings_lang_or), "as" to stringResource(R.string.settings_lang_as)
    )
    val qualities = listOf(
        "auto" to stringResource(R.string.settings_quality_auto), "high" to stringResource(R.string.settings_quality_high),
        "medium" to stringResource(R.string.settings_quality_medium), "low" to stringResource(R.string.settings_quality_low)
    )
    val resizeModes = listOf(
        0 to stringResource(R.string.settings_size_fit),
        3 to stringResource(R.string.settings_size_fill),
        4 to stringResource(R.string.settings_size_zoom),
        5 to stringResource(R.string.settings_size_4_3),
        6 to stringResource(R.string.settings_size_16_9),
    )
    val themes = listOf(
        "system" to stringResource(R.string.settings_theme_system),
        "dark" to stringResource(R.string.settings_theme_dark),
        "light" to stringResource(R.string.settings_theme_light),
    )
    // App language: Same as device / English / हिन्दी (English and Hindi are always shown in their own script).
    val appLanguages = listOf(
        AppLocale.SYSTEM to stringResource(R.string.settings_app_language_system),
        "en" to stringResource(R.string.settings_app_language_en),
        "hi" to stringResource(R.string.settings_app_language_hi),
    )
    val appLanguageValue = remember { AppLocale.current(context) }
    val accents = com.fenyx.jtv.theme.ACCENTS.map { it.first to stringResource(it.second) }
    // No stored choice = dark on TV, device setting on phone/tablet (see JioTVGoTVTheme).
    val themeValue = themeMode ?: if (isTv) "dark" else "system"
    val accentMode by settingsManager.accentFlow.collectAsState(initial = null)
    val accentValue = accentMode ?: "white"
    val openOnStartOptions = listOf(
        com.fenyx.jtv.AutoStart.OFF to stringResource(R.string.common_off),
        com.fenyx.jtv.AutoStart.BOOT to stringResource(R.string.settings_open_on_start_boot),
        com.fenyx.jtv.AutoStart.WAKE to stringResource(R.string.settings_open_on_start_wake),
    )
    val startOptions = listOf("list" to stringResource(R.string.settings_start_list), "last" to stringResource(R.string.settings_start_last))

    val versionName = remember {
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: ""
    }
    val updateAvailable = updateInfo?.isUpdateAvailable == true
    // Newest stored crash / freeze report (redacted), read off the main thread.
    val latestReport by produceState<String?>(initialValue = null) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            com.fenyx.jtv.crash.CrashReports.latestReport(context)
        }
    }
    val reportLabel = androidx.compose.ui.res.stringResource(com.fenyx.jtv.R.string.send_problem_report)
    val reportNone = androidx.compose.ui.res.stringResource(com.fenyx.jtv.R.string.problem_report_none)
    val reportShare = androidx.compose.ui.res.stringResource(com.fenyx.jtv.R.string.problem_report_share)
    val reportDesc = androidx.compose.ui.res.stringResource(com.fenyx.jtv.R.string.problem_report_desc)
    val reportNoApp = androidx.compose.ui.res.stringResource(com.fenyx.jtv.R.string.problem_report_no_app)
    var reportMsg by remember { mutableStateOf<String?>(null) }

    val deviceTypeValue = remember { com.fenyx.jtv.theme.DeviceKind.chosen(context) ?: com.fenyx.jtv.theme.DeviceKind.AUTO }
    val deviceTypes = listOf(
        com.fenyx.jtv.theme.DeviceKind.AUTO to stringResource(R.string.settings_device_type_auto),
        com.fenyx.jtv.theme.DeviceKind.TV to stringResource(R.string.device_tv),
        com.fenyx.jtv.theme.DeviceKind.PHONE to stringResource(R.string.device_phone),
        com.fenyx.jtv.theme.DeviceKind.TABLET to stringResource(R.string.device_tablet),
    )

    // ─── Rows (built as data so the list stays a flat, keyed LazyColumn) ───
    val backup = rememberFavoritesBackup { id -> mainViewModel.getAllChannels().firstOrNull { it.id == id }?.name }
    // What each row does; [SECTIONS] says where it stands and with which icon.
    val rows: List<SRow.Item> = buildList {
        add(SRow.Item("uiMode", stringResource(R.string.settings_simple_mode), on = simple,
            description = stringResource(R.string.settings_mode_desc)) {
            scope.launch { settingsManager.setUiMode(if (simple) SettingsManager.UI_ADVANCED else SettingsManager.UI_SIMPLE) }
        })
        add(SRow.Item("theme", stringResource(R.string.settings_appearance), value = (themes.firstOrNull { it.first == themeValue } ?: themes.first()).second) { sheet = Sheet.Theme })
        add(SRow.Item("deviceType", stringResource(R.string.settings_device_type),
            value = (deviceTypes.firstOrNull { it.first == deviceTypeValue } ?: deviceTypes.first()).second,
            description = stringResource(R.string.settings_device_type_desc)) { sheet = Sheet.DeviceType })
        add(SRow.Item("appLanguage", stringResource(R.string.settings_app_language),
            value = appLanguages.firstOrNull { it.first == appLanguageValue }?.second ?: appLanguages[0].second) { sheet = Sheet.AppLanguage })
        add(SRow.Item("accent", stringResource(R.string.settings_accent), value = accents.firstOrNull { it.first == accentValue }?.second ?: accents[0].second) { sheet = Sheet.Accent })
        add(SRow.Item("start", stringResource(R.string.settings_start), value = stringResource(if (autoplayLastChannel) R.string.settings_start_last else R.string.settings_start_list)) { sheet = Sheet.StartWith })
        if (isTv) add(SRow.Item("openOnStart", stringResource(R.string.settings_open_on_start),
            value = (openOnStartOptions.firstOrNull { it.first == openOnStart } ?: openOnStartOptions.first()).second,
            description = if (openOnStart != com.fenyx.jtv.AutoStart.OFF && !canAutoOpen)
                stringResource(R.string.settings_open_on_start_blocked)
            else stringResource(R.string.settings_open_on_start_desc)) { sheet = Sheet.OpenOnStart })


        val hiddenCats = mainViewModel.categoryPrefs.collectAsState().value.hidden.count { it in categoryGroups || it.startsWith("__") }
        add(SRow.Item("categories", stringResource(R.string.settings_categories),
            value = if (hiddenCats == 0) stringResource(R.string.categories_all_shown) else stringResource(R.string.categories_n_hidden, hiddenCats)) { categoriesScreen = true })
        if (isTv) add(SRow.Item("homeStyle", stringResource(R.string.settings_home_style),
            value = stringResource(if (homeList) R.string.settings_home_list else R.string.settings_home_pictures),
            description = stringResource(R.string.settings_home_style_desc)) { sheet = Sheet.HomeStyle })
        if (!isTv) add(SRow.Item("channelView", stringResource(R.string.settings_channel_view),
            value = stringResource(if (channelGrid) R.string.home_view_grid else R.string.home_view_list)) { sheet = Sheet.ChannelView })
        val hiddenLangsCount = mainViewModel.hiddenLanguages.collectAsState().value.size
        add(SRow.Item("channelLanguages", stringResource(R.string.settings_channel_languages),
            value = if (hiddenLangsCount == 0) stringResource(R.string.channel_languages_all_shown) else stringResource(R.string.channel_languages_n_hidden, hiddenLangsCount)) { languagesScreen = true })
        add(SRow.Item("variants", stringResource(R.string.settings_group_languages), on = groupLanguageVariants,
            description = stringResource(R.string.settings_group_languages_desc)) {
            scope.launch { settingsManager.setGroupLanguageVariants(!groupLanguageVariants) }
        })
        add(SRow.Item("notInPlan", stringResource(R.string.settings_hide_not_in_plan), on = hideNotInPlan,
            description = stringResource(R.string.settings_hide_not_in_plan_desc)) {
            scope.launch { settingsManager.setHideNotInPlan(!hideNotInPlan) }
        })

        add(SRow.Item("jiotv", stringResource(R.string.playlist_jiotv), on = jioEnabled,
            description = stringResource(R.string.playlist_jiotv_desc)) {
            // On without a sign-in: the sign-in chooser opens (its Skip turns JioTV off again).
            scope.launch {
                if (!jioEnabled && !signedIn) settingsManager.setSetupMode(null)
                settingsManager.setJioEnabled(!jioEnabled)
            }
        })
        if (jioEnabled) add(SRow.Item("ott", stringResource(R.string.settings_ott), on = ottEnabled,
            description = stringResource(if (ottEnabled) R.string.settings_ott_on_desc else R.string.settings_ott_off_desc)) {
            scope.launch { settingsManager.setOttEnabled(!ottEnabled) }
        })
        if (jioEnabled && ottEnabled) {
            add(SRow.Item("ottServices", stringResource(R.string.settings_ott_services),
                description = ottServices.joinToString(", ").ifEmpty { stringResource(R.string.settings_ott_services_none) }) {})
            add(SRow.Item("ottLogin", stringResource(R.string.ott_logins), value = if (ottLogins.logins.isEmpty()) stringResource(R.string.ott_logins_main) else (ottLogins.logins.size + 1).toString(),
                description = stringResource(R.string.settings_ott_logins_desc)) { ottLoginsScreen = true })
            if (ottWatching.isNotEmpty()) add(SRow.Item("ottClear", stringResource(R.string.settings_ott_clear),
                description = stringResource(R.string.settings_ott_clear_desc)) { com.fenyx.jtv.data.OttHistory.clear() })
        }
        add(SRow.Item("cncverse", "JiotvPlus(CNCVerse)", on = cncVerseEnabled,
            description = stringResource(R.string.playlist_kind_m3u) + ", sxcce.dpdns.org") {
            scope.launch {
                settingsManager.setCncVerseEnabled(!cncVerseEnabled)
                mainViewModel.retry() // the list is loaded already: read it again with the new choice
            }
        })
        playlists.forEach { p ->
            add(SRow.Item("pl_${p.id}", p.name, value = playlistStatus(p, playlistCounts[p.id], playlistsLoading),
                description = stringResource(if (p.isXtream) R.string.playlist_kind_xtream else R.string.playlist_kind_m3u) +
                    p.hostLabel().takeIf { it.isNotBlank() }?.let { ", $it" }.orEmpty()) { playlistPage = p.id })
        }
        if (playlists.isNotEmpty()) {
            add(SRow.Item("plReload", stringResource(R.string.playlist_reload),
                value = (playlistReloadOptions.firstOrNull { it.first == playlistReloadMin } ?: playlistReloadOptions[0]).second) { sheet = Sheet.PlaylistReload })
        }
        if (playlists.size < com.fenyx.jtv.data.Playlist.MAX) {
            add(SRow.Item("plAdd", stringResource(R.string.playlist_add), value = "", description = stringResource(R.string.playlist_add_desc)) { sheet = Sheet.PlaylistAdd })
            add(SRow.Item("plWeb", stringResource(R.string.playlist_web), value = "", description = stringResource(R.string.playlist_web_desc)) { sheet = Sheet.PlaylistWeb })
        }

        add(SRow.Item("quality", stringResource(R.string.settings_quality), value = qualities.find { it.first == quality }?.second ?: qualities[0].second) { sheet = Sheet.Quality })
        add(SRow.Item("language", stringResource(R.string.settings_sound_language), value = languages.find { it.first == language }?.second ?: language,
            description = stringResource(R.string.settings_sound_language_desc)) { sheet = Sheet.Language })
        val effectiveResizeMode = when (playerResizeMode) { 1 -> 3; 2 -> 4; else -> playerResizeMode }
        add(SRow.Item("resize", stringResource(R.string.settings_picture_size), value = resizeModes.find { it.first == effectiveResizeMode }?.second ?: stringResource(R.string.settings_size_fit_short),
            description = stringResource(R.string.settings_picture_size_desc)) { sheet = Sheet.PictureSize })
        if (showPip) add(SRow.Item("pip", stringResource(R.string.settings_pip), on = pipOnLeave) { scope.launch { settingsManager.setPipOnLeave(!pipOnLeave) } })

        add(SRow.Item("fastZap", stringResource(R.string.settings_fast_zap),
            value = (fastZapOptions.firstOrNull { it.first == fastZapMode } ?: fastZapOptions.first()).second,
            description = stringResource(R.string.settings_fast_zap_desc)) { sheet = Sheet.FastZap })
        if (Jtv.isTv) add(SRow.Item("browser", stringResource(R.string.settings_browser_style),
            value = stringResource(if (browserPanel) R.string.settings_browser_panel else R.string.settings_browser_strip),
            description = stringResource(R.string.settings_browser_style_desc)) { sheet = Sheet.BrowserStyle })
        add(SRow.Item("buffer", stringResource(R.string.settings_buffer), value = bufferOptions.find { it.first == playbackBufferSec }?.second
            ?: pluralStringResource(R.plurals.settings_buffer_seconds, playbackBufferSec, playbackBufferSec),
            description = stringResource(R.string.settings_buffer_desc)) { sheet = Sheet.Buffer })
        add(SRow.Item("numberWait", stringResource(R.string.settings_number_wait),
            value = (numberWaitOptions.firstOrNull { it.first == numberWaitMs } ?: numberWaitOptions[1]).second,
            description = stringResource(R.string.settings_number_wait_desc)) { sheet = Sheet.NumberWait })
        if (showRemote) add(SRow.Item("remote", stringResource(R.string.settings_remote), value = remoteProfileLabel(remoteMap)) { remoteScreen = true })

        if (jioEnabled || playlistGuides.isNotEmpty()) add(SRow.Item("epg", stringResource(R.string.settings_section_guide), on = epgMode,
            description = stringResource(R.string.settings_guide_desc)) { scope.launch { settingsManager.setEpgMode(!epgMode) } })
        if (jioEnabled) add(SRow.Item("epgUrl", stringResource(R.string.settings_guide_source), value = android.net.Uri.parse(epgUrl).host.orEmpty()) { sheet = Sheet.EpgUrl })
        if (jioEnabled) add(SRow.Item("epgRefresh", stringResource(R.string.settings_guide_update), value = when (epgSyncStatus) {
            EpgSyncStatus.IDLE -> null
            EpgSyncStatus.DOWNLOADING -> R.string.settings_guide_status_downloading
            EpgSyncStatus.EXTRACTING -> R.string.settings_guide_status_extracting
            EpgSyncStatus.PARSING -> R.string.settings_guide_status_parsing
            EpgSyncStatus.COMPLETED -> R.string.common_done
            EpgSyncStatus.ERROR -> R.string.settings_guide_status_error
        }?.let { stringResource(it) }.orEmpty()) {
            if (epgSyncStatus == EpgSyncStatus.IDLE || epgSyncStatus == EpgSyncStatus.COMPLETED || epgSyncStatus == EpgSyncStatus.ERROR) {
                mainViewModel.fetchEpg(forceRefresh = true)
            }
        })

        add(SRow.Item("favSave", stringResource(R.string.settings_backup_save),
            description = stringResource(R.string.settings_backup_save_desc)) { backup.save() })
        add(SRow.Item("favRestore", stringResource(R.string.settings_backup_restore), value = "") { backup.restore() })

        add(SRow.Item("devName", stringResource(R.string.settings_device_name), value = deviceName) { showNameDialog = true })
        add(SRow.Item("devPair", stringResource(R.string.settings_device_pair), value = "",
            description = stringResource(R.string.settings_device_pair_desc)) { showPairFlow = true })
        syncDevices.filter { it.paired }.forEach { d ->
            add(SRow.Item("dev:${d.id}", d.name, value = stringResource(R.string.settings_device_forget), description = pairedDeviceLine(d)) { forgetDevice = d })
        }
        add(SRow.Item("devAuto", stringResource(R.string.settings_device_auto), on = autoSync) { com.fenyx.jtv.sync.LanSync.setAutoSync(!autoSync) })
        add(SRow.Item("devNow", stringResource(R.string.settings_device_sync_now), value = syncStatus.orEmpty()) { com.fenyx.jtv.sync.LanSync.syncNow() })

        add(SRow.Item("hw", stringResource(R.string.settings_hw), on = hwDecoder,
            description = stringResource(R.string.settings_hw_desc)) {
            scope.launch { settingsManager.setHardwareDecoder(!hwDecoder) }
        })
        add(SRow.Item("tunnel", stringResource(R.string.settings_tunnel), on = tunneling,
            description = stringResource(R.string.settings_tunnel_desc)) {
            scope.launch { settingsManager.setTunneling(!tunneling) }
        })

        add(SRow.Item("report", reportLabel, value = if (latestReport != null) reportShare else reportNone,
            description = reportMsg ?: if (latestReport != null) reportDesc else null) {
            latestReport?.let { text ->
                val send = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(android.content.Intent.EXTRA_SUBJECT, reportLabel)
                    // Binder transactions cap at ~1 MB; a report is at most ~70 KB, but stay well under.
                    putExtra(android.content.Intent.EXTRA_TEXT, text.take(200_000))
                }
                try {
                    context.startActivity(android.content.Intent.createChooser(send, reportLabel)
                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                    reportMsg = null
                } catch (_: android.content.ActivityNotFoundException) {
                    reportMsg = reportNoApp
                }
            }
        })

        // #31: which Jio number this device is signed in with. Known for phone (OTP) sign-ins only.
        if (jioEnabled && signedIn && authMobile.isNotEmpty()) add(SRow.Item("number", stringResource(R.string.settings_number),
            value = maskMobile(authMobile)) {})
        if (jioEnabled && signedIn) add(SRow.Item("method", stringResource(R.string.settings_method), value = stringResource(when (setupMode) {
            "server" -> R.string.settings_method_server
            "jtv" -> R.string.settings_method_jtv
            else -> R.string.settings_method_jio
        }), description = if (setupMode == "server") serverUrl.ifEmpty { stringResource(R.string.settings_method_no_server) }
            else null) {
            sheet = Sheet.ConfirmChangeMethod
        })
        if (jioEnabled && signedIn && (setupMode == "server" || setupMode == "jtv")) {
            add(SRow.Item("refresh", stringResource(R.string.settings_refresh),
                value = if (serverRefreshing) stringResource(R.string.settings_refreshing) else serverRefreshMsg.orEmpty()) { mainViewModel.refreshFromServer() })
        }
        if (jioEnabled && signedIn) add(SRow.Item("signout", stringResource(R.string.settings_signout), value = "") { sheet = Sheet.ConfirmSignOut })

        add(SRow.Item("version", stringResource(R.string.settings_version), value = if (versionName.isNotEmpty()) versionName else "") { })
        add(SRow.Item("update", stringResource(R.string.settings_update), value = when {
            isDownloadingUpdate -> "${(updateDownloadProgress * 100).toInt()}%"
            isCheckingUpdate -> stringResource(R.string.settings_update_checking)
            updateAvailable -> stringResource(R.string.settings_update_ready, updateInfo?.versionName ?: "")
            else -> ""
        }, description = when {
            isDownloadingUpdate -> stringResource(R.string.settings_update_downloading)
            updateAvailable -> stringResource(R.string.settings_update_available_desc)
            updateStatusMessage != null -> updateStatusMessage
            else -> null
        }) {
            if (updateAvailable) sheet = Sheet.Update else mainViewModel.checkForUpdates(manual = true)
        })
        // Not while an update downloads: that one belongs to the current choice.
        add(SRow.Item("betaUpdates", stringResource(R.string.settings_beta), value = stringResource(if (betaUpdates) R.string.settings_beta_beta else R.string.settings_beta_stable),
            description = stringResource(when {
                betaUpdates -> R.string.settings_beta_on_desc
                AppUpdateManager.betaByDefault(versionName) -> R.string.settings_beta_leaving_desc // Android can't go back to an older version
                else -> R.string.settings_beta_off_desc
            })) { if (!isDownloadingUpdate) sheet = Sheet.BetaUpdates })
        if (com.fenyx.jtv.data.AutoUpdater.supported) add(SRow.Item("autoUpdate", stringResource(R.string.settings_auto_update), on = autoUpdate,
            description = stringResource(R.string.settings_auto_update_desc)) {
            val turnOn = !autoUpdate // read before saving: the state flips once it is saved
            scope.launch {
                settingsManager.setAutoUpdate(turnOn)
                if (turnOn) mainViewModel.checkForUpdates(manual = false)
            }
        })
    }.let { all ->
        // Simple mode: the everyday rows only.
        if (!simple) all else all.filter { it.key in SIMPLE_ROWS || it.key.startsWith("pl_") }
    }

    // Rows by section, in the order of [SECTIONS]; a section with no rows is left out.
    val sections = SECTIONS.map { sec -> sec to sec.rows.flatMap { k -> rows.filter { r -> if (k.endsWith("*")) r.key.startsWith(k.dropLast(1)) else r.key == k } } }
        .filter { it.second.isNotEmpty() }
    val wide = isWideForm
    // Phone: null = the list of sections.
    var open by rememberSaveable { mutableStateOf<String?>(null) }
    val current = sections.firstOrNull { it.first.key == open } ?: if (wide) sections.first() else null

    // A page opened from a row (Categories, languages, remote): coming back lands on that row.
    var backTo by remember { mutableStateOf<String?>(null) }
    val rowFocus = remember { HashMap<String, FocusRequester>() }
    val subPage = categoriesScreen || languagesScreen || remoteScreen || ottLoginsScreen || playlistPage != null
    LaunchedEffect(backTo, subPage) {
        val key = backTo ?: return@LaunchedEffect
        if (subPage || !isTv) return@LaunchedEffect
        androidx.compose.runtime.withFrameNanos { }
        runCatching { rowFocus[key]?.requestFocus() }
        backTo = null
    }
    if (categoriesScreen) {
        CategoriesScreen(modifier, categoryGroups, onTab, onClose = { categoriesScreen = false; backTo = "categories" })
        return
    }
    if (languagesScreen) {
        ChannelLanguagesScreen(modifier, mainViewModel, onTab, onClose = { languagesScreen = false; backTo = "channelLanguages" })
        return
    }
    playlistPage?.let { id ->
        val p = playlists.firstOrNull { it.id == id }
        val close = { playlistPage = null; backTo = if (p == null) "plAdd" else "pl_$id" }
        if (p != null) PlaylistScreen(modifier, p, mainViewModel, epgMode, onTab,
            onRemove = { scope.launch { settingsManager.removePlaylist(p) }; playlistPage = null; backTo = "plAdd" }, onClose = close)
        // Not read yet, or removed from another device.
        else LaunchedEffect(id) { kotlinx.coroutines.delay(1_000); close() }
        return
    }
    if (ottLoginsScreen) {
        OttLoginsScreen(modifier, onTab, onClose = { ottLoginsScreen = false; backTo = "ottLogin" })
        return
    }
    if (remoteScreen) {
        RemoteButtonsScreen(modifier, onTab, onClose = { remoteScreen = false; backTo = "remote" })
        return
    }

    val sectionFocus = remember { HashMap<String, FocusRequester>() }
    var inRows by remember { mutableStateOf(false) }
    // Initial focus (remote only): the section shown.
    LaunchedEffect(Unit) {
        if (!isTv || backTo != null) return@LaunchedEffect
        androidx.compose.runtime.withFrameNanos { }
        runCatching { sectionFocus[current?.first?.key]?.requestFocus() }
    }
    // Back: from the rows to the sections, then out of Settings.
    androidx.activity.compose.BackHandler(enabled = if (wide) isTv && inRows else open != null) {
        if (wide) runCatching { sectionFocus[current?.first?.key]?.requestFocus() } else open = null
    }

    // TV: one line per row; the one in focus explains itself below the list. Touch has no focus, so the second
    // line is there: the value, or for a switch what it does.
    var focusedRow by remember { mutableStateOf<String?>(null) }
    val rowList: @Composable (Modifier, List<SRow.Item>) -> Unit = { m, items ->
        LazyColumn(m, contentPadding = PaddingValues(bottom = if (isTv) 20.dp else 40.dp)) {
            items(items, key = { it.key }, contentType = { "row" }) { r ->
                StageLine(
                    label = r.label, icon = r.icon, on = r.on, more = r.opens, destructive = r.key == "signout",
                    value = if (isTv) r.value else "", hint = if (isTv) null else r.value.ifEmpty { r.description },
                    modifier = Modifier.focusRequester(rowFocus.focusFor(r.key)).onFocusChanged { if (it.isFocused) focusedRow = r.key }, onClick = r.onClick,
                )
            }
        }
    }

    Box(modifier.fillMaxSize()) {
        StagePage(
            Modifier, com.fenyx.jtv.ui.main.PhoneTab.Settings, onTab,
            title = stringResource(if (wide) R.string.common_settings else current?.first?.title ?: R.string.common_settings),
            onBack = if (!wide && current != null) ({ open = null }) else null,
        ) {
            if (wide) Row(
                Modifier.fillMaxSize().focusProperties {
                    // Down from the tabs: the section shown, not whatever row is nearest.
                    onEnter = { if (backTo == null) runCatching { sectionFocus[current?.first?.key]?.requestFocus() } }
                }.focusGroup(),
            ) {
                LazyColumn(
                    Modifier.width(SideColumn - 40.dp).fillMaxHeight().hang().focusProperties {
                        onEnter = { if (backTo == null) runCatching { sectionFocus[current?.first?.key]?.requestFocus() } }
                    }.focusGroup(),
                    contentPadding = PaddingValues(bottom = 16.dp),
                ) {
                    items(sections, key = { it.first.key }) { (sec, _) ->
                        SectionTab(
                            stringResource(sec.title), sec.key == current?.first?.key, { open = sec.key; runCatching { rowFocus[sections.first { it.first.key == sec.key }.second.first().key]?.requestFocus() } },
                            Modifier.focusRequester(sectionFocus.focusFor(sec.key))
                                .onFocusChanged { if (it.isFocused && isTv) open = sec.key },
                            icon = sec.icon,
                        )
                    }
                }
                Spacer(Modifier.width(40.dp))
                current?.let { (sec, items) ->
                    key(sec.key) { Column(Modifier.weight(1f).fillMaxHeight()) {
                        rowList(
                            Modifier.weight(1f).fillMaxWidth().hang().fadeEdges().onFocusChanged { inRows = it.hasFocus }.focusProperties {
                                onEnter = { if (backTo == null) runCatching { rowFocus[items.first().key]?.requestFocus() } }
                            }.focusGroup(),
                            items,
                        )
                        if (isTv) Box(Modifier.fillMaxWidth().height(66.dp).padding(bottom = 16.dp), contentAlignment = Alignment.CenterStart) {
                            val help = items.firstOrNull { it.key == focusedRow }?.description.takeIf { inRows }
                            if (!help.isNullOrBlank()) Text(help, style = textStyle(16.sp), color = c.t2, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    } }
                }
            } else if (current != null) rowList(Modifier.fillMaxSize().hang(), current.second)
            else LazyColumn(Modifier.fillMaxSize().hang(), contentPadding = PaddingValues(bottom = 16.dp)) {
                items(sections, key = { it.first.key }) { (sec, _) ->
                    StageLine(stringResource(sec.title), { open = sec.key }, icon = sec.icon, more = true)
                }
            }
        }

        // ─── Second level ───
        when (sheet) {
            Sheet.DeviceType -> PickerDialog(stringResource(R.string.settings_device_type), deviceTypes, deviceTypeValue,
                onSelect = { v ->
                    sheet = Sheet.None
                    if (v != deviceTypeValue) {
                        com.fenyx.jtv.theme.DeviceKind.set(context, v)
                        context.findActivity()?.recreate() // the whole layout changes
                    }
                },
                onDismiss = { sheet = Sheet.None })
            Sheet.AppLanguage -> PickerDialog(stringResource(R.string.settings_app_language), appLanguages, appLanguageValue,
                onSelect = { v ->
                    sheet = Sheet.None
                    context.findActivity()?.let { AppLocale.set(it, v) }
                },
                onDismiss = { sheet = Sheet.None })
            Sheet.Accent -> PickerDialog(stringResource(R.string.settings_accent), accents, accentValue,
                onSelect = { v -> scope.launch { settingsManager.setAccent(v) }; sheet = Sheet.None },
                onDismiss = { sheet = Sheet.None },
                swatches = com.fenyx.jtv.theme.ACCENTS.associate { it.first to (if (c.isDark) it.third.first else it.third.second) })
            Sheet.Theme -> PickerDialog(stringResource(R.string.settings_appearance), themes, themeValue,
                onSelect = { v -> scope.launch { settingsManager.setThemeMode(v) }; sheet = Sheet.None },
                onDismiss = { sheet = Sheet.None })
            Sheet.OpenOnStart -> PickerDialog(stringResource(R.string.settings_open_on_start), openOnStartOptions, openOnStart,
                onSelect = { v ->
                    scope.launch { settingsManager.setOpenOnStart(v) }
                    com.fenyx.jtv.AutoStart.sync(context, v)
                    sheet = if (v != com.fenyx.jtv.AutoStart.OFF && !com.fenyx.jtv.AutoStart.allowed(context)) Sheet.AutoStartPermission else Sheet.None
                },
                onDismiss = { sheet = Sheet.None }, text = stringResource(R.string.settings_open_on_start_desc))
            Sheet.ChannelView -> PickerDialog(stringResource(R.string.settings_channel_view),
                listOf("list" to stringResource(R.string.home_view_list), "grid" to stringResource(R.string.home_view_grid)), if (channelGrid) "grid" else "list",
                onSelect = { v -> scope.launch { if (simple) settingsManager.setSimpleGrid(v == "grid") else settingsManager.setChannelGrid(v == "grid") }; sheet = Sheet.None },
                onDismiss = { sheet = Sheet.None })
            Sheet.HomeStyle -> PickerDialog(stringResource(R.string.settings_home_style),
                listOf("pictures" to stringResource(R.string.settings_home_pictures), "list" to stringResource(R.string.settings_home_list)), if (homeList) "list" else "pictures",
                onSelect = { v -> scope.launch { settingsManager.setHomeList(v == "list") }; sheet = Sheet.None },
                onDismiss = { sheet = Sheet.None })
            Sheet.BrowserStyle -> PickerDialog(stringResource(R.string.settings_browser_style),
                listOf("panel" to stringResource(R.string.settings_browser_panel), "strip" to stringResource(R.string.settings_browser_strip)),
                if (browserPanel) "panel" else "strip",
                onSelect = { v -> scope.launch { settingsManager.setPlayerBrowserPanel(v == "panel") }; sheet = Sheet.None },
                onDismiss = { sheet = Sheet.None })
            Sheet.StartWith -> PickerDialog(stringResource(R.string.settings_start), startOptions, if (autoplayLastChannel) "last" else "list",
                onSelect = { v -> scope.launch { settingsManager.setAutoplayLastChannel(v == "last") }; sheet = Sheet.None },
                onDismiss = { sheet = Sheet.None })
            Sheet.Quality -> PickerDialog(stringResource(R.string.settings_quality), qualities, quality,
                onSelect = { v -> scope.launch { settingsManager.setDefaultQuality(v) }; sheet = Sheet.None },
                onDismiss = { sheet = Sheet.None })
            Sheet.Language -> PickerDialog(stringResource(R.string.settings_sound_language), languages, language,
                onSelect = { v -> scope.launch { settingsManager.setDefaultLanguage(v) }; sheet = Sheet.None },
                onDismiss = { sheet = Sheet.None })
            Sheet.PictureSize -> {
                val effectiveMode = when (playerResizeMode) { 1 -> 3; 2 -> 4; else -> playerResizeMode }
                PickerDialog(stringResource(R.string.settings_picture_size), resizeModes.map { it.first.toString() to it.second }, effectiveMode.toString(),
                    onSelect = { v -> scope.launch { settingsManager.setPlayerResizeMode(v.toInt()) }; sheet = Sheet.None },
                    onDismiss = { sheet = Sheet.None })
            }
            Sheet.Buffer -> PickerDialog(stringResource(R.string.settings_buffer), bufferOptions.map { it.first.toString() to it.second }, playbackBufferSec.toString(),
                onSelect = { v -> scope.launch { settingsManager.setPlaybackBufferSec(v.toInt()) }; sheet = Sheet.None },
                onDismiss = { sheet = Sheet.None })
            Sheet.BetaUpdates -> PickerDialog(stringResource(R.string.settings_beta),
                listOf("stable" to stringResource(R.string.settings_beta_stable_option), "beta" to stringResource(R.string.settings_beta_beta_option)),
                if (betaUpdates) "beta" else "stable",
                onSelect = { v -> mainViewModel.setBetaUpdates(v == "beta"); sheet = Sheet.None },
                onDismiss = { sheet = Sheet.None })
            Sheet.FastZap -> PickerDialog(stringResource(R.string.settings_fast_zap), fastZapOptions, fastZapMode,
                onSelect = { v -> scope.launch { settingsManager.setFastZapMode(v) }; sheet = Sheet.None },
                onDismiss = { sheet = Sheet.None }, text = stringResource(R.string.settings_fast_zap_long))
            Sheet.NumberWait -> PickerDialog(stringResource(R.string.settings_number_wait), numberWaitOptions.map { it.first.toString() to it.second }, numberWaitMs.toString(),
                onSelect = { v -> scope.launch { settingsManager.setNumberWaitMs(v.toInt()) }; sheet = Sheet.None },
                onDismiss = { sheet = Sheet.None })
            Sheet.PlaylistReload -> PickerDialog(stringResource(R.string.playlist_reload), playlistReloadOptions.map { it.first.toString() to it.second }, playlistReloadMin.toString(),
                onSelect = { v -> scope.launch { settingsManager.setPlaylistReloadMin(v.toInt()) }; sheet = Sheet.None },
                onDismiss = { sheet = Sheet.None }, text = stringResource(R.string.playlist_reload_desc))
            Sheet.PlaylistAdd -> PlaylistDialog(
                initial = null,
                block = com.fenyx.jtv.data.Playlist.freeBlock(playlists) ?: 0,
                // Its page opens next: that is where it says whether it loaded.
                onSave = { p -> savePlaylist(p).invokeOnCompletion { playlistPage = p.id }; sheet = Sheet.None },
                onDismiss = { sheet = Sheet.None })
            Sheet.PlaylistWeb -> WebSetupDialog(onDismiss = { sheet = Sheet.None })
            Sheet.EpgUrl -> EpgUrlDialog(
                initial = epgUrl,
                onSave = { url -> scope.launch { settingsManager.setEpgUrl(url) }; sheet = Sheet.None },
                onDismiss = { sheet = Sheet.None })
            // Android 10+: explain the one permission, then open its settings page.
            Sheet.AutoStartPermission -> ConfirmDialog(
                title = stringResource(R.string.autostart_permission_title),
                message = stringResource(R.string.autostart_permission_message),
                confirm = stringResource(R.string.autostart_open_settings),
                focusConfirm = true,
                onConfirm = { sheet = if (com.fenyx.jtv.AutoStart.askPermission(context)) Sheet.None else Sheet.AutoStartNoScreen },
                onDismiss = { sheet = Sheet.None })
            Sheet.AutoStartNoScreen -> ConfirmDialog(
                title = stringResource(R.string.autostart_permission_title),
                message = stringResource(R.string.settings_open_on_start_needs, context.packageName),
                confirm = stringResource(R.string.common_ok),
                focusConfirm = true,
                onConfirm = { sheet = Sheet.None },
                onDismiss = { sheet = Sheet.None })
            Sheet.ConfirmSignOut -> ConfirmDialog(
                title = stringResource(R.string.settings_signout_title),
                message = stringResource(R.string.settings_signout_message),
                confirm = stringResource(R.string.settings_signout),
                // Back to the method chooser, which offers Skip (own playlists only) as well.
                onConfirm = { sheet = Sheet.None; scope.launch { settingsManager.clearAuthData(); settingsManager.setSetupMode(null) } },
                onDismiss = { sheet = Sheet.None })
            // Returning to the chooser = clear credentials + reset the chosen mode.
            Sheet.ConfirmChangeMethod -> ConfirmDialog(
                title = stringResource(R.string.settings_change_method_title),
                message = stringResource(R.string.settings_change_method_message),
                confirm = stringResource(R.string.settings_change_method_confirm),
                onConfirm = {
                    sheet = Sheet.None
                    scope.launch {
                        settingsManager.setSetupMode(null)
                        settingsManager.clearAuthData()
                    }
                },
                onDismiss = { sheet = Sheet.None })
            Sheet.Update -> updateInfo?.let { info ->
                UpdateDialog(
                    updateInfo = info,
                    isDownloading = isDownloadingUpdate,
                    downloadProgress = updateDownloadProgress,
                    downloadedBytes = updateDownloadedBytes,
                    totalBytes = updateTotalBytes,
                    errorMessage = updateError,
                    onDownloadAndInstall = { mainViewModel.downloadAndInstallUpdate(context) },
                    onDismiss = { if (!isDownloadingUpdate) sheet = Sheet.None },
                )
            }
            Sheet.None -> Unit
        }

        // ─── Devices (LAN sync) ───
        if (showPairFlow) SyncWithDeviceDialog(onDismiss = { showPairFlow = false })
        if (showNameDialog) DeviceNameDialog(deviceName,
            onSave = { n -> com.fenyx.jtv.sync.LanSync.setDeviceName(n); showNameDialog = false },
            onDismiss = { showNameDialog = false })
        forgetDevice?.let { d ->
            ConfirmDialog(
                title = stringResource(R.string.settings_forget_title, d.name),
                message = stringResource(R.string.settings_forget_message),
                confirm = stringResource(R.string.settings_device_forget),
                onConfirm = { com.fenyx.jtv.sync.LanSync.forget(d.id); forgetDevice = null },
                onDismiss = { forgetDevice = null })
        }
    }
}

/** The Activity behind a Compose context (needed to switch the app language). */
private tailrec fun android.content.Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** "98••••3210": enough to tell numbers apart without showing the whole number on a shared TV. */
internal fun maskMobile(m: String): String = if (m.length < 8) m else m.take(2) + "•".repeat(m.length - 6) + m.takeLast(4)

/** Rows Simple mode keeps: looks, language, picture, backup, account and updates. */
private val SIMPLE_ROWS = setOf(
    "uiMode", "homeStyle", "theme", "appLanguage", "channelView", "start", "quality", "language", "resize",
    "favSave", "favRestore", "number", "method", "refresh", "signout", "version", "update", "betaUpdates", "autoUpdate",
    "jiotv", "ott", "ottServices", "ottLogin", "ottClear", "plReload", "plAdd", "plWeb", // + every playlist row ("pl_<id>")
)

private class SRow private constructor() {
    class Item(
        val key: String,
        val label: String,
        val value: String = "",
        /** On or off: a switch instead of a value. */
        val on: Boolean? = null,
        /** Only what the label and the value can't say. */
        val description: String? = null,
        val onClick: () -> Unit,
    ) {
        /** Opens a list or a page (an arrow); the rest act at once or only inform. */
        val opens: Boolean get() = on == null && key !in ACTS && !key.startsWith("dev:")
        val icon: ImageVector get() = ROW_ICONS[key] ?: if (key.startsWith("dev:")) StageIcons.Devices else StageIcons.PlaylistPlay
    }
}

/** Rows that do something at once, or only show a fact. */
private val ACTS = setOf("favSave", "favRestore", "devNow", "epgRefresh", "report", "number", "refresh", "signout", "version", "update", "ottServices", "ottClear")

private class SettingsSection(val key: String, @param:androidx.annotation.StringRes val title: Int, val icon: ImageVector, vararg val rows: String)

/** The settings, by what people come to do; "x*" = every row whose key starts so. */
private val SECTIONS = listOf(
    SettingsSection("general", R.string.settings_section_general, StageIcons.Tune, "uiMode", "homeStyle", "theme", "accent", "appLanguage", "start", "openOnStart", "deviceType"),
    SettingsSection("channels", R.string.settings_section_channels, StageIcons.LiveTv, "categories", "channelLanguages", "channelView", "variants", "notInPlan", "epg"),
    SettingsSection("watching", R.string.settings_section_watching, StageIcons.HighQuality, "quality", "language", "resize", "browser", "remote", "pip"),
    SettingsSection("playlists", R.string.playlists_section, StageIcons.PlaylistPlay, "jiotv", "cncverse", "pl_*", "plAdd", "plWeb"),
    SettingsSection("ott", R.string.nav_ott, StageIcons.PlayCircle, "ott", "ottServices", "ottLogin", "ottClear"),
    SettingsSection("backup", R.string.settings_section_backup, StageIcons.Sync, "devPair", "dev:*", "devAuto", "devNow", "devName", "favSave", "favRestore"),
    SettingsSection("account", R.string.settings_section_account, StageIcons.AccountCircle, "number", "method", "refresh", "signout"),
    SettingsSection("advanced", R.string.settings_section_advanced, StageIcons.Build, "fastZap", "buffer", "numberWait", "plReload", "epgUrl", "epgRefresh", "hw", "tunnel"),
    SettingsSection("about", R.string.settings_section_about, StageIcons.Info, "update", "betaUpdates", "autoUpdate", "report", "version"),
)

private val ROW_ICONS = with(StageIcons) {
    mapOf(
        "uiMode" to ViewList, "theme" to DarkMode, "accent" to Palette, "appLanguage" to Language, "start" to Home, "openOnStart" to PowerSettingsNew, "deviceType" to Devices,
        "categories" to Category, "channelLanguages" to Translate, "homeStyle" to GridView, "channelView" to GridView, "variants" to Layers, "notInPlan" to VisibilityOff, "epg" to CalendarToday,
        "quality" to HighQuality, "language" to RecordVoiceOver, "resize" to AspectRatio, "browser" to ViewSidebar, "remote" to SettingsRemote, "pip" to PictureInPictureAlt,
        "jiotv" to LiveTv, "ott" to PlayCircle, "ottServices" to Category, "ottLogin" to Key, "ottClear" to Replay, "cncverse" to PlaylistPlay, "plAdd" to PlaylistAdd, "plWeb" to PhoneAndroid,
        "devPair" to Devices, "devAuto" to Autorenew, "devNow" to CloudSync, "devName" to Badge, "favSave" to Save, "favRestore" to Restore,
        "number" to Phone, "method" to Key, "refresh" to Refresh, "signout" to Logout,
        "fastZap" to Bolt, "buffer" to Speed, "numberWait" to Dialpad, "plReload" to Autorenew, "epgUrl" to Link, "epgRefresh" to Refresh, "hw" to Memory, "tunnel" to SwapHoriz,
        "update" to SystemUpdate, "betaUpdates" to SyncAlt, "autoUpdate" to Autorenew, "report" to BugReport, "version" to Info,
    )
}

// ───────────────────────── Panels ─────────────────────────

/** Pick one of a few values; the current one is ticked and has focus. */
@Composable
internal fun PickerDialog(
    title: String,
    options: List<Pair<String, String>>,
    currentValue: String,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
    swatches: Map<String, Color>? = null,
    text: String? = null,
) {
    val first = remember { FocusRequester() }
    FocusOnShow(first)
    val start = options.indexOfFirst { it.first == currentValue }.coerceAtLeast(0)
    StagePanel(onDismiss, title, text) {
        Column(Modifier.hang()) {
            options.forEachIndexed { i, (value, label) ->
                StageLine(
                    label, { onSelect(value) }, if (i == start) Modifier.focusRequester(first) else Modifier, current = value == currentValue,
                    leading = swatches?.get(value)?.let { sw -> { Box(Modifier.size(20.dp).background(sw, StageShape.Round)) } },
                )
            }
        }
    }
}

@Composable
internal fun ConfirmDialog(
    title: String,
    message: String,
    confirm: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    /** For a harmless confirm: focus starts on it instead of Cancel. */
    focusConfirm: Boolean = false,
) {
    // Focus starts on Cancel: nothing destructive happens on a single accidental OK press.
    val first = remember { FocusRequester() }
    FocusOnShow(first)
    val here = Modifier.fillMaxWidth()
    StagePanel(onDismiss, title, message) {
        PanelButtons {
            JtvButton(confirm, onConfirm, if (focusConfirm) here.focusRequester(first) else here, primary = true)
            JtvButton(stringResource(R.string.common_cancel), onDismiss, if (focusConfirm) here else here.focusRequester(first))
        }
    }
}

@Composable
private fun EpgUrlDialog(initial: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var url by remember { mutableStateOf(initial) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { androidx.compose.runtime.withFrameNanos { }; runCatching { first.requestFocus() } }
    StagePanel(onDismiss, stringResource(R.string.settings_guide_source)) {
        StageField(url, { url = it }, Modifier.focusRequester(first), label = stringResource(R.string.settings_web_address),
            keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done))
        PanelButtons {
            JtvButton(stringResource(R.string.common_save), { onSave(url) }, Modifier.fillMaxWidth(), primary = true)
            JtvButton(stringResource(R.string.common_cancel), onDismiss, Modifier.fillMaxWidth())
        }
    }
}

/**
 * Opens by itself (on Home) once per app start when a newer version is out: Install, Later, or Ignore
 * (no popup for this version again; Settings → About still offers it).
 */
@Composable
internal fun UpdatePrompt(vm: com.fenyx.jtv.ui.main.MainViewModel) {
    val context = LocalContext.current
    val settings = remember { SettingsManager(context) }
    val scope = rememberCoroutineScope()
    val info by vm.updateInfo.collectAsState()
    val ignored by settings.ignoredUpdateFlow.collectAsState(initial = "")
    val downloading by vm.isDownloadingUpdate.collectAsState()
    val progress by vm.updateDownloadProgress.collectAsState()
    val done by vm.updateDownloadedBytes.collectAsState()
    val total by vm.updateTotalBytes.collectAsState()
    val error by vm.updateError.collectAsState()
    var closed by rememberSaveable { mutableStateOf(false) }
    val i = info
    // ignored == "" while DataStore loads, so an ignored version never flashes up.
    if (i == null || !i.isUpdateAvailable || closed || ignored == "" || ignored == i.versionName) return
    UpdateDialog(
        updateInfo = i, isDownloading = downloading, downloadProgress = progress,
        downloadedBytes = done, totalBytes = total, errorMessage = error,
        onDownloadAndInstall = { vm.downloadAndInstallUpdate(context) },
        onDismiss = { if (!downloading) closed = true },
        onIgnore = { scope.launch { settings.setIgnoredUpdate(i.versionName) }; closed = true },
    )
}

/**
 * GitHub release notes → plain text for the dialog: just the "What's new" / "New in …" section when
 * there is one (not the logo, install blurb or older betas), without markdown marks.
 */
internal fun releaseNotesText(md: String): String {
    val lines = md.lines()
    val start = lines.indexOfFirst { it.startsWith("## ") && (it.contains("New", true) || it.contains("What", true)) }
    val section = if (start < 0) lines else lines.drop(start + 1).takeWhile { !it.startsWith("## ") && it.trim() != "---" }
    return section.filterNot { it.trimStart().startsWith("<") }
        .joinToString("\n").replace(Regex("[*`]|^#+ ?|^> ?", RegexOption.MULTILINE), "").trim()
}

@Composable
private fun UpdateDialog(
    updateInfo: AppUpdateManager.UpdateInfo,
    isDownloading: Boolean,
    downloadProgress: Float,
    downloadedBytes: Long,
    totalBytes: Long,
    errorMessage: String?,
    onDownloadAndInstall: () -> Unit,
    onDismiss: () -> Unit,
    onIgnore: (() -> Unit)? = null,
) {
    val c = Jtv.colors
    val first = remember { FocusRequester() }
    FocusOnShow(first)
    val size = updateInfo.apkSize.takeIf { it > 0 }?.let {
        stringResource(R.string.settings_update_size, String.format(java.util.Locale.US, "%.1f MB", it / (1024.0 * 1024.0)))
    }
    StagePanel(onDismiss, stringResource(R.string.settings_update_title),
        listOfNotNull(stringResource(R.string.settings_update_version, updateInfo.versionName), size).joinToString("\n")) {
        // Buttons first: a long list of changes must never push Install off the screen.
        if (isDownloading) {
            val dlMb = String.format(java.util.Locale.US, "%.1f", downloadedBytes / (1024.0 * 1024.0))
            val totMb = if (totalBytes > 0) String.format(java.util.Locale.US, "%.1f MB", totalBytes / (1024.0 * 1024.0)) else ""
            Text(stringResource(R.string.settings_update_progress, (downloadProgress * 100).toInt(), dlMb, totMb), style = textStyle(15.sp), color = c.tx)
            Spacer(Modifier.height(8.dp))
            JtvProgress(downloadProgress.coerceIn(0f, 1f), height = 4.dp)
            Spacer(Modifier.height(8.dp))
            Text(stringResource(R.string.settings_update_wait), style = textStyle(14.sp), color = c.t2)
        } else {
            if (errorMessage != null) Text(errorMessage, style = textStyle(15.sp), color = c.error)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                JtvButton(stringResource(R.string.settings_update_install), onDownloadAndInstall, Modifier.fillMaxWidth().focusRequester(first), primary = true)
                JtvButton(stringResource(R.string.settings_update_later), onDismiss, Modifier.fillMaxWidth())
                onIgnore?.let { JtvButton(stringResource(R.string.settings_update_ignore), it, Modifier.fillMaxWidth()) }
            }
        }
        StageHeading(stringResource(R.string.settings_update_whats_new))
        Text(releaseNotesText(updateInfo.changelog).ifBlank { stringResource(R.string.settings_update_default_notes) }, style = textStyle(15.sp), color = c.t2)
    }
}
