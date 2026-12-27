package com.fenyx.jtv.ui.setup

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.filled.Phone
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import com.fenyx.jtv.R
import com.fenyx.jtv.ui.stage.*

/**
 * First-boot setup chooser. Presents the ways to sign in as a short list:
 *  - **Access code** — JTV Server, no URL needed.
 *  - **Phone** — the existing OTP login on this device.
 *  - **Server** — pull shared credentials from a self-hosted JTV proxy server (log in once, every TV).
 */
@Composable
fun SetupScreen(
    onChoosePhone: () -> Unit,
    onChooseServer: () -> Unit,
    onChooseJtv: () -> Unit = {},
    /** Skip JioTV and use only the user's own playlists (JioTV is turned off; Settings turns it back on). */
    onSkip: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val first = remember { FocusRequester() }
    FocusOnShow(first)

    val options = listOf(
        (stringResource(R.string.setup_code_title) to stringResource(R.string.setup_code_card_subtitle)) to onChooseJtv,
        (stringResource(R.string.setup_phone_title) to stringResource(R.string.setup_phone_card_subtitle)) to onChoosePhone,
        (stringResource(R.string.setup_own_server_title) to stringResource(R.string.setup_server_subtitle)) to onChooseServer,
    )

    StageEntry(stringResource(R.string.setup_welcome), stringResource(R.string.setup_how_sign_in), modifier) {
        options.forEachIndexed { i, (o, onClick) ->
            StageLine(o.first, onClick, if (i == 0) Modifier.focusRequester(first) else Modifier, hint = o.second)
        }
        // Not a sign-in: the way past it, for people with their own playlist.
        if (onSkip != null) StageLine(stringResource(R.string.setup_skip_playlists), onSkip, hint = stringResource(R.string.setup_skip_playlists_desc))
    }
}
