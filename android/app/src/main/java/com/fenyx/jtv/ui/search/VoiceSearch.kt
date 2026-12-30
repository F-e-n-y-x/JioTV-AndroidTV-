package com.fenyx.jtv.ui.search

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.fenyx.jtv.R
import kotlinx.coroutines.delay

/** What a failed attempt leads to: try once more in the device's own language, the system's pop-up, or a message. */
internal enum class VoiceFailure(@StringRes val message: Int = 0) {
    OtherLanguage, SystemPopup, NotHeard(R.string.search_voice_not_heard), NoInternet(R.string.search_voice_no_internet), NotWorking(R.string.search_voice_not_working)
}

internal fun voiceFailure(error: Int): VoiceFailure = when (error) {
    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> VoiceFailure.NotHeard
    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> VoiceFailure.NoInternet
    // ERROR_LANGUAGE_NOT_SUPPORTED and ERROR_LANGUAGE_UNAVAILABLE (Android 12+).
    12, 13 -> VoiceFailure.OtherLanguage
    // The speech service itself may not use the microphone for us; its own pop-up may.
    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> VoiceFailure.SystemPopup
    else -> VoiceFailure.NotWorking
}

/** How long the speech service may stay silent before JTV stops waiting: to start listening, while it listens, and for the words. */
internal enum class VoicePhase(val limitMs: Long) { Off(0), Starting(6_000), Listening(15_000), Working(8_000) }

/**
 * Voice search inside JTV's own search field. The system's speech pop-up freezes on some TVs (#44, a TCL: no
 * reaction to speech, only Back closes it), so it is only the fallback: no speech service, or no microphone permission.
 */
@Stable
internal class VoiceSearch(private val context: Context) {
    var phase by mutableStateOf(VoicePhase.Off)
        private set
    /** Loudness, 0 to 1. */
    var level by mutableFloatStateOf(0f)
        private set
    @get:StringRes var problem by mutableStateOf<Int?>(null)
        private set
    val active: Boolean get() = phase != VoicePhase.Off

    /** The service here failed or never answered: the next press opens the system's pop-up, which may work on this device. */
    var usePopup = false
        private set
    internal var hasPopup = false

    private fun notWorking() {
        usePopup = hasPopup
        problem = if (hasPopup) R.string.search_voice_try_popup else R.string.search_voice_not_working
    }

    internal var onText: (text: String, final: Boolean) -> Unit = { _, _ -> }
    internal var onPopup: () -> Unit = {}
    private var recognizer: SpeechRecognizer? = null

    fun start(intent: Intent) {
        stop()
        val r = runCatching { SpeechRecognizer.createSpeechRecognizer(context) }.getOrNull() ?: return onPopup()
        recognizer = r
        phase = VoicePhase.Starting
        r.setRecognitionListener(object : RecognitionListener {
            // An old attempt's late answer must not touch a new one.
            private val current get() = recognizer === r
            override fun onReadyForSpeech(params: Bundle?) { if (current) phase = VoicePhase.Listening }
            override fun onBeginningOfSpeech() { if (current) phase = VoicePhase.Listening }
            override fun onRmsChanged(rmsdB: Float) { if (current) level = (rmsdB / 10f).coerceIn(0f, 1f) }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() { if (current) { phase = VoicePhase.Working; level = 0f } }
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onPartialResults(partial: Bundle?) { if (current) words(partial)?.let { onText(it, false) } }
            override fun onResults(results: Bundle?) {
                if (!current) return
                val text = words(results)
                stop()
                if (text == null) problem = R.string.search_voice_not_heard else onText(text, true)
            }
            override fun onError(error: Int) {
                if (!current) return
                android.util.Log.w("VoiceSearch", "Speech service error $error")
                stop()
                when (val f = voiceFailure(error)) {
                    VoiceFailure.OtherLanguage ->
                        if (intent.hasExtra(RecognizerIntent.EXTRA_LANGUAGE)) start(Intent(intent).apply { removeExtra(RecognizerIntent.EXTRA_LANGUAGE) })
                        else notWorking()
                    VoiceFailure.SystemPopup -> onPopup()
                    VoiceFailure.NotWorking -> notWorking()
                    else -> problem = f.message
                }
            }
        })
        if (runCatching { r.startListening(intent) }.isFailure) { stop(); onPopup() }
    }

    fun stop() {
        val r = recognizer
        recognizer = null
        phase = VoicePhase.Off
        level = 0f
        problem = null
        if (r != null) runCatching { r.cancel(); r.destroy() }
    }

    /** The service never answered. */
    fun gaveUp() {
        val listened = phase == VoicePhase.Listening
        android.util.Log.w("VoiceSearch", "No answer from the speech service while $phase")
        stop()
        if (listened) problem = R.string.search_voice_not_heard else notWorking()
    }

    private fun words(b: Bundle?): String? =
        b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()?.ifEmpty { null }
}

/** [available] is false when the device has neither a speech service nor the pop-up: then there is no Speak button. */
internal class VoiceControl(val voice: VoiceSearch, val available: Boolean, val toggle: () -> Unit)

/** [onText] gets the words while they are spoken, then once more as final. */
@Composable
internal fun rememberVoiceControl(onStart: () -> Unit, onText: (text: String, final: Boolean) -> Unit): VoiceControl {
    val context = LocalContext.current
    val prompt = stringResource(R.string.search_speak_prompt)
    // Indian English with Hindi; Hindi first when the app is in Hindi.
    val intent = remember(prompt) {
        val hi = java.util.Locale.getDefault().language == "hi"
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (hi) "hi-IN" else "en-IN")
            // RecognizerIntent.EXTRA_EXTRA_ADDITIONAL_LANGUAGES (API 33); older recognisers ignore it.
            .putExtra("android.speech.extra.EXTRA_ADDITIONAL_LANGUAGES", arrayOf(if (hi) "en-IN" else "hi-IN"))
            .putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
            .putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            .putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
            .putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
    }
    val service = remember { runCatching { SpeechRecognizer.isRecognitionAvailable(context) }.getOrDefault(false) }
    val popup = remember(intent) { runCatching { context.packageManager.queryIntentActivities(intent, 0).isNotEmpty() }.getOrDefault(false) }
    val text by rememberUpdatedState(onText)
    val begin by rememberUpdatedState(onStart)

    val popupLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        r.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.takeIf { it.isNotBlank() }?.let { text(it, true) }
    }
    val openPopup = { if (popup) runCatching { popupLauncher.launch(intent) } ; Unit }
    val voice = remember { VoiceSearch(context.applicationContext) }
    voice.onText = { t, final -> text(t, final) }
    voice.onPopup = openPopup
    voice.hasPopup = popup
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) { begin(); voice.start(intent) } else openPopup()
    }

    LaunchedEffect(voice.phase) { if (voice.active) { delay(voice.phase.limitMs); voice.gaveUp() } }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val o = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_STOP) voice.stop() }
        owner.lifecycle.addObserver(o)
        onDispose { owner.lifecycle.removeObserver(o); voice.stop() }
    }
    return VoiceControl(voice, service || popup) {
        when {
            voice.active -> voice.stop()
            !service || voice.usePopup -> { voice.stop(); openPopup() }
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED -> { begin(); voice.start(intent) }
            else -> runCatching { permission.launch(Manifest.permission.RECORD_AUDIO) }.onFailure { openPopup() }
        }
    }
}
