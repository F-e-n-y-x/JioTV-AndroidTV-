package com.fenyx.jtv.ui.settings

import com.fenyx.jtv.i18n.text
import com.fenyx.jtv.i18n.UiText
import com.fenyx.jtv.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.fenyx.jtv.sync.LanSync
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.stage.*
import com.fenyx.jtv.ui.components.JtvButton
import com.fenyx.jtv.ui.components.formatTime
import com.fenyx.jtv.ui.components.numberStyle
import com.fenyx.jtv.ui.components.textStyle
import kotlinx.coroutines.launch

/*
 * LAN sync screens: the pairing dialog another device triggers on this one, the "Sync with another
 * device" flow, and the device-name editor. Plain words, one question per step, focus on the first button.
 */

@Composable
internal fun kindLabel(kind: String) = stringResource(when (kind) { "tv" -> R.string.devices_kind_tv; "tablet" -> R.string.devices_kind_tablet; else -> R.string.devices_kind_phone })

/** One line under a paired device in Settings, e.g. "TV · On this Wi-Fi · Synced 2:45 PM". */
@Composable
internal fun pairedDeviceLine(d: LanSync.Device): String = listOfNotNull(
    kindLabel(d.kind),
    stringResource(if (d.reachable) R.string.devices_reachable else R.string.devices_not_reachable),
    d.lastSync.takeIf { it > 0 }?.let { stringResource(R.string.devices_synced, formatTime(it)) },
).joinToString(", ")

/**
 * Shown on THIS device when another one asks to pair: "Pair with <name>? Code 4821" and Cancel.
 * Lives at the app root (MainActivity) so it appears over any screen, the player included.
 */
@Composable
fun PairRequestHost() {
    val prompt by LanSync.pairPrompt.collectAsState()
    val p = prompt ?: return
    val c = Jtv.colors
    val first = remember { FocusRequester() }
    FocusOnShow(first, p.paired)
    val close = { LanSync.dismissPairPrompt() }
    if (!p.paired) StagePanel(close, stringResource(R.string.devices_pair_with, p.fromName), stringResource(R.string.devices_enter_code_on, p.fromName)) {
        Text(p.code.toCharArray().joinToString(" "), style = numberStyle(48.sp), color = c.tx)
        PanelButtons { JtvButton(stringResource(R.string.common_cancel), close, Modifier.fillMaxWidth().focusRequester(first)) }
    } else StagePanel(close, stringResource(R.string.devices_paired_with, p.fromName), stringResource(R.string.devices_paired_message)) {
        PanelButtons { JtvButton(stringResource(R.string.common_ok), close, Modifier.fillMaxWidth().focusRequester(first), primary = true) }
    }
}

private sealed interface PairStep {
    data object Pick : PairStep
    data class Asking(val d: LanSync.Device) : PairStep
    data class Code(val d: LanSync.Device, val requestId: String, val message: UiText? = null) : PairStep
    data class Combine(val name: String, val peerId: String) : PairStep
    data class Done(val title: UiText, val message: UiText) : PairStep
}

/** Settings → Devices → "Sync with another device": pick a device, type its code, combine favourites. */
@Composable
internal fun SyncWithDeviceDialog(onDismiss: () -> Unit) {
    val c = Jtv.colors
    val scope = rememberCoroutineScope()
    val devices by LanSync.devices.collectAsState()
    var step by remember { mutableStateOf<PairStep>(PairStep.Pick) }
    var busy by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    FocusOnShow(first, step::class)

    fun close() {
        (step as? PairStep.Code)?.let { LanSync.cancelPair(it.d.id, it.requestId) }
        onDismiss()
    }

    val wide = Modifier.fillMaxWidth()
    val s = step
    val (title, text) = when (s) {
        PairStep.Pick -> stringResource(R.string.settings_device_pair) to stringResource(R.string.devices_open_other)
        is PairStep.Asking -> stringResource(R.string.devices_asking, s.d.name) to stringResource(R.string.devices_code_appears)
        is PairStep.Code -> stringResource(R.string.devices_enter_code) to stringResource(R.string.devices_shown_on, s.d.name)
        is PairStep.Combine -> stringResource(R.string.devices_paired_with, s.name) to stringResource(R.string.devices_combine_question)
        is PairStep.Done -> s.title.text() to s.message.text()
    }
    StagePanel(::close, title, text) {
        when (s) {
            PairStep.Pick -> {
                val candidates = devices.filter { !it.paired }
                if (candidates.isEmpty()) Text(stringResource(R.string.devices_looking), style = textStyle(17.sp), color = c.tx)
                Column(Modifier.hang()) {
                    candidates.forEachIndexed { i, d ->
                        StageLine(d.name, {
                            step = PairStep.Asking(d)
                            scope.launch {
                                val id = LanSync.requestPair(d.id)
                                step = if (id != null) PairStep.Code(d, id)
                                else PairStep.Done(UiText.of(R.string.devices_cannot_reach, d.name), UiText.of(R.string.devices_cannot_reach_message))
                            }
                        }, if (i == 0) Modifier.focusRequester(first) else Modifier, hint = kindLabel(d.kind))
                    }
                }
                PanelButtons { JtvButton(stringResource(R.string.common_cancel), ::close, if (candidates.isEmpty()) wide.focusRequester(first) else wide) }
            }
            is PairStep.Asking -> PanelButtons { JtvButton(stringResource(R.string.common_cancel), ::close, wide.focusRequester(first)) }
            is PairStep.Code -> {
                var code by remember(s.requestId) { mutableStateOf("") }
                fun submit() {
                    if (code.length != 4 || busy) return
                    busy = true
                    scope.launch {
                        val r = LanSync.confirmPair(s.d.id, s.requestId, code)
                        busy = false
                        step = when (r) {
                            is LanSync.PairResult.Paired -> PairStep.Combine(r.peerName, r.peerId)
                            is LanSync.PairResult.WrongCode -> s.copy(message = UiText.of(R.string.devices_wrong_code_tries, UiText.of(R.string.devices_wrong_code),
                                UiText.plural(R.plurals.devices_tries_left, r.attemptsLeft)))
                            LanSync.PairResult.Cancelled -> PairStep.Done(UiText.of(R.string.devices_pairing_stopped), UiText.of(R.string.devices_pairing_stopped_message, s.d.name))
                            LanSync.PairResult.Failed -> PairStep.Done(UiText.of(R.string.devices_cannot_reach, s.d.name), UiText.of(R.string.devices_cannot_reach_message))
                        }
                        if (r is LanSync.PairResult.WrongCode) code = ""
                    }
                }
                StageField(
                    code, { v -> code = v.filter(Char::isDigit).take(4); if (code.length == 4) submit() }, Modifier.focusRequester(first),
                    keyboard = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                    actions = KeyboardActions(onDone = { submit() }), style = numberStyle(28.sp),
                )
                s.message?.let { Text(it.text(), style = textStyle(15.sp), color = c.error, modifier = Modifier.padding(top = 8.dp)) }
                PanelButtons {
                    JtvButton(stringResource(if (busy) R.string.devices_checking else R.string.devices_pair), ::submit, wide, primary = true)
                    JtvButton(stringResource(R.string.common_cancel), ::close, wide)
                }
            }
            is PairStep.Combine -> PanelButtons {
                JtvButton(stringResource(if (busy) R.string.devices_combining else R.string.devices_combine), {
                    if (!busy) {
                        busy = true
                        scope.launch {
                            val ok = LanSync.combineFavorites(s.peerId)
                            busy = false
                            step = if (ok) PairStep.Done(UiText.of(R.string.devices_combined), UiText.of(R.string.devices_combined_message, s.name))
                            else PairStep.Done(UiText.of(R.string.devices_combine_failed), UiText.of(R.string.devices_combine_failed_message))
                        }
                    }
                }, wide.focusRequester(first), primary = true)
                JtvButton(stringResource(R.string.devices_not_now), onDismiss, wide)
            }
            is PairStep.Done -> PanelButtons { JtvButton(stringResource(R.string.common_ok), onDismiss, wide.focusRequester(first), primary = true) }
        }
    }
}

/** "This device's name": what other devices see in their lists. */
@Composable
internal fun DeviceNameDialog(initial: String, onSave: (String) -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf(initial) }
    val field = remember { FocusRequester() }
    LaunchedEffect(Unit) { withFrameNanos { }; runCatching { field.requestFocus() } }
    StagePanel(onDismiss, stringResource(R.string.settings_device_name), stringResource(R.string.devices_name_hint)) {
        StageField(name, { name = it.take(40) }, Modifier.focusRequester(field),
            keyboard = KeyboardOptions(imeAction = ImeAction.Done), actions = KeyboardActions(onDone = { onSave(name) }))
        PanelButtons {
            JtvButton(stringResource(R.string.common_save), { onSave(name) }, Modifier.fillMaxWidth(), primary = true)
            JtvButton(stringResource(R.string.common_cancel), onDismiss, Modifier.fillMaxWidth())
        }
    }
}
