package com.newoether.agora.ui.settings

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import com.newoether.agora.data.ModelUse
import com.newoether.agora.data.SpeechEngineType
import com.newoether.agora.data.TextToSpeechConfig
import com.newoether.agora.speech.TtsException
import com.newoether.agora.speech.TtsVoicePreset
import org.junit.Assert.assertEquals
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTextClearance
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.speech.TtsVoiceMemory
import androidx.compose.ui.platform.ViewRootForTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w400dp-h800dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VoicePickerTest {
    @get:Rule val rule = createComposeRule()
    private var voice by mutableStateOf("af_heart")
    private val config = TextToSpeechConfig(name = "", type = SpeechEngineType.CLOUD, baseUrl = "https://api.featherless.ai/v1", model = "hexgrad/Kokoro-82M")
    private val known = listOf(TtsVoicePreset("af_heart"), TtsVoicePreset("am_adam"))

    /** The simulator never comes to rest with a text field in a dialog, so the list is shown by itself. */
    private fun show(problem: String? = null, voices: () -> List<TtsVoicePreset>, onAdd: (String) -> Unit = {}, own: () -> Set<String> = { emptySet() }) = rule.setContent {
        MaterialTheme(darkColorScheme()) {
            Surface {
                Column(Modifier.padding(16.dp)) {
                    VoiceList(voices(), voice, own(), onAdd, {}, { voice = it }, remember { VoiceLoading().apply { this.problem = problem } })
                    OwnModelImportItem(ModelUse.SPEAK) { _, _, _ -> }
                }
            }
        }
    }

    private fun shot(name: String) {
        val target = System.getenv("NOIR_SHOTS") ?: return
        rule.waitForIdle()
        val root = rule.onRoot().fetchSemanticsNode().root as ViewRootForTest
        rule.runOnUiThread {
            val view = root.view.rootView
            val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            view.draw(android.graphics.Canvas(picture))
            File(target, "$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 90, it) }
        }
    }

    @Test
    fun `voices of the service are found by searching`() {
        val many = List(300) { TtsVoicePreset("id$it", "Voice $it · en, ${if (it % 2 == 0) "female" else "male"}") }
        show(voices = { many })
        rule.onNodeWithTag("voice_search").performTextInput("female 212")
        shot("voices")
        rule.onNodeWithText("Voice 212 · en, female").performClick()
        rule.runOnIdle { assertEquals("id212", voice) }
    }

    @Test
    fun `a voice of one's own works without a list and stays`() {
        val memory = TtsVoiceMemory(ApplicationProvider.getApplicationContext())
        var changes by mutableStateOf(0)
        show("HTTP 404", { changes; memory.own(config) + known }, { memory.add(config, it); voice = it; changes++ }, { changes; memory.own(config).map { it.id }.toSet() })
        rule.onNodeWithText("The service did not send a list: HTTP 404. You can still type in a voice.").assertExists()
        rule.onNodeWithTag("voice_search").performTextInput("my-clone")
        rule.onNodeWithText("Use “my-clone”").performClick()
        rule.runOnIdle { assertEquals("my-clone", voice) }
        rule.onNodeWithText("Your own").assertExists()
        shot("own")
        rule.onNodeWithTag("voice_search").performTextClearance()
        rule.onNodeWithText("am_adam").performClick()
        rule.runOnIdle { assertEquals("am_adam", voice) }
    }

    @Test
    fun `the row shows the voice and loading reports what went wrong`() {
        rule.setContent { MaterialTheme { CloudVoiceItem(config, known, voice, { voice = it }, load = { emptyList() }) } }
        rule.onNodeWithText("af_heart", useUnmergedTree = true).assertExists()
        val loading = VoiceLoading()
        kotlinx.coroutines.runBlocking { loading.run { throw TtsException("HTTP 401") } }
        assertEquals("HTTP 401", loading.problem)
        assertEquals(false, loading.running)
    }
}
