package com.fenyx.jtv.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.fenyx.jtv.R
import com.fenyx.jtv.data.SettingsManager
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.stage.*
import com.fenyx.jtv.ui.main.Labels
import com.fenyx.jtv.ui.main.MainViewModel
import kotlinx.coroutines.launch

/**
 * Settings → Categories: every category with Shown / Hidden. OK (or tap) opens Show/Hide, Move up,
 * Move down, Move to top. "All channels" can't be hidden. Applies to Home, Guide and the player.
 */
@Composable
internal fun CategoriesScreen(modifier: Modifier, groups: List<String>, onTab: ((com.fenyx.jtv.ui.main.PhoneTab) -> Unit)?, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val settings = remember { SettingsManager(ctx) }
    val scope = rememberCoroutineScope()
    val prefs by settings.categoryPrefsFlow.collectAsState(initial = com.fenyx.jtv.data.CategoryPrefs())
    val all = remember(groups) { listOf(MainViewModel.GROUP_FAVORITES, MainViewModel.GROUP_RECENT, MainViewModel.GROUP_ALL) + groups }
    val rows = prefs.reorderAll(all)
    var picked by remember { mutableStateOf<String?>(null) }
    var focusKey by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    val tv = Jtv.isTv
    LaunchedEffect(focusKey, rows) {
        if (!tv) return@LaunchedEffect
        androidx.compose.runtime.withFrameNanos { }
        runCatching { focus.requestFocus() }
    }
    BackHandler(enabled = picked == null) { onClose() }

    val playlists by settings.playlistsFlow.collectAsState(initial = emptyList())
    fun label(key: String) = when (key) {
        MainViewModel.GROUP_FAVORITES -> ctx.getString(R.string.home_cat_favourites)
        MainViewModel.GROUP_RECENT -> ctx.getString(R.string.home_cat_recent)
        MainViewModel.GROUP_ALL -> ctx.getString(R.string.home_cat_all_channels)
        // A playlist's category says which playlist it is from ("Sports · My IPTV").
        else -> Labels.groupRes(key)?.let(ctx::getString) ?: com.fenyx.jtv.data.CustomPlaylist.playlistOfGroup(key)
            ?.let { id -> com.fenyx.jtv.data.CustomPlaylist.displayGroup(key) + (playlists.firstOrNull { it.id == id }?.let { ", " + it.name } ?: "") }
            ?: key
    }
    fun save(p: com.fenyx.jtv.data.CategoryPrefs) = scope.launch { settings.setCategoryPrefs(p) }

    StageSubPage(modifier, stringResource(R.string.settings_categories), stringResource(R.string.categories_intro), onTab, onClose) { m ->
        LazyColumn(m.hang().fadeEdges(), contentPadding = PaddingValues(bottom = 40.dp)) {
            itemsIndexed(rows, key = { _, k -> k }) { i, key ->
                val shown = key == MainViewModel.GROUP_ALL || key !in prefs.hidden
                StageLine(
                    "${i + 1}  ${label(key)}", { picked = key },
                    if (key == (focusKey ?: rows.firstOrNull())) Modifier.focusRequester(focus) else Modifier,
                    value = stringResource(if (shown) R.string.categories_shown else R.string.categories_hidden), more = true,
                )
            }
        }
    }

    val key = picked ?: return
    val hidden = key in prefs.hidden
    val options = buildList {
        if (key != MainViewModel.GROUP_ALL) add("toggle" to ctx.getString(if (hidden) R.string.categories_show else R.string.categories_hide))
        add("up" to ctx.getString(R.string.categories_move_up))
        add("down" to ctx.getString(R.string.categories_move_down))
        add("top" to ctx.getString(R.string.categories_move_top))
    }
    PickerDialog(label(key), options, "", // an action menu: nothing is "Selected", focus starts on the first
        onSelect = { v ->
            picked = null
            focusKey = key
            save(when (v) {
                "toggle" -> prefs.toggle(key)
                "up" -> prefs.move(all, key, -1)
                "down" -> prefs.move(all, key, 1)
                else -> prefs.move(all, key, null)
            })
        },
        onDismiss = { picked = null; focusKey = key })
}
