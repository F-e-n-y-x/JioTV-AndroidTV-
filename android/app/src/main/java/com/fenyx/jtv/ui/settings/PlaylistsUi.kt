package com.fenyx.jtv.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.fenyx.jtv.R
import com.fenyx.jtv.data.Playlist
import com.fenyx.jtv.sync.PlaylistWebSetup
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.components.JtvButton
import com.fenyx.jtv.ui.components.textStyle
import com.fenyx.jtv.ui.stage.*

/** Settings → Playlists: what a playlist row says on its right. */
@Composable
internal fun playlistStatus(p: Playlist, count: Int?, loading: Boolean): String = when {
    !p.enabled -> stringResource(R.string.playlist_off)
    p.needsPassword -> stringResource(R.string.playlist_needs_password)
    loading && count == null -> stringResource(R.string.custom_playlist_loading)
    count == null -> ""
    count < 0 -> stringResource(R.string.playlist_failed_short)
    else -> androidx.compose.ui.res.pluralStringResource(R.plurals.custom_playlist_count, count, count)
}

/**
 * Add ([initial] = null) or edit a playlist on the TV: name, M3U link or Xtream login. [block] is the
 * number block a new playlist gets. Edit also offers turning it off/on and removing it.
 */
@Composable
internal fun PlaylistDialog(
    initial: Playlist?,
    block: Int,
    onSave: (Playlist) -> Unit,
    onRemove: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val c = Jtv.colors
    var name by remember { mutableStateOf(initial?.name.orEmpty()) }
    var kind by remember { mutableStateOf(initial?.kind ?: Playlist.M3U) }
    var url by remember { mutableStateOf(initial?.url.orEmpty()) }
    var server by remember { mutableStateOf(initial?.server.orEmpty()) }
    var user by remember { mutableStateOf(initial?.user.orEmpty()) }
    var pass by remember { mutableStateOf(initial?.pass.orEmpty()) }
    var format by remember { mutableStateOf(initial?.format ?: "ts") }
    var userAgent by remember { mutableStateOf(initial?.userAgent.orEmpty()) }
    var problem by remember { mutableStateOf<Playlist.Problem?>(null) }
    var confirmRemove by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { androidx.compose.runtime.withFrameNanos { }; runCatching { first.requestFocus() } }
    val next = KeyboardOptions(imeAction = ImeAction.Next)
    val web = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next)

    fun build(enabled: Boolean = initial?.enabled ?: true) = (initial ?: Playlist(id = Playlist.newId(), name = "", block = block)).copy(
        name = name.trim().take(40), kind = kind,
        url = if (kind == Playlist.M3U) url.trim() else "",
        server = if (kind == Playlist.XTREAM) server.trim() else "",
        user = if (kind == Playlist.XTREAM) user.trim() else "",
        pass = if (kind == Playlist.XTREAM) pass else "",
        format = format, enabled = enabled, userAgent = Playlist.cleanHeader(userAgent),
    )

    if (confirmRemove && onRemove != null) {
        ConfirmDialog(
            title = stringResource(R.string.playlist_remove_title, initial?.name.orEmpty()),
            message = stringResource(R.string.playlist_remove_message),
            confirm = stringResource(R.string.playlist_remove),
            onConfirm = onRemove,
            onDismiss = { confirmRemove = false },
        )
        return
    }

    StagePanel(onDismiss, stringResource(if (initial == null) R.string.playlist_add_title else R.string.playlist_edit_title)) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            StageField(name, { name = it }, Modifier.focusRequester(first), label = stringResource(R.string.playlist_name), openKeyboard = initial == null, keyboard = next)
            StageChoice(
                listOf(Playlist.M3U to stringResource(R.string.playlist_kind_m3u), Playlist.XTREAM to stringResource(R.string.playlist_kind_xtream)),
                kind, { kind = it },
            )
            if (kind == Playlist.M3U) {
                StageField(url, { url = it }, label = stringResource(R.string.playlist_link), keyboard = web)
            } else {
                StageField(server, { server = it }, label = stringResource(R.string.playlist_server), keyboard = web)
                StageField(user, { user = it }, label = stringResource(R.string.playlist_user), keyboard = next)
                StageField(pass, { pass = it }, label = stringResource(R.string.playlist_pass), password = true)
                StageChoice(
                    listOf("ts" to stringResource(R.string.playlist_format_ts), "m3u8" to stringResource(R.string.playlist_format_hls)),
                    format, { format = it },
                )
            }
            StageField(userAgent, { userAgent = it }, label = stringResource(R.string.playlist_user_agent), keyboard = next)
            problem?.let { Text(stringResource(problemText(it)), style = textStyle(15.sp, FontWeight.Medium), color = c.error) }
        }
        PanelButtons {
            JtvButton(stringResource(R.string.common_save), {
                val p = build()
                problem = Playlist.problem(p)
                if (problem == null) onSave(p)
            }, Modifier.fillMaxWidth(), primary = true)
            if (initial != null) {
                JtvButton(stringResource(if (initial.enabled) R.string.playlist_turn_off else R.string.playlist_turn_on), {
                    val p = build(enabled = !initial.enabled)
                    // Turning off never needs valid fields; turning on does.
                    problem = if (p.enabled) Playlist.problem(p) else null
                    if (problem == null) onSave(p)
                }, Modifier.fillMaxWidth())
                if (onRemove != null) JtvButton(stringResource(R.string.playlist_remove), { confirmRemove = true }, Modifier.fillMaxWidth())
            }
            JtvButton(stringResource(R.string.common_cancel), onDismiss, Modifier.fillMaxWidth())
        }
    }
}

private fun problemText(p: Playlist.Problem) = when (p) {
    Playlist.Problem.NAME -> R.string.playlist_problem_name
    Playlist.Problem.LINK -> R.string.playlist_problem_link
    Playlist.Problem.SERVER -> R.string.playlist_problem_server
    Playlist.Problem.LOGIN -> R.string.playlist_problem_login
}

/**
 * "Add from phone or PC": runs [PlaylistWebSetup] while open and shows its address and code. Stops
 * when closed. A playlist added from the page is saved straight away (MainViewModel loads it).
 */
@Composable
internal fun WebSetupDialog(onDismiss: () -> Unit) {
    val c = Jtv.colors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val st by PlaylistWebSetup.state.collectAsState()
    DisposableEffect(Unit) {
        PlaylistWebSetup.start(context, scope)
        onDispose { PlaylistWebSetup.stop() }
    }
    val done = remember { FocusRequester() }
    FocusOnShow(done)
    val stopped = st.stoppedReason != null || !st.running || st.address == null
    StagePanel(onDismiss, stringResource(R.string.playlist_web_title), if (stopped) null else stringResource(R.string.playlist_web_note)) {
        when {
            st.stoppedReason == PlaylistWebSetup.Reason.WRONG_CODES -> Text(stringResource(R.string.playlist_web_wrong_codes), style = textStyle(17.sp), color = c.error)
            st.stoppedReason == PlaylistWebSetup.Reason.TIMEOUT -> Text(stringResource(R.string.playlist_web_timeout), style = textStyle(17.sp), color = c.t2)
            stopped -> Text(stringResource(R.string.playlist_web_no_network), style = textStyle(17.sp), color = c.error)
            else -> {
                Text(stringResource(R.string.playlist_web_step1), style = textStyle(15.sp), color = c.t2)
                Text(st.address!!, style = textStyle(24.sp, FontWeight.Bold), color = c.tx, modifier = Modifier.padding(top = 4.dp, bottom = 18.dp))
                Text(stringResource(R.string.playlist_web_step2), style = textStyle(15.sp), color = c.t2)
                Text(st.code, style = com.fenyx.jtv.ui.components.numberStyle(44.sp), color = c.tx, modifier = Modifier.padding(top = 4.dp))
                st.added?.let { Text(stringResource(R.string.playlist_web_added, it), style = textStyle(17.sp, FontWeight.SemiBold), color = c.tx, modifier = Modifier.padding(top = 16.dp)) }
            }
        }
        PanelButtons { JtvButton(stringResource(R.string.common_done), onDismiss, Modifier.fillMaxWidth().focusRequester(done), primary = true) }
    }
}
