package com.fenyx.jtv.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.fenyx.jtv.R
import com.fenyx.jtv.data.Playlist
import com.fenyx.jtv.sync.PlaylistWebSetup
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.components.JtvButton
import com.fenyx.jtv.ui.components.textStyle
import com.fenyx.jtv.ui.main.SegmentToggle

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
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }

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

    DialogPanel(onDismiss, width = 600.dp) {
        Text(stringResource(if (initial == null) R.string.playlist_add_title else R.string.playlist_edit_title), style = textStyle(24.sp, FontWeight.Bold), color = c.tx)
        Spacer(Modifier.height(16.dp))
        PlField(stringResource(R.string.playlist_name), name, { name = it }, Modifier.focusRequester(first))
        Spacer(Modifier.height(14.dp))
        SegmentToggle(
            listOf(Playlist.M3U to stringResource(R.string.playlist_kind_m3u), Playlist.XTREAM to stringResource(R.string.playlist_kind_xtream)),
            kind, { kind = it },
        )
        Spacer(Modifier.height(10.dp))
        if (kind == Playlist.M3U) {
            PlField(stringResource(R.string.playlist_link), url, { url = it })
        } else {
            PlField(stringResource(R.string.playlist_server), server, { server = it })
            PlField(stringResource(R.string.playlist_user), user, { user = it })
            PlField(stringResource(R.string.playlist_pass), pass, { pass = it }, password = true)
            Spacer(Modifier.height(10.dp))
            SegmentToggle(
                listOf("ts" to stringResource(R.string.playlist_format_ts), "m3u8" to stringResource(R.string.playlist_format_hls)),
                format, { format = it },
            )
        }
        PlField(stringResource(R.string.playlist_user_agent), userAgent, { userAgent = it })
        problem?.let {
            Spacer(Modifier.height(10.dp))
            Text(stringResource(problemText(it)), style = textStyle(15.sp, FontWeight.SemiBold), color = c.error)
        }
        Spacer(Modifier.height(22.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            JtvButton(stringResource(R.string.common_cancel), onDismiss, fontSize = 18.sp)
            JtvButton(stringResource(R.string.common_save), {
                val p = build()
                problem = Playlist.problem(p)
                if (problem == null) onSave(p)
            }, primary = true, fontSize = 18.sp)
        }
        if (initial != null) {
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                JtvButton(stringResource(if (initial.enabled) R.string.playlist_turn_off else R.string.playlist_turn_on), {
                    val p = build(enabled = !initial.enabled)
                    // Turning off never needs valid fields; turning on does.
                    problem = if (p.enabled) Playlist.problem(p) else null
                    if (problem == null) onSave(p)
                }, fontSize = 16.sp)
                if (onRemove != null) JtvButton(stringResource(R.string.playlist_remove), { confirmRemove = true }, fontSize = 16.sp)
            }
        }
    }
}

private fun problemText(p: Playlist.Problem) = when (p) {
    Playlist.Problem.NAME -> R.string.playlist_problem_name
    Playlist.Problem.LINK -> R.string.playlist_problem_link
    Playlist.Problem.SERVER -> R.string.playlist_problem_server
    Playlist.Problem.LOGIN -> R.string.playlist_problem_login
}

@Composable
private fun PlField(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier, password: Boolean = false) {
    val c = Jtv.colors
    var focused by remember { mutableStateOf(false) }
    Text(label, style = textStyle(15.sp, FontWeight.SemiBold), color = c.t2, modifier = Modifier.padding(top = 8.dp, bottom = 4.dp))
    Box(
        Modifier.fillMaxWidth().heightIn(min = 50.dp)
            .background(c.bg, RoundedCornerShape(8.dp))
            .border(if (focused) 2.dp else 1.dp, if (focused) c.acc else c.line, RoundedCornerShape(8.dp))
            .padding(horizontal = 14.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        BasicTextField(
            value = value,
            onValueChange = onChange,
            modifier = modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused },
            textStyle = textStyle(18.sp).copy(color = c.tx),
            cursorBrush = SolidColor(c.acc),
            singleLine = true,
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        )
    }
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
    DialogPanel(onDismiss, width = 620.dp) {
        Text(stringResource(R.string.playlist_web_title), style = textStyle(24.sp, FontWeight.Bold), color = c.tx)
        Spacer(Modifier.height(12.dp))
        when {
            st.stoppedReason == PlaylistWebSetup.Reason.WRONG_CODES ->
                Text(stringResource(R.string.playlist_web_wrong_codes), style = textStyle(17.sp), color = c.error)
            st.stoppedReason == PlaylistWebSetup.Reason.TIMEOUT ->
                Text(stringResource(R.string.playlist_web_timeout), style = textStyle(17.sp), color = c.t2)
            !st.running || st.address == null ->
                Text(stringResource(R.string.playlist_web_no_network), style = textStyle(17.sp), color = c.error)
            else -> {
                Text(stringResource(R.string.playlist_web_step1), style = textStyle(17.sp), color = c.t2)
                Spacer(Modifier.height(6.dp))
                Text(st.address!!, style = textStyle(30.sp, FontWeight.Bold), color = c.acc)
                Spacer(Modifier.height(16.dp))
                Text(stringResource(R.string.playlist_web_step2), style = textStyle(17.sp), color = c.t2)
                Spacer(Modifier.height(6.dp))
                Text(st.code, style = textStyle(40.sp, FontWeight.Bold), color = c.tx)
                st.added?.let {
                    Spacer(Modifier.height(16.dp))
                    Text(stringResource(R.string.playlist_web_added, it), style = textStyle(18.sp, FontWeight.SemiBold), color = c.acc)
                }
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.playlist_web_note), style = textStyle(15.sp), color = c.t3)
            }
        }
        Spacer(Modifier.height(20.dp))
        JtvButton(stringResource(R.string.common_done), onDismiss, primary = true, fontSize = 18.sp)
    }
}
