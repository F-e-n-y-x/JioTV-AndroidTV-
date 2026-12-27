package com.fenyx.jtv.ui.settings

import com.fenyx.jtv.i18n.text
import com.fenyx.jtv.i18n.UiText
import com.fenyx.jtv.R
import androidx.compose.ui.res.stringResource
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.fenyx.jtv.data.AssignResult
import com.fenyx.jtv.data.KeySpec
import com.fenyx.jtv.data.RemoteAction
import com.fenyx.jtv.data.RemoteKeyMap
import com.fenyx.jtv.data.RemoteKeys
import com.fenyx.jtv.data.RemoteProfile
import com.fenyx.jtv.data.SettingsManager
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.stage.*
import com.fenyx.jtv.ui.components.JtvButton
import com.fenyx.jtv.ui.components.textStyle
import kotlinx.coroutines.launch

/** Who sees "Remote buttons": TV, or a phone/tablet with a hardware keyboard or D-pad attached. */
@Composable
internal fun remoteButtonsAvailable(): Boolean {
    if (Jtv.isTv) return true
    val cfg = androidx.compose.ui.platform.LocalConfiguration.current
    return cfg.keyboard != android.content.res.Configuration.KEYBOARD_NOKEYS ||
        cfg.navigation == android.content.res.Configuration.NAVIGATION_DPAD
}

/** Value shown on the Settings row. */
@Composable
internal fun remoteProfileLabel(map: RemoteKeyMap): String =
    stringResource(map.matchingProfile()?.labelRes ?: R.string.remote_custom)

private sealed interface RemoteSheet {
    data object None : RemoteSheet
    data object Profile : RemoteSheet
    data object Reset : RemoteSheet
    data class Capture(val action: RemoteAction, val note: UiText? = null) : RemoteSheet
    data class Replace(val action: RemoteAction, val spec: KeySpec, val owner: RemoteAction) : RemoteSheet
}

/**
 * Settings → Remote buttons (INTERACTION.md §6). Drawn in place of the settings list; Back returns.
 * Rows: the remote type (one-step profiles), reset, then every action with its current buttons.
 */
@Composable
internal fun RemoteButtonsScreen(modifier: Modifier, onTab: ((com.fenyx.jtv.ui.main.PhoneTab) -> Unit)?, onClose: () -> Unit) {
    val context = LocalContext.current
    val settings = remember { SettingsManager(context) }
    val scope = rememberCoroutineScope()
    val map by settings.remoteKeyMapFlow.collectAsState(initial = RemoteKeys.Default)
    val upIsNext by settings.upIsNextChannelFlow.collectAsState(initial = true)
    var sheet by remember { mutableStateOf<RemoteSheet>(RemoteSheet.None) }
    val firstFocus = remember { FocusRequester() }
    FocusOnShow(firstFocus)

    BackHandler(enabled = sheet == RemoteSheet.None) { onClose() }

    fun save(m: RemoteKeyMap) = scope.launch {
        if (m.sameAs(RemoteKeys.Default)) settings.resetRemoteKeyMap() else settings.setRemoteKeyMap(m)
    }

    fun tryAssign(action: RemoteAction, spec: KeySpec) {
        when (val r = map.assign(action, spec)) {
            is AssignResult.Done -> { save(r.map); sheet = RemoteSheet.None }
            AssignResult.AlreadySet -> sheet = RemoteSheet.None
            is AssignResult.Conflict -> sheet = RemoteSheet.Replace(action, spec, r.owner)
            AssignResult.Locked -> sheet = RemoteSheet.Capture(action, UiText.of(R.string.remote_locked, spec.label))
            AssignResult.SystemKey -> sheet = RemoteSheet.Capture(action, UiText.of(R.string.remote_system, spec.label))
        }
    }

    StageSubPage(modifier, stringResource(R.string.settings_remote), stringResource(R.string.remote_intro), onTab, onClose) { m ->
        LazyColumn(m.hang().fadeEdges(), contentPadding = PaddingValues(bottom = 40.dp)) {
            item(key = "type", contentType = "row") {
                StageLine(stringResource(R.string.remote_type), { sheet = RemoteSheet.Profile }, Modifier.focusRequester(firstFocus),
                    value = remoteProfileLabel(map), hint = stringResource(R.string.remote_type_desc))
            }
            item(key = "reset", contentType = "row") {
                StageLine(stringResource(R.string.remote_reset), { sheet = RemoteSheet.Reset }, hint = stringResource(RemoteProfile.Standard.labelRes))
            }
            item(key = "up", contentType = "row") {
                StageLine(stringResource(R.string.remote_up_arrow), { scope.launch { settings.setUpIsNextChannel(!upIsNext) } },
                    value = stringResource(if (upIsNext) R.string.remote_up_next else R.string.remote_up_previous),
                    hint = stringResource(R.string.remote_up_arrow_desc))
            }
            item(key = "s:actions", contentType = "section") { StageHeading(stringResource(R.string.remote_section_actions), Modifier.padding(start = RowInset)) }
            // Two actions open the same Options panel: the second is listed only when it has a button.
            items(RemoteAction.entries.filter { it != RemoteAction.Options || map.keysFor(it).isNotEmpty() }, key = { it.id }, contentType = { "row" }) { a ->
                val keys = map.keysFor(a)
                StageLine(stringResource(a.labelRes), { sheet = RemoteSheet.Capture(a) },
                    value = if (keys.isEmpty()) stringResource(R.string.remote_not_set) else keys.map { it.label.text() }.joinToString(", "))
            }
            item(key = "note", contentType = "note") {
                Text(stringResource(R.string.remote_note), style = textStyle(14.sp), color = Jtv.colors.t2, modifier = Modifier.padding(horizontal = RowInset, vertical = 16.dp))
            }
        }
    }

    when (val s = sheet) {
        RemoteSheet.None -> Unit
        RemoteSheet.Profile -> PickerDialog(
            stringResource(R.string.remote_type),
            RemoteProfile.entries.map { it.id to stringResource(it.labelRes) },
            map.matchingProfile()?.id ?: "",
            onSelect = { id ->
                RemoteProfile.byId(id)?.let { save(RemoteKeys.profile(it)) }
                sheet = RemoteSheet.None
            },
            onDismiss = { sheet = RemoteSheet.None },
        )
        RemoteSheet.Reset -> ConfirmDialog(
            title = stringResource(R.string.remote_reset_title),
            message = stringResource(R.string.remote_reset_message),
            confirm = stringResource(R.string.remote_reset_confirm),
            onConfirm = { scope.launch { settings.resetRemoteKeyMap() }; sheet = RemoteSheet.None },
            onDismiss = { sheet = RemoteSheet.None },
        )
        is RemoteSheet.Capture -> CaptureDialog(
            action = s.action,
            current = map.keysFor(s.action),
            note = s.note,
            onKey = { spec -> tryAssign(s.action, spec) },
            onClear = { save(map.clear(s.action)); sheet = RemoteSheet.None },
            onDismiss = { sheet = RemoteSheet.None },
        )
        is RemoteSheet.Replace -> ConfirmDialog(
            title = stringResource(R.string.remote_replace_title, stringResource(s.owner.labelRes)),
            message = stringResource(R.string.remote_replace_message, s.spec.label.text(), stringResource(s.action.labelRes)),
            confirm = stringResource(R.string.remote_replace),
            onConfirm = {
                (map.assign(s.action, s.spec, replace = true) as? AssignResult.Done)?.let { save(it.map) }
                sheet = RemoteSheet.None
            },
            onDismiss = { sheet = RemoteSheet.None },
        )
    }
}

/**
 * "Press the button you want to use…". The next key press is recorded (key code, scan code as the
 * fallback); holding it past [RemoteKeys.HOLD_MS] records its hold slot. Back always cancels.
 * Taps on OK and the arrows still move between the dialog's own buttons (they can't be remapped);
 * holding them records "Hold OK" / "Hold Right arrow". Volume, Home and power pass to the system.
 */
@Composable
private fun CaptureDialog(
    action: RemoteAction,
    current: List<KeySpec>,
    note: UiText?,
    onKey: (KeySpec) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit,
) {
    val c = Jtv.colors
    val cancelFocus = remember { FocusRequester() }
    FocusOnShow(cancelFocus)
    var holding by remember { mutableStateOf<UiText?>(null) }
    // The key-down that started the current press (so a key-up alone, e.g. the OK that opened this, is ignored).
    var downCode by remember { mutableStateOf<Int?>(null) }
    // A hold is a press the remote auto-repeats while it's down. Timing the key-up alone isn't enough:
    // HDMI-CEC remotes deliver the release late, which made a plain OK on "Remove buttons" count as a
    // held OK and get captured instead of pressing the button.
    var repeated by remember { mutableStateOf(false) }

    StagePanel(onDismiss, stringResource(action.labelRes)) {
        Column(
            Modifier.onPreviewKeyEvent { e ->
                val n = e.nativeKeyEvent
                val code = n.keyCode
                val down = e.type == KeyEventType.KeyDown
                when {
                    RemoteKeys.isBack(code) -> { if (!down) onDismiss(); true }
                    RemoteKeys.isSystem(code) -> false
                    // OK and the arrows only move and press this dialog's buttons, never get recorded:
                    // HDMI-CEC remotes auto-repeat even short presses, so "is it a hold?" can't be told
                    // apart and pressing "Remove buttons" recorded OK instead. (Profiles still set hold-OK.)
                    RemoteKeys.isLockedTap(code) -> { downCode = null; holding = null; false }
                    down && n.repeatCount == 0 -> {
                        downCode = code
                        repeated = false
                        holding = null
                        // OK / arrows: let the tap move or press in this dialog.
                        !RemoteKeys.isLockedTap(code)
                    }
                    down -> {
                        if (downCode == code) {
                            repeated = true
                            holding = UiText.of(R.string.remote_holding, RemoteKeys.buttonLabel(code, n.scanCode))
                        }
                        // Held OK / arrows don't auto-repeat through the dialog's buttons.
                        true
                    }
                    else -> {
                        if (downCode != code) return@onPreviewKeyEvent !RemoteKeys.isLockedTap(code)
                        downCode = null
                        val hold = repeated
                        if (RemoteKeys.isLockedTap(code) && !hold) {
                            holding = null
                            false // a plain tap on OK / an arrow: the dialog's own buttons
                        } else {
                            onKey(KeySpec.of(code, n.scanCode, hold))
                            true
                        }
                    }
                }
            },
        ) {
            Text(stringResource(R.string.remote_press), style = textStyle(17.sp, FontWeight.SemiBold), color = c.tx)
            Spacer(Modifier.height(6.dp))
            Text(
                (holding ?: note)?.text() ?: stringResource(R.string.remote_hold_hint),
                style = textStyle(15.sp), color = if (holding != null) c.tx else c.t2,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                if (current.isEmpty()) stringResource(R.string.remote_no_button) else stringResource(R.string.remote_now, current.map { it.label.text() }.joinToString(", ")),
                style = textStyle(16.sp), color = c.t2,
            )
            PanelButtons {
                if (current.isNotEmpty()) JtvButton(stringResource(R.string.remote_remove), onClear, Modifier.fillMaxWidth())
                JtvButton(stringResource(R.string.common_cancel), onDismiss, Modifier.fillMaxWidth().focusRequester(cancelFocus))
            }
        }
    }
}
