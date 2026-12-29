package com.fenyx.jtv.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.fenyx.jtv.R
import com.fenyx.jtv.data.OttLogin
import com.fenyx.jtv.data.OttLogins
import com.fenyx.jtv.data.OttProvider
import com.fenyx.jtv.data.OttRepository
import com.fenyx.jtv.data.SettingsManager
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.components.JtvButton
import com.fenyx.jtv.ui.components.textStyle
import com.fenyx.jtv.ui.login.LoginScreen
import com.fenyx.jtv.ui.main.PhoneTab
import com.fenyx.jtv.ui.stage.FocusOnShow
import com.fenyx.jtv.ui.stage.PanelButtons
import com.fenyx.jtv.ui.stage.RowInset
import com.fenyx.jtv.ui.stage.StageHeading
import com.fenyx.jtv.ui.stage.StageIcons
import com.fenyx.jtv.ui.stage.StageLine
import com.fenyx.jtv.ui.stage.StagePanel
import com.fenyx.jtv.ui.stage.StageSubPage
import com.fenyx.jtv.ui.stage.fadeEdges
import com.fenyx.jtv.ui.stage.focusFor
import com.fenyx.jtv.ui.stage.hang
import kotlinx.coroutines.launch

/** Signing in from the page itself, not for one service. */
private const val FOR_ALL = ""
private const val AUTOMATIC = "auto"
private const val ANOTHER = "another"

/**
 * OTT logins (from Settings and from the OTT tab): more Jio numbers, used for OTT only, and which of them each
 * service plays with. Live TV stays on the app's own login.
 */
@Composable
internal fun OttLoginsScreen(modifier: Modifier, onTab: ((PhoneTab) -> Unit)?, onClose: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings = remember { SettingsManager(context) }
    val state by remember { OttLogins.flow(context) }.collectAsState(OttLogins.State())
    val mainMobile by settings.authMobileFlow.collectAsState("")
    val mainServices by produceState(emptyList<OttProvider>()) { value = OttRepository.peekCachedProviders(context)?.data.orEmpty().filter { it.isBrowsable } }
    // Which service the number is for; null = not signing in.
    var signIn by rememberSaveable { mutableStateOf<String?>(null) }
    var opened by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf<OttProvider?>(null) }
    var checking by remember { mutableStateOf<String?>(null) }
    val focus = remember { HashMap<String, FocusRequester>() }
    var backTo by rememberSaveable { mutableStateOf("add") }

    signIn?.let { service ->
        LoginScreen(
            modifier, onChangeMethod = { signIn = null }, title = stringResource(R.string.ott_login_title), backLabel = stringResource(R.string.common_cancel),
            onSignedIn = { mobile, auth -> OttLogins.add(context, mobile, auth, service.ifEmpty { null }); signIn = null },
        )
        return
    }
    BackHandler { onClose() }
    LaunchedEffect(Unit) { OttLogins.recheckOld(context) }
    // Remote: where it was left, else "Add a Jio number".
    val tv = Jtv.isTv
    LaunchedEffect(Unit) { if (tv) { withFrameNanos { }; withFrameNanos { }; runCatching { focus.focusFor(backTo).requestFocus() }.onFailure { runCatching { focus.focusFor("add").requestFocus() } } } }

    @Composable fun names(l: List<OttProvider>) = l.joinToString(", ") { it.name }.ifEmpty { stringResource(R.string.ott_logins_no_services) }
    @Composable fun hintOf(l: OttLogin) = when {
        checking == l.id -> stringResource(R.string.ott_logins_checking)
        l.expired -> stringResource(R.string.ott_logins_expired)
        else -> names(l.services)
    }
    val mainLabel = stringResource(R.string.ott_logins_main)
    val services = remember(mainServices, state) { OttLogins.merge(mainServices, state.logins) }

    StageSubPage(modifier, stringResource(R.string.ott_logins), stringResource(R.string.ott_logins_intro), onTab, onClose) { m ->
        LazyColumn(m.hang().fadeEdges(), contentPadding = PaddingValues(bottom = 40.dp)) {
            item(key = "main", contentType = "row") {
                StageLine(mainLabel, {}, Modifier.focusRequester(focus.focusFor("main")), icon = StageIcons.AccountCircle,
                    value = if (mainMobile.isBlank()) "" else maskMobile(mainMobile), hint = names(mainServices))
            }
            items(state.logins, key = { it.id }, contentType = { "row" }) { l ->
                StageLine(maskMobile(l.mobile), { backTo = l.id; opened = l.id }, Modifier.focusRequester(focus.focusFor(l.id)), icon = StageIcons.Phone, hint = hintOf(l), more = true)
            }
            item(key = "add", contentType = "row") {
                StageLine(stringResource(R.string.ott_logins_add), { backTo = "add"; signIn = FOR_ALL }, Modifier.focusRequester(focus.focusFor("add")),
                    icon = StageIcons.Key, hint = stringResource(R.string.ott_logins_add_desc), more = true)
            }
            if (services.isNotEmpty()) {
                item(key = "s:each", contentType = "section") { StageHeading(stringResource(R.string.ott_logins_each), Modifier.padding(start = RowInset)) }
                items(services, key = { "s:${it.primaryBrowsableId}" }, contentType = { "row" }) { p ->
                    val id = p.primaryBrowsableId!!
                    val choice = state.choiceOf(id)
                    StageLine(p.name, { backTo = "s:$id"; picking = p }, Modifier.focusRequester(focus.focusFor("s:$id")), icon = StageIcons.PlayCircle, more = true,
                        value = when (choice) {
                            null -> stringResource(R.string.ott_logins_auto)
                            OttLogins.MAIN -> mainLabel
                            else -> state.logins.firstOrNull { it.id == choice }?.let { maskMobile(it.mobile) }.orEmpty()
                        })
                }
            }
            item(key = "note", contentType = "note") {
                Text(stringResource(R.string.ott_logins_note), style = textStyle(14.sp), color = Jtv.colors.t2, modifier = Modifier.padding(horizontal = RowInset, vertical = 16.dp))
            }
        }
    }

    picking?.let { p ->
        val id = p.primaryBrowsableId!!
        PickerDialog(
            p.name,
            listOf(AUTOMATIC to stringResource(R.string.ott_logins_auto), OttLogins.MAIN to mainLabel) + state.logins.map { it.id to maskMobile(it.mobile) } +
                (ANOTHER to stringResource(R.string.ott_logins_add)),
            state.choiceOf(id) ?: AUTOMATIC,
            onSelect = { v ->
                picking = null
                if (v == ANOTHER) signIn = id else scope.launch { OttLogins.choose(context, id, v.takeIf { it != AUTOMATIC }) }
            },
            onDismiss = { picking = null }, text = stringResource(R.string.ott_logins_pick),
        )
    }
    state.logins.firstOrNull { it.id == opened }?.let { l ->
        val first = remember { FocusRequester() }
        FocusOnShow(first)
        StagePanel({ opened = null }, maskMobile(l.mobile), hintOf(l)) {
            PanelButtons {
                JtvButton(stringResource(R.string.ott_logins_check), {
                    opened = null; checking = l.id
                    scope.launch { try { OttLogins.checkServices(context, l.id) } finally { checking = null } }
                }, Modifier.fillMaxWidth().focusRequester(first), primary = true)
                if (l.expired) JtvButton(stringResource(R.string.ott_logins_again), { opened = null; signIn = FOR_ALL }, Modifier.fillMaxWidth())
                JtvButton(stringResource(R.string.ott_logins_remove), { opened = null; backTo = "add"; scope.launch { OttLogins.remove(context, l.id) } }, Modifier.fillMaxWidth())
                JtvButton(stringResource(R.string.common_cancel), { opened = null }, Modifier.fillMaxWidth())
            }
        }
    }
}
