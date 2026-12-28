package com.newoether.agora.ui.translate

import android.Manifest
import android.app.Application
import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.hasSetTextAction
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.data.SpeechEngineType
import com.newoether.agora.data.SpeechRecognitionConfig
import com.newoether.agora.data.SpeechRecognitionSettings
import com.newoether.agora.data.TextToSpeechSettings
import com.newoether.agora.data.repository.SettingsRepository
import com.newoether.agora.translate.Sentences
import com.newoether.agora.translate.TextTranslator
import com.newoether.agora.translate.Translator
import com.newoether.agora.translate.TranslatorOptions
import com.newoether.agora.translate.TranslatorWork
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w400dp-h860dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TranslatorScreenTest {
    @get:Rule val compose = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val options = MutableStateFlow(TranslatorOptions(a = "en", b = ""))
    private var microphone: ((FloatArray) -> Unit)? = null
    private val answers = ArrayDeque(listOf(
        """{"from":"B","language":"de","text":"Good morning! Where is the station?"}""",
        """{"from":"A","language":"en","text":"Guten Morgen! Geradeaus und dann links."}""",
    ))
    private val heard = ArrayDeque(listOf("Guten Morgen! Wo ist der Bahnhof?", "Good morning! Straight on, then left."))
    private val work = object : TranslatorWork {
        override fun listen(onSound: (FloatArray) -> Unit, onLevel: (Float) -> Unit, onLost: () -> Unit): () -> Unit { microphone = onSound; return { microphone = null } }
        override fun sentences(pauseMs: Int) = object : Sentences {
            override val speaking = false
            override fun add(samples: FloatArray) = listOf(samples)
            override fun rest() = emptyList<FloatArray>()
            override fun forget() = Unit
        }
        override suspend fun hear(sound: FloatArray, language: String) = heard.removeFirst()
        override suspend fun ask(rules: String, question: String) = answers.removeFirst()
        override suspend fun say(text: String, language: String) = Unit
        override fun hush() = Unit
    }
    private val translator = Translator(CoroutineScope(Dispatchers.Unconfined), options, work) { "no answer" }
    private val models = mockk<SettingsRepository> {
        every { enabledModels } returns MutableStateFlow(setOf("Ollama:qwen", "OpenAI:small"))
        every { modelAliases } returns MutableStateFlow(emptyMap())
        every { customProviders } returns MutableStateFlow(emptyList())
        every { selectedModel } returns MutableStateFlow("Ollama:qwen")
    }

    private val asked = mutableListOf<String>()

    private fun show(given: String? = null) {
        shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
        val ear = SpeechRecognitionConfig(id = "c", name = "Whisper of the house", type = SpeechEngineType.CLOUD, baseUrl = "http://home")
        val tools = TranslatorTools(translator, options, { options.value = it(options.value) }, MutableStateFlow(SpeechRecognitionSettings(configs = listOf(ear))),
            MutableStateFlow(TextToSpeechSettings()), { true }, models, {}, {}, {})
        compose.setContent { MaterialTheme(darkColorScheme()) { Surface { TranslatorScreens(tools, {}, TextTranslator(CoroutineScope(Dispatchers.Unconfined), { _, question -> asked += question; "Hallo **du**</s>" }) { "no answer" }, given) } } }
    }

    private fun shot(name: String) {
        val target = System.getenv("NOIR_SHOTS") ?: return
        compose.waitForIdle()
        val root = compose.onAllNodes(isRoot()).fetchSemanticsNodes().last().root as ViewRootForTest
        compose.runOnUiThread {
            val view = root.view.rootView
            val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(picture))
            File(target, "$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 90, it) }
        }
    }

    private fun talk() {
        compose.onNodeWithText("Start").performClick()
        compose.runOnIdle { microphone!!(FloatArray(8_000)); microphone!!(FloatArray(8_000)) }
        compose.waitForIdle()
    }

    @Test fun bothPeopleReadTheirHalf() {
        show()
        talk()
        assertEquals("one half has the original, the other shows it below the translation", 2, compose.onAllNodesWithText("Guten Morgen! Wo ist der Bahnhof?").fetchSemanticsNodes().size)
        compose.onNodeWithText("Good morning! Where is the station?").assertExists()
        compose.onNodeWithText("Automatic: Deutsch").assertExists()
        compose.onNodeWithContentDescription("Turn the other half around").performClick()
        assertTrue(options.value.opposite)
        shot("tr-1")
        compose.onNodeWithText("Stop").performClick()
        compose.runOnIdle { options.value = options.value.copy(b = "en") }
        compose.onNodeWithText("Please choose two different languages.").assertExists()
        compose.onNodeWithText("Start").assertIsNotEnabled()
    }

    @Test @Config(qualifiers = "en-w380dp-h360dp-xhdpi") fun theOuterScreenShowsTheLastSentence() {
        show()
        talk()
        compose.onNodeWithText("Guten Morgen! Geradeaus und dann links.").assertExists()
        compose.onNodeWithText("Good morning! Where is the station?").assertDoesNotExist()
        shot("tr-2")
    }

    @Test @Config(qualifiers = "en-w840dp-h700dp-xhdpi") fun aWideScreenPutsThemSideBySide() {
        show()
        talk()
        shot("tr-3")
        val left = compose.onNodeWithText("Good morning! Where is the station?").fetchSemanticsNode().boundsInRoot
        val right = compose.onNodeWithText("Guten Morgen! Geradeaus und dann links.").fetchSemanticsNode().boundsInRoot
        assertTrue(left.right <= right.left)
    }

    @Test fun theOptionsOpen() {
        show()
        compose.onNodeWithContentDescription("Translator options").performClick()
        compose.onNodeWithText("Whisper of the house").assertExists()
        shot("tr-4")
    }

    @Test fun typedTextIsTranslated() {
        show()
        compose.onNodeWithContentDescription("Translate text").performClick()
        compose.onNodeWithText("Translate").assertIsNotEnabled()
        compose.onNode(hasSetTextAction()).performTextInput("Hello **you**")
        compose.onNodeWithText("Translate").performClick()
        compose.onNodeWithText("Hallo **du**").assertExists()
        assertTrue("Hello **you**" in asked.single())
        shot("tr-5")
    }

    @Test fun aMessageIsTranslatedAtOnce() {
        show("Good night")
        compose.onNodeWithText("Hallo **du**").assertExists()
        assertTrue("Good night" in asked.single())
    }

    @Test fun aLongTextStaysWhole() {
        val text = (1..400).joinToString("") { "Sentence number $it. " + if (it % 9 == 0) "\n\n" else "" } + "x".repeat(7000)
        val pieces = TextTranslator.pieces(text)
        assertEquals(text, pieces.joinToString(""))
        assertTrue(pieces.size > 4 && pieces.all { it.length <= TextTranslator.PIECE })
    }
}
