package com.fenyx.jtv.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.fenyx.jtv.R
import com.fenyx.jtv.data.CustomPlaylist
import com.fenyx.jtv.data.Playlist
import com.fenyx.jtv.data.PlaylistGuide
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.components.JtvButton
import com.fenyx.jtv.ui.components.formatDay
import com.fenyx.jtv.ui.components.formatTime
import com.fenyx.jtv.ui.components.textStyle
import com.fenyx.jtv.ui.main.MainViewModel
import com.fenyx.jtv.ui.main.PhoneTab
import com.fenyx.jtv.ui.stage.*

private enum class Ask { None, Edit, Guide, Shift, Reload, Remove }

/**
 * Settings → Playlists → one playlist: how it is doing (channels, last download, what went wrong, an Xtream
 * login's end date) and everything that can be set for it alone. Changes are saved at once.
 */
@Composable
internal fun PlaylistScreen(
    modifier: Modifier, p: Playlist, vm: MainViewModel, guideOn: Boolean,
    onTab: ((PhoneTab) -> Unit)?, onRemove: () -> Unit, onClose: () -> Unit,
) {
    val c = Jtv.colors
    val context = LocalContext.current
    val counts by CustomPlaylist.counts.collectAsState()
    val problems by CustomPlaylist.problems.collectAsState()
    val guides by CustomPlaylist.guides.collectAsState()
    val loading by vm.playlistsLoading.collectAsState()
    val count = counts[p.id]
    val source = guides[p.id]
    var ask by remember { mutableStateOf(Ask.None) }
    var groupsOpen by rememberSaveable { mutableStateOf(false) }
    val focus = remember { HashMap<String, FocusRequester>() }
    var focusKey by remember { mutableStateOf("on") }

    // Read again after every load: the numbers above change with it.
    val groups = remember(count, loading, p.id) { CustomPlaylist.groups(p.id) }
    val updated = remember(count, loading, p) { CustomPlaylist.updatedAt(context, p) }
    val account by produceState<CustomPlaylist.Account?>(null, p.server, p.user, p.pass, p.enabled) { value = if (p.enabled) CustomPlaylist.account(p) else null }
    // null while it is being downloaded and matched (a country-wide guide can take a minute).
    val guide by produceState<PlaylistGuide.Check?>(null, source, count, loading, guideOn) {
        value = null
        if (guideOn && source != null && !loading) value = PlaylistGuide.check(context, p.id)
    }

    if (groupsOpen) {
        PlaylistGroupsScreen(modifier, p, groups, onTab, onSave = vm::updatePlaylist, onClose = { groupsOpen = false; focusKey = "groups" })
        return
    }
    val tv = Jtv.isTv
    LaunchedEffect(groupsOpen) {
        if (!tv) return@LaunchedEffect
        androidx.compose.runtime.withFrameNanos { }
        runCatching { focus[focusKey]?.requestFocus() }
    }
    BackHandler { onClose() }

    val kind = stringResource(if (p.isXtream) R.string.playlist_kind_xtream else R.string.playlist_kind_m3u)
    StageSubPage(modifier, p.name, kind + p.hostLabel().takeIf { it.isNotBlank() }?.let { ", $it" }.orEmpty(), onTab, onClose, side = {
        Column(Modifier.padding(top = 12.dp)) {
            @Composable fun line(text: String, bad: Boolean = false) =
                Text(text, style = textStyle(15.sp, if (bad) FontWeight.Medium else FontWeight.Normal), color = if (bad) c.error else c.t2, modifier = Modifier.padding(top = 6.dp))
            line(playlistStatus(p, count, loading))
            if (p.enabled) problems[p.id]?.let { line(stringResource(loadProblemText(it)), bad = true) }
            updated?.let { line(stringResource(R.string.playlist_updated, "${formatDay(it)}, ${formatTime(it)}")) }
            account?.let { a ->
                if (!a.active) line(stringResource(R.string.playlist_account_ended), bad = true)
                else if (a.expiresAt > 0) line(stringResource(R.string.playlist_account_until, java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(a.expiresAt))))
                if (a.maxConnections > 0) line(stringResource(R.string.playlist_account_connections, a.connections.coerceAtLeast(0), a.maxConnections))
            }
        }
    }) { m ->
        @Composable fun row(key: String, label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, value: String = "", hint: String? = null, on: Boolean? = null, more: Boolean = false, destructive: Boolean = false, onClick: () -> Unit) =
            StageLine(label, { focusKey = key; onClick() }, Modifier.focusRequester(focus.focusFor(key)), value = value, hint = hint, icon = icon, on = on, more = more, destructive = destructive)
        LazyColumn(m.hang().fadeEdges(), contentPadding = PaddingValues(bottom = 40.dp)) {
            item { row("on", stringResource(R.string.playlist_use), StageIcons.PlaylistPlay, on = p.enabled) {
                // On again without a password (after a restored backup): ask for it instead.
                if (!p.enabled && Playlist.problem(p) != null) ask = Ask.Edit else vm.updatePlaylist(p.copy(enabled = !p.enabled))
            } }
            item { row("edit", stringResource(if (p.isXtream) R.string.playlist_edit_login else R.string.playlist_edit_link), StageIcons.Link, more = true) { ask = Ask.Edit } }
            if (p.enabled) item { row("now", stringResource(R.string.playlist_reload_now), StageIcons.Refresh, value = if (loading) stringResource(R.string.custom_playlist_loading) else "") { if (!loading) vm.reloadPlaylist(p) } }
            if (p.enabled && groups.isNotEmpty()) item {
                val hidden = groups.count { it.first in p.hiddenGroups }
                row("groups", stringResource(R.string.playlist_groups), StageIcons.Category, more = true, hint = stringResource(R.string.playlist_groups_desc),
                    value = if (hidden == 0) stringResource(R.string.categories_all_shown) else stringResource(R.string.categories_n_hidden, hidden)) { groupsOpen = true }
            }
            item {
                val g = guide
                row("guide", stringResource(R.string.playlist_guide), StageIcons.CalendarToday, more = true,
                    value = when {
                        !p.enabled || !guideOn || source == null -> ""
                        g == null -> stringResource(R.string.playlist_guide_checking)
                        g.matched == 0 && g.failed -> stringResource(R.string.playlist_failed_short)
                        else -> stringResource(R.string.playlist_guide_matched, g.matched, g.total)
                    },
                    hint = when {
                        !guideOn -> stringResource(R.string.playlist_guide_off)
                        p.guideLinks.isNotEmpty() -> p.guideLinks.joinToString(", ") { l -> runCatching { java.net.URI(l).host }.getOrNull().orEmpty() }
                        source != null -> source.urls.mapNotNull { l -> runCatching { java.net.URI(l).host }.getOrNull() }.distinct().joinToString(", ")
                            .let { hosts -> stringResource(R.string.playlist_guide_own) + if (hosts.isEmpty()) "" else ", $hosts" }
                        else -> stringResource(R.string.playlist_guide_none)
                    }) { ask = Ask.Guide }
            }
            if (source != null || p.guideLinks.isNotEmpty()) item { row("shift", stringResource(R.string.playlist_shift), StageIcons.SwapHoriz, value = shiftLabel(p.guideShiftMin), hint = stringResource(R.string.playlist_shift_desc), more = true) { ask = Ask.Shift } }
            item { row("every", stringResource(R.string.playlist_reload_one), StageIcons.Autorenew, value = reloadLabel(p.reloadMin), more = true) { ask = Ask.Reload } }
            item { row("remove", stringResource(R.string.playlist_remove), StageIcons.Logout, destructive = true) { ask = Ask.Remove } }
        }
    }

    val close = { ask = Ask.None }
    when (ask) {
        Ask.None -> {}
        Ask.Edit -> PlaylistDialog(p, p.block, onSave = { vm.updatePlaylist(if (p.needsPassword) it.copy(enabled = true) else it); close() }, onDismiss = close)
        Ask.Guide -> GuideLinkDialog(p, own = if (p.guideLinks.isEmpty() && !p.isXtream) source?.urls.orEmpty() else emptyList(), onSave = { vm.updatePlaylist(it); close() }, onDismiss = close)
        Ask.Shift -> PickerDialog(stringResource(R.string.playlist_shift), (-Playlist.MAX_SHIFT_MIN..Playlist.MAX_SHIFT_MIN step 30).map { it.toString() to shiftLabel(it) }, p.guideShiftMin.toString(),
            onSelect = { vm.updatePlaylist(p.copy(guideShiftMin = it.toInt())); close() }, onDismiss = close, text = stringResource(R.string.playlist_shift_long))
        Ask.Reload -> PickerDialog(stringResource(R.string.playlist_reload_one), (listOf(0) + Playlist.RELOAD_CHOICES_MIN).map { it.toString() to reloadLabel(it) }, p.reloadMin.toString(),
            onSelect = { vm.updatePlaylist(p.copy(reloadMin = it.toInt())); close() }, onDismiss = close)
        Ask.Remove -> ConfirmDialog(title = stringResource(R.string.playlist_remove_title, p.name), message = stringResource(R.string.playlist_remove_message),
            confirm = stringResource(R.string.playlist_remove), onConfirm = onRemove, onDismiss = close)
    }
}

/** The playlist's groups, each with a switch. Saved a moment after the last change, and on leaving. */
@Composable
private fun PlaylistGroupsScreen(modifier: Modifier, p: Playlist, groups: List<Pair<String, Int>>, onTab: ((PhoneTab) -> Unit)?, onSave: (Playlist) -> Unit, onClose: () -> Unit) {
    var hidden by remember { mutableStateOf(p.hiddenGroups) }
    val latest = androidx.compose.runtime.rememberUpdatedState(p)
    // Each save rebuilds the channel list, so quick presses are gathered first.
    LaunchedEffect(hidden) { kotlinx.coroutines.delay(1_500); onSave(latest.value.copy(hiddenGroups = hidden)) }
    androidx.compose.runtime.DisposableEffect(Unit) { onDispose { onSave(latest.value.copy(hiddenGroups = hidden)) } }
    val first = remember { FocusRequester() }
    FocusOnShow(first)
    BackHandler { onClose() }
    StageSubPage(modifier, stringResource(R.string.playlist_groups), stringResource(R.string.playlist_groups_long, p.name), onTab, onClose) { m ->
        LazyColumn(m.hang().fadeEdges(), contentPadding = PaddingValues(bottom = 40.dp)) {
            item {
                val none = groups.none { it.first in hidden }
                StageLine(stringResource(if (none) R.string.playlist_groups_hide_all else R.string.playlist_groups_show_all),
                    { hidden = if (none) groups.mapTo(LinkedHashSet()) { it.first } else emptySet() }, Modifier.focusRequester(first))
            }
            items(groups, key = { it.first }) { (name, n) ->
                StageLine(name, { hidden = if (name in hidden) hidden - name else hidden + name }, on = name !in hidden,
                    hint = pluralStringResource(R.plurals.custom_playlist_count, n, n))
            }
        }
    }
}

/** The guide link on its own, filled with the one the playlist names ([own]); that one or none = follow the playlist. */
@Composable
private fun GuideLinkDialog(p: Playlist, own: List<String>, onSave: (Playlist) -> Unit, onDismiss: () -> Unit) {
    var link by remember { mutableStateOf(p.guideLinks.ifEmpty { own }.joinToString(" ")) }
    var bad by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { androidx.compose.runtime.withFrameNanos { }; runCatching { first.requestFocus() } }
    StagePanel(onDismiss, stringResource(R.string.playlist_guide), stringResource(R.string.playlist_guide_long)) {
        StageField(link, { link = it; bad = false }, Modifier.focusRequester(first), label = stringResource(R.string.playlist_guide_link),
            keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done))
        if (bad) Text(stringResource(R.string.playlist_problem_guide), style = textStyle(15.sp, FontWeight.Medium), color = Jtv.colors.error, modifier = Modifier.padding(top = 10.dp))
        PanelButtons {
            JtvButton(stringResource(R.string.common_save), {
                val new = p.copy(guide = Playlist.splitLinks(link).let { if (it == own) "" else it.joinToString("\n") })
                bad = Playlist.badGuide(new)
                if (!bad) onSave(new)
            }, Modifier.fillMaxWidth(), primary = true)
            JtvButton(stringResource(R.string.common_cancel), onDismiss, Modifier.fillMaxWidth())
        }
    }
}

/** "+1:30", "-5:00"; 0 = "None". */
@Composable
private fun shiftLabel(min: Int): String = if (min == 0) stringResource(R.string.playlist_shift_none)
    else "%s%d:%02d".format(java.util.Locale.ROOT, if (min < 0) "\u2212" else "+", kotlin.math.abs(min) / 60, kotlin.math.abs(min) % 60)

@Composable
private fun reloadLabel(min: Int): String = stringResource(when (min) {
    30 -> R.string.playlist_reload_30m
    60 -> R.string.playlist_reload_1h
    180 -> R.string.playlist_reload_3h
    360 -> R.string.playlist_reload_6h
    720 -> R.string.playlist_reload_12h
    1440 -> R.string.playlist_reload_24h
    Playlist.RELOAD_NEVER -> R.string.playlist_reload_never
    else -> R.string.playlist_reload_same
})

private fun loadProblemText(p: CustomPlaylist.LoadProblem) = when (p) {
    CustomPlaylist.LoadProblem.UNREACHABLE -> R.string.playlist_load_unreachable
    CustomPlaylist.LoadProblem.REFUSED -> R.string.playlist_load_refused
    CustomPlaylist.LoadProblem.NOT_FOUND -> R.string.playlist_load_not_found
    CustomPlaylist.LoadProblem.SERVER_ERROR -> R.string.playlist_load_server
    CustomPlaylist.LoadProblem.NOT_A_PLAYLIST -> R.string.playlist_load_not_playlist
    CustomPlaylist.LoadProblem.LOGIN -> R.string.playlist_load_login
}
