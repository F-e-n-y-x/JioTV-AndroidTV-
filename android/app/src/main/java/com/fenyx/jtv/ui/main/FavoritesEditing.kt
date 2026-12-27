package com.fenyx.jtv.ui.main

import androidx.compose.foundation.layout.widthIn
import com.fenyx.jtv.ui.stage.*
import com.fenyx.jtv.data.shownNo
import com.fenyx.jtv.R
import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import com.fenyx.jtv.data.Channel
import com.fenyx.jtv.ui.components.JtvButton

/** One row in the channel options menu. [confirm] = ask this question before running it. */
data class ChannelAction(val label: String, val hint: String? = null, val confirm: String? = null, val run: () -> Unit)

/**
 * Channel options (hold OK / long-press / ⋮): watch, favourite and, inside Favourites, the reorder
 * tools. Focus lands on the first action. Destructive actions ask first (older users, single press).
 */
@Composable
fun ChannelActionsDialog(channel: Channel, actions: List<ChannelAction>, startWith: ChannelAction? = null, onDismiss: () -> Unit) {
    val firstFocus = remember { FocusRequester() }
    var confirming by remember { mutableStateOf(startWith) }
    // Asked again at the "Remove …?" step: its buttons replace the focused row.
    FocusOnShow(firstFocus, confirming)
    val ask = confirming
    StagePanel(
        onDismiss, listOfNotNull(channel.shownNo.takeIf { it > 0 }?.toString(), channel.name).joinToString("  "),
        ask?.confirm ?: groupLabel(channel.group),
        header = { BareLogo(channel.logoUrl, Modifier.height(44.dp).widthIn(max = 96.dp)) },
    ) {
        if (ask != null) PanelButtons {
            JtvButton(stringResource(R.string.home_yes_remove), { onDismiss(); ask.run() }, Modifier.fillMaxWidth(), primary = true)
            JtvButton(stringResource(R.string.common_cancel), { if (startWith != null) onDismiss() else confirming = null },
                Modifier.fillMaxWidth().focusRequester(firstFocus))
        } else Column(Modifier.hang()) {
            actions.forEachIndexed { i, action ->
                StageLine(
                    action.label, { if (action.confirm != null) confirming = action else { onDismiss(); action.run() } },
                    if (i == 0) Modifier.focusRequester(firstFocus) else Modifier, hint = action.hint,
                )
            }
        }
    }
}

/**
 * The menu opens while OK is still held (hold OK = options). Ignore OK until a FRESH press starts
 * inside the menu, so releasing the hold can't trigger "Watch" (or skip past "Move") by itself.
 */
@Composable
internal fun Modifier.ignoreHeldOk(): Modifier {
    val armed = remember { androidx.compose.runtime.mutableStateOf(false) }
    return this.onPreviewKeyEvent { e ->
        val ok = e.key == Key.DirectionCenter || e.key == Key.Enter || e.key == Key.NumPadEnter
        if (!ok) return@onPreviewKeyEvent false
        if (e.type == KeyEventType.KeyDown && e.nativeKeyEvent.repeatCount == 0) armed.value = true
        !armed.value
    }
}
