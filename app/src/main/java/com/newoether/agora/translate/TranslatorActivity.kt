package com.newoether.agora.translate

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.newoether.agora.ActivityLanguage
import com.newoether.agora.NoirApplication
import com.newoether.agora.R
import com.newoether.agora.data.FoldSettings
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.data.SpeechEngineType
import com.newoether.agora.data.SpeechRecognitionConfig
import com.newoether.agora.data.SpeechRecognitionSettings
import com.newoether.agora.data.TextToSpeechConfig
import com.newoether.agora.data.TextToSpeechSettings
import com.newoether.agora.di.AppContainer
import com.newoether.agora.meeting.CloudEar
import com.newoether.agora.meeting.LocalEar
import com.newoether.agora.meeting.MeetingActivity
import com.newoether.agora.speech.LocalSpeechModels
import com.newoether.agora.speech.PcmSpeechRecorder
import com.newoether.agora.speech.SpeechRecognitionException
import com.newoether.agora.ui.fold.LocalFoldSettings
import com.newoether.agora.ui.fold.LocalFoldState
import com.newoether.agora.ui.fold.rememberFoldState
import com.newoether.agora.ui.theme.MainActivityTheme
import com.newoether.agora.ui.translate.PHONE
import com.newoether.agora.ui.translate.TranslatorScreens
import com.newoether.agora.ui.translate.TranslatorTools
import com.newoether.agora.viewmodel.SpeechOutputController
import com.newoether.agora.viewmodel.oneAnswer
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** What hears a sentence. Android's own recognizer only listens to the microphone itself, so it is left out. */
internal fun SpeechRecognitionSettings.earFor(options: TranslatorOptions): SpeechRecognitionConfig? {
    val usable = configs.filter { it.type != SpeechEngineType.SYSTEM }
    return usable.find { it.id == options.ear } ?: active?.takeIf { it in usable } ?: usable.firstOrNull()
}

private val PHONE_VOICE = TextToSpeechConfig(id = "translator_phone", name = "Android", type = SpeechEngineType.SYSTEM)

/** The voice of the phone if nothing else was set up. It speaks any language that is installed. */
internal fun TextToSpeechSettings.voiceFor(options: TranslatorOptions, language: String): TextToSpeechConfig {
    val config = configs.find { it.id == options.voice } ?: active?.takeIf { options.voice != PHONE } ?: PHONE_VOICE
    if (config.type != SpeechEngineType.SYSTEM || language.isEmpty()) return config
    // The voice that was chosen for reading aloud speaks one language only.
    return if (config.language.substringBefore('-').equals(language, ignoreCase = true)) config else config.copy(language = language, voice = "")
}

private class AppWork(
    private val context: Context, private val container: AppContainer, private val options: StateFlow<TranslatorOptions>, private val voice: SpeechOutputController,
) : TranslatorWork {
    private val speech = container.chatRuntime.speechInput

    override fun listen(onSound: (FloatArray) -> Unit, onLevel: (Float) -> Unit, onLost: () -> Unit): () -> Unit {
        if (speech.settings.value.earFor(options.value) == null) throw SpeechRecognitionException(context.getString(R.string.translator_no_ear))
        val recorder = PcmSpeechRecorder(context, speech.settings.value.inputDevice, sink = { samples, count -> onSound(FloatArray(count) { samples[it] / 32768f }) }, onLost = onLost, onLevel = onLevel)
        recorder.start()
        return recorder::cancel
    }

    override fun sentences(pauseMs: Int): Sentences = VadSentences(context, pauseMs)

    override suspend fun hear(sound: FloatArray, language: String): String {
        val config = speech.settings.value.earFor(options.value) ?: throw SpeechRecognitionException(context.getString(R.string.translator_no_ear))
        // A model on the phone would be loaded again for every other language, and it finds the language out by itself.
        val ear = if (config.type == SpeechEngineType.LOCAL) LocalEar(speech.localEngine, config.copy(language = "")) else CloudEar(config.copy(language = language))
        return ear.text(sound)
    }

    override suspend fun ask(rules: String, question: String): String {
        val settings = container.settingsRepository
        return oneAnswer(settings, container.providerRegistry, options.value.model ?: settings.selectedModel.value, rules, question)
    }

    override suspend fun say(text: String, language: String) {
        val id = "translator_${UUID.randomUUID()}"
        voice.togglePreview(id, voice.settings.value.voiceFor(options.value, language), text)
        voice.state.first { it.activeMessageId != id }
    }

    override fun hush() = voice.stop()
}

/** Two people talk, each in their own language. */
class TranslatorActivity : ComponentActivity() {
    private val language = ActivityLanguage()
    private var translator: Translator? = null
    private var voice: SpeechOutputController? = null
    private var given by mutableStateOf<String?>(null)

    override fun attachBaseContext(newBase: Context) = super.attachBaseContext(language.attach(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        take(intent)
        lifecycleScope.launch {
            val container = (application as NoirApplication).awaitContainer()
            if (container == null) {
                finish()
                return@launch
            }
            val settings = SettingsManager(applicationContext)
            val store = TranslatorOptionsStore(getSharedPreferences("translator", MODE_PRIVATE), Locale.getDefault().language)
            val speaker = SpeechOutputController(applicationContext, settings.textToSpeech, lifecycleScope) { translator?.problem(it) }.also { voice = it }
            val talk = Translator(lifecycleScope, store.options, AppWork(applicationContext, container, store.options, speaker)) { getString(R.string.translator_no_answer) }.also { translator = it }
            val writer = TextTranslator(lifecycleScope, AppWork(applicationContext, container, store.options, speaker)::ask) { getString(R.string.translator_no_answer) }
            val speech = container.chatRuntime.speechInput
            val tools = TranslatorTools(
                translator = talk, options = store.options, change = store::change, hearing = speech.settings, voices = speaker.settings,
                ready = { config -> config.type == SpeechEngineType.CLOUD || LocalSpeechModels.byId(config.presetId)?.let(speech.localModels::isInstalled) == true },
                models = container.settingsRepository, microphone = speech::setInputDevice, speaker = { device -> speaker.setOutputDevice(device) },
                moreEars = { startActivity(Intent(this@TranslatorActivity, MeetingActivity::class.java)) },
            )
            setContent {
                val fold by settings.foldables.settings.collectAsState(FoldSettings())
                CompositionLocalProvider(LocalFoldSettings provides fold, LocalFoldState provides rememberFoldState(fold.bend) {}) {
                    MainActivityTheme(settings, window) { _, _, _ -> Surface(color = MaterialTheme.colorScheme.background) { TranslatorScreens(tools, ::finish, writer, given) } }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        take(intent)
    }

    private fun take(intent: Intent) {
        if (!intent.getBooleanExtra(MESSAGE, false)) { given = null; return }
        waiting?.let { given = it }
        waiting = null
    }

    /** Android takes the microphone away from an app that nobody sees. */
    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) translator?.leave()
    }

    override fun onDestroy() {
        translator?.close()
        voice?.releaseAll()
        super.onDestroy()
    }

    companion object {
        private const val MESSAGE = "message"

        // A long message does not fit into an intent.
        private var waiting: String? = null

        /** Opens the translator with a message of a chat. */
        fun translate(context: Context, text: String) {
            waiting = text
            context.startActivity(Intent(context, TranslatorActivity::class.java).putExtra(MESSAGE, true))
        }
    }
}
