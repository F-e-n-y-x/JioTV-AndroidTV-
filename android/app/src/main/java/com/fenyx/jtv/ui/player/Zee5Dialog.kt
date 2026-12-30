package com.fenyx.jtv.ui.player

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.tv.material3.Text
import com.fenyx.jtv.R
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.components.JtvButton

private const val ZEE5_PACKAGE = "com.graymatrix.did"

// A separate window keeps the actions outside the constrained portrait video box.
@Composable
internal fun Zee5Dialog(
    title: String,
    links: List<String>,
    firstFocus: FocusRequester,
    isTv: Boolean,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val colors = Jtv.colors
    Dialog(onDismissRequest = onBack) {
        Column(
            modifier = Modifier.widthIn(max = 420.dp).fillMaxWidth()
                .background(colors.s1, RoundedCornerShape(20.dp))
                .verticalScroll(rememberScrollState()).padding(22.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                title, color = colors.tx, fontSize = 20.sp, fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
            Text(
                stringResource(R.string.ott_zee5_intro), color = colors.t2,
                fontSize = 16.sp, textAlign = TextAlign.Center,
            )
            JtvButton(
                stringResource(R.string.ott_zee5_play), { openZee5(context, links) },
                modifier = Modifier.focusRequester(firstFocus), primary = true,
            )
            JtvButton(stringResource(R.string.common_back), onBack)
        }
        LaunchedEffect(isTv) {
            if (isTv) {
                withFrameNanos { }
                firstFocus.requestFocus()
            }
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
