package com.fenyx.jtv.ui.login

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import com.fenyx.jtv.data.JioApiClient
import com.fenyx.jtv.data.SettingsManager
import com.fenyx.jtv.theme.FormFactor
import com.fenyx.jtv.theme.Jtv
import com.fenyx.jtv.ui.stage.*
import com.fenyx.jtv.ui.components.JtvButton
import com.fenyx.jtv.ui.components.JtvClickable
import com.fenyx.jtv.ui.components.numberStyle
import com.fenyx.jtv.ui.components.textStyle
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import com.fenyx.jtv.R
import com.fenyx.jtv.i18n.UiText
import com.fenyx.jtv.i18n.text

/** On-screen number pad (remote, mouse and touch). Keys are words, not symbols: "Delete" and "OK". */
@Composable
fun TvNumpad(
    onNumberClick: (String) -> Unit,
    onBackspace: () -> Unit,
    onSubmit: () -> Unit,
    modifier: Modifier = Modifier,
    // Applied to the "1" key so the caller can land initial remote focus on the numpad.
    firstKeyModifier: Modifier = Modifier
) {
    val c = Jtv.colors
    val keySize = if (Jtv.form == FormFactor.Phone) 72.dp else 64.dp
    val keys = listOf(
        listOf("1", "2", "3"),
        listOf("4", "5", "6"),
        listOf("7", "8", "9"),
        listOf(KEY_DELETE, "0", KEY_OK)
    )
    Column(modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
        keys.forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                row.forEach { key ->
                    val isWord = key == KEY_DELETE || key == KEY_OK
                    JtvClickable(
                        onClick = {
                            when (key) {
                                KEY_DELETE -> onBackspace()
                                KEY_OK -> onSubmit()
                                else -> onNumberClick(key)
                            }
                        },
                        modifier = (if (key == "1") firstKeyModifier else Modifier).size(keySize * 1.25f, keySize),
                        shape = StageShape.Row, container = c.s1,
                    ) { focused ->
                        Text(
                            text = when (key) {
                                KEY_DELETE -> stringResource(R.string.login_key_delete)
                                KEY_OK -> stringResource(R.string.common_ok)
                                else -> key
                            },
                            modifier = Modifier.align(Alignment.Center),
                            style = if (isWord) textStyle(16.sp, FontWeight.SemiBold) else numberStyle(26.sp),
                            color = if (focused) c.invTx else c.tx,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

private const val KEY_DELETE = "Delete"
private const val KEY_OK = "OK"

@Composable
fun LoginScreen(
    modifier: Modifier = Modifier,
    // When set, shows a "use a different sign-in method" affordance that returns to the setup chooser.
    onChangeMethod: (() -> Unit)? = null,
    /** Another login than the app's own (OTT): its title, its way back and where the sign-in goes. */
    title: String? = null,
    backLabel: String? = null,
    onSignedIn: (suspend (mobile: String, auth: JioApiClient.AuthData) -> Unit)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settingsManager = remember { SettingsManager(context) }
    val c = Jtv.colors

    var mobileNumber by remember { mutableStateOf("") }
    var otp by remember { mutableStateOf("") }
    var step by remember { mutableIntStateOf(1) } // 1: Mobile, 2: OTP
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<UiText?>(null) }

    // Hardware BACK: from the OTP step go back to the number step; from the number step return to the
    // setup chooser instead of exiting the app.
    androidx.activity.compose.BackHandler {
        if (step == 2) { step = 1; otp = ""; errorMessage = null }
        else onChangeMethod?.invoke()
    }

    // While a send/verify is in flight, keys and submit do nothing (no double OTP send / double verify).
    val onNumberClick = { digit: String ->
        if (isLoading) Unit
        else if (step == 1) {
            if (mobileNumber.length < 10) mobileNumber += digit
        } else {
            if (otp.length < 6) otp += digit
        }
    }

    val onBackspace = {
        if (isLoading) Unit
        else if (step == 1) {
            if (mobileNumber.isNotEmpty()) mobileNumber = mobileNumber.dropLast(1)
        } else {
            if (otp.isNotEmpty()) otp = otp.dropLast(1)
        }
    }

    val onSubmit: () -> Unit = {
        if (isLoading) Unit
        else if (step == 1) {
            if (mobileNumber.length >= 10) {
                isLoading = true
                errorMessage = null
                scope.launch {
                    val result = JioApiClient.sendOTP(mobileNumber)
                    isLoading = false
                    if (result.isSuccess) {
                        step = 2
                    } else {
                        // Jio's reply ("Failed to send OTP: 400") is technical; show a plain, translated message.
                        errorMessage = UiText.of(R.string.login_error_send_failed)
                    }
                }
            } else {
                errorMessage = UiText.of(R.string.login_error_number_digits)
            }
        } else {
            if (otp.length >= 4) {
                isLoading = true
                errorMessage = null
                scope.launch {
                    val result = JioApiClient.verifyOTP(mobileNumber, otp)
                    val authData = result.getOrNull()
                    if (authData != null && onSignedIn != null) { onSignedIn(mobileNumber, authData); isLoading = false; return@launch }
                    isLoading = false
                    if (result.isSuccess) {
                        if (authData != null) {
                            settingsManager.setAuthMobile(mobileNumber)
                            settingsManager.saveAuthData(authData)
                        }
                    } else {
                        errorMessage = UiText.of(R.string.login_error_code_wrong)
                    }
                }
            } else {
                errorMessage = UiText.of(R.string.login_error_enter_code)
            }
        }
    }

    // Initial remote focus on "1", so the user can type at once.
    val numpadFocus = remember { FocusRequester() }
    FocusOnShow(numpadFocus)
    // Hardware keyboard support
    val typed = Modifier
            .onPreviewKeyEvent {
                if (it.type == androidx.compose.ui.input.key.KeyEventType.KeyDown) {
                    val digit = when (it.key) {
                        Key.Zero -> "0"; Key.One -> "1"; Key.Two -> "2"; Key.Three -> "3"
                        Key.Four -> "4"; Key.Five -> "5"; Key.Six -> "6"; Key.Seven -> "7"
                        Key.Eight -> "8"; Key.Nine -> "9"
                        else -> null
                    }
                    if (digit != null) {
                        onNumberClick(digit)
                        return@onPreviewKeyEvent true
                    }
                    if (it.key == Key.Backspace) {
                        onBackspace()
                        return@onPreviewKeyEvent true
                    }
                }
                false
            }

    StageEntry(
        if (step == 1 && title != null) title else stringResource(if (step == 1) R.string.login_title_number else R.string.login_title_code),
        if (step == 1) stringResource(R.string.login_subtitle_number) else stringResource(R.string.login_subtitle_code, mobileNumber),
        modifier.then(typed), onBack = onChangeMethod,
        side = {
            Spacer(Modifier.height(24.dp))
            if (step == 1) InputDisplay(mobileNumber, stringResource(R.string.login_mobile_number), stringResource(R.string.login_mobile_number_hint))
            else InputDisplay(otp, stringResource(R.string.login_code), stringResource(R.string.login_code_hint))
            errorMessage?.let { Text(it.text(), color = c.error, style = textStyle(15.sp, FontWeight.Medium), modifier = Modifier.padding(top = 10.dp)) }
        },
    ) {
        TvNumpad(onNumberClick, onBackspace, onSubmit, firstKeyModifier = Modifier.focusRequester(numpadFocus))
        Spacer(Modifier.height(20.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            JtvButton(
                when {
                    step == 1 && isLoading -> stringResource(R.string.login_sending)
                    step == 1 -> stringResource(R.string.login_send_code)
                    isLoading -> stringResource(R.string.login_checking)
                    else -> stringResource(R.string.login_sign_in)
                },
                onSubmit, primary = true,
            )
            if (step == 2) JtvButton(stringResource(R.string.login_change_number), { step = 1; otp = ""; errorMessage = null })
            else if (onChangeMethod != null) JtvButton(backLabel ?: stringResource(R.string.login_other_method), onChangeMethod)
        }
    }
}

/** The number typed so far (typed with the pad or number keys), looking like every other text field. */
@Composable
private fun InputDisplay(value: String, label: String, placeholder: String) {
    val c = Jtv.colors
    Text(label, style = textStyle(14.sp, FontWeight.Medium), color = c.t2, modifier = Modifier.padding(bottom = 6.dp))
    Box(Modifier.fillMaxWidth().heightIn(min = 52.dp).background(c.s1, StageShape.Row).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
        Text(
            value.ifEmpty { placeholder }, maxLines = 1,
            style = if (value.isEmpty()) textStyle(18.sp) else numberStyle(26.sp).copy(letterSpacing = 2.sp),
            color = if (value.isEmpty()) c.t3 else c.tx,
        )
    }
}
