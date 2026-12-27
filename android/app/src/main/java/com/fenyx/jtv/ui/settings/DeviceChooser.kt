package com.fenyx.jtv.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.fenyx.jtv.R
import com.fenyx.jtv.theme.DeviceKind

/**
 * First start on a device that isn't certainly Android TV (#6): "What are you watching on?" with
 * TV / Phone / Tablet. The best guess has focus, so a remote user just presses OK.
 */
@Composable
fun DeviceChooser(onPick: (String) -> Unit) {
    val ctx = LocalContext.current
    val screen = androidx.compose.ui.platform.LocalConfiguration.current
    val guess = remember { if (DeviceKind.guessTv(ctx)) DeviceKind.TV else if (screen.smallestScreenWidthDp < 600) DeviceKind.PHONE else DeviceKind.TABLET }
    val focus = remember { FocusRequester() }
    com.fenyx.jtv.ui.stage.FocusOnShow(focus)
    com.fenyx.jtv.ui.stage.StageEntry(stringResource(R.string.device_question), stringResource(R.string.device_question_desc)) {
        listOf(DeviceKind.TV to R.string.device_tv, DeviceKind.PHONE to R.string.device_phone, DeviceKind.TABLET to R.string.device_tablet)
            .forEach { (type, label) ->
                com.fenyx.jtv.ui.stage.StageLine(stringResource(label), { onPick(type) }, if (type == guess) Modifier.focusRequester(focus) else Modifier)
            }
    }
}
