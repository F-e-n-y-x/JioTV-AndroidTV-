package com.fenyx.jtv.ui.player

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.fenyx.jtv.R
import com.fenyx.jtv.ui.components.JtvButton
import com.fenyx.jtv.ui.stage.FocusOnShow
import com.fenyx.jtv.ui.stage.PanelButtons
import com.fenyx.jtv.ui.stage.StagePanel

private const val ZEE5_PACKAGE = "com.graymatrix.did"

// A panel, not the error box: that one is only as big as the picture on a phone.
@Composable
internal fun Zee5Dialog(
    title: String,
    links: List<String>,
    firstFocus: FocusRequester,
    isTv: Boolean,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    if (isTv) FocusOnShow(firstFocus)
    StagePanel(onBack, title, stringResource(R.string.ott_zee5_intro)) {
        PanelButtons {
            JtvButton(stringResource(R.string.ott_zee5_play), { openZee5(context, links) }, Modifier.fillMaxWidth().focusRequester(firstFocus), primary = true)
            JtvButton(stringResource(R.string.common_back), onBack, Modifier.fillMaxWidth())
        }
    }
}

private fun openZee5(context: Context, links: List<String>) {
    // Try only the official app. Never send a partner link to a browser or store.
    for (link in links) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(link))
            .addCategory(Intent.CATEGORY_BROWSABLE).setPackage(ZEE5_PACKAGE)
        if (context.tryLaunchZee5Intent(intent)) return
    }

    // A missing handler can also mean the installed app rejected both links.
    val installed = try {
        @Suppress("DEPRECATION")
        context.packageManager.getApplicationInfo(ZEE5_PACKAGE, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }
    if (installed) {
        Toast.makeText(context, R.string.ott_zee5_unavailable, Toast.LENGTH_SHORT).show()
        return
    }

    val store = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$ZEE5_PACKAGE"))
        .setPackage("com.android.vending")
    val web = Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$ZEE5_PACKAGE"))
    if (!context.tryLaunchZee5Intent(store) && !context.tryLaunchZee5Intent(web)) {
        Toast.makeText(context, R.string.ott_zee5_store_error, Toast.LENGTH_LONG).show()
    }
}

private fun Context.tryLaunchZee5Intent(intent: Intent): Boolean = try {
    startActivity(intent)
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}
