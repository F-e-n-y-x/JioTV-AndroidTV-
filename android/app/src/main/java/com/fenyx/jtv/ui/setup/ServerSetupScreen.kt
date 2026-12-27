package com.fenyx.jtv.ui.setup

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.platform.LocalContext
import androidx.tv.material3.Text
import androidx.compose.ui.res.stringResource
import com.fenyx.jtv.R
import com.fenyx.jtv.i18n.UiText
import com.fenyx.jtv.i18n.text
import com.fenyx.jtv.data.userText
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.stage.*
import com.fenyx.jtv.ui.components.JtvButton
import com.fenyx.jtv.ui.components.textStyle
import com.fenyx.jtv.data.ServerClient
import com.fenyx.jtv.data.SettingsManager
import com.fenyx.jtv.data.ServerDiscovery
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Server-mode setup: enter the JTV proxy server URL + access code, then "Connect" pulls the shared
 * credentials. On success we persist the server config + credentials; Navigation then flips to the app
 * automatically (authData becomes non-null).
 *
 * Text entry uses the system on-screen keyboard: each field is a [StageField]; landing
 * focus on it opens the IME.
 */
@Composable
fun ServerSetupScreen(
    onBack: () -> Unit,
    jtvMode: Boolean = false,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val settingsManager = remember { SettingsManager(context) }
    val scope = rememberCoroutineScope()

    var serverUrl by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    var isConnecting by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<UiText?>(null) }

    // Prefill from any previously saved config (e.g. re-connecting from Settings). In JTV mode the URL
    // is hardcoded, so we only prefill the code.
    LaunchedEffect(Unit) {
        if (!jtvMode) serverUrl = settingsManager.serverUrlFlow.first()
        token = settingsManager.serverTokenFlow.first()
    }

    val tokenFocus = remember { FocusRequester() }
    val connectFocus = remember { FocusRequester() }
    val scanFocus = remember { FocusRequester() }
    val firstServerFocus = remember { FocusRequester() }
    var scanFocused by remember { mutableStateOf(false) }

    // LAN scan for JTV servers. JTV mode scans too (without showing the list) so Connect tries them first.
    var servers by remember { mutableStateOf(emptyList<ServerDiscovery.Server>()) }
    var scanning by remember { mutableStateOf(true) }
    var scanRun by remember { mutableIntStateOf(0) }
    LaunchedEffect(scanRun) {
        scanning = true
        servers = emptyList()
        ServerDiscovery.scan(context).collect { servers = it }
        scanning = false
    }
    // The first server found takes focus from "Scan again" (only if the user hasn't moved on).
    LaunchedEffect(servers.isNotEmpty()) {
        if (servers.isNotEmpty() && scanFocused) runCatching { firstServerFocus.requestFocus() }
    }

    // JTV mode starts on the code field (landing focus on a field opens the keyboard). Self-hosted mode
    // starts on "Scan again" on TV, above the server list, so no keyboard pops up over it.
    // On touch devices nothing is pre-focused (a focused row would look picked).
    val tv = Jtv.isTv
    LaunchedEffect(Unit) { runCatching { if (jtvMode) tokenFocus.requestFocus() else if (tv) scanFocus.requestFocus() } }

    fun connect() {
        if (!jtvMode && serverUrl.isBlank()) { error = UiText.of(R.string.setup_error_enter_url); return }
        if (!jtvMode && !ServerClient.hasHost(serverUrl)) { error = UiText.of(R.string.setup_error_invalid_url); return }
        if (token.isBlank()) { error = UiText.of(R.string.setup_error_enter_code); return }
        isConnecting = true
        error = null
        scope.launch {
            val result = if (jtvMode)
                ServerClient.fetchCredentials(ServerClient.candidateUrls("jtv", ""), token)
            else
                ServerClient.fetchCredentials(serverUrl, token)
            isConnecting = false
            result.onSuccess { authData ->
                if (jtvMode) {
                    // URL is hardcoded (tried LAN then internet) — store just the code.
                    settingsManager.setServerConfig("", token)
                    settingsManager.setSetupMode("jtv")
                } else {
                    settingsManager.setServerConfig(ServerClient.normalizeBaseUrl(serverUrl), token)
                    settingsManager.setSetupMode("server")
                }
                settingsManager.saveAuthData(authData) // flips Navigation into the app
            }.onFailure { error = it.userText(UiText.of(R.string.setup_error_connection_failed)) }
        }
    }

    // Hardware BACK returns to the setup chooser instead of exiting the app.
    androidx.activity.compose.BackHandler { onBack() }

    val c = Jtv.colors
    StageEntry(
        stringResource(if (jtvMode) R.string.setup_code_title else R.string.setup_server_title),
        stringResource(if (jtvMode) R.string.setup_code_subtitle else R.string.setup_server_subtitle),
        // At the top, so a TV's keyboard covers the empty lower half and nothing moves when it opens.
        modifier.statusBarsPadding(), onBack = onBack, top = true,
    ) {
        // Self-hosted mode shows found servers + the URL field; JTV mode hides both (URL is built in).
        if (!jtvMode) {
            StageHeading(stringResource(R.string.setup_servers_nearby))
            Column(Modifier.hang()) {
                servers.forEachIndexed { i, s ->
                    StageLine(
                        s.name, { serverUrl = s.url; error = null; runCatching { tokenFocus.requestFocus() } },
                        if (i == 0) Modifier.focusRequester(firstServerFocus) else Modifier,
                        value = stringResource(if (s.lite) R.string.setup_server_lite else R.string.setup_server_full), hint = s.url,
                    )
                }
            }
            if (scanning) Row(Modifier.padding(top = 4.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(color = c.acc, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                Text(stringResource(R.string.setup_scanning), style = textStyle(15.sp), color = c.t2)
            } else if (servers.isEmpty()) {
                Text(stringResource(R.string.setup_no_server_found), style = textStyle(17.sp, FontWeight.Medium), color = c.tx)
                Text(stringResource(R.string.setup_no_server_hint, ServerDiscovery.PROBE_PORT), style = textStyle(15.sp), color = c.t2, modifier = Modifier.padding(bottom = 14.dp))
            }
            JtvButton(stringResource(R.string.setup_scan_again), { scanRun++ }, Modifier.focusRequester(scanFocus).onFocusChanged { scanFocused = it.isFocused }, icon = Icons.Filled.Refresh)
            StageHeading(stringResource(R.string.setup_custom_server))
            StageField(
                serverUrl, { serverUrl = it }, label = stringResource(R.string.setup_server_address), placeholder = "http://192.168.1.10:8080",
                keyboard = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
                actions = KeyboardActions(onNext = { runCatching { tokenFocus.requestFocus() } }),
            )
            Spacer(Modifier.height(14.dp))
        }
        StageField(
            token, { token = it }, Modifier.focusRequester(tokenFocus), label = stringResource(R.string.setup_access_code),
            // Purely illustrative placeholder: must NOT resemble any real/active code.
            placeholder = stringResource(R.string.setup_access_code_hint),
            keyboard = KeyboardOptions(imeAction = ImeAction.Done),
            actions = KeyboardActions(onDone = { runCatching { connectFocus.requestFocus() } }),
        )
        error?.let { Text(it.text(), color = c.error, style = textStyle(15.sp, FontWeight.Medium), modifier = Modifier.padding(top = 10.dp)) }
        Row(Modifier.padding(top = 20.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            JtvButton(stringResource(if (isConnecting) R.string.setup_connecting else R.string.setup_connect), { if (!isConnecting) connect() },
                Modifier.focusRequester(connectFocus), primary = true)
            JtvButton(stringResource(R.string.common_back), onBack)
        }
    }
}
