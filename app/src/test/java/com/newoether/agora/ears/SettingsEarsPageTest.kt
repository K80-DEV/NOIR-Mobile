package com.newoether.agora.ears

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.newoether.agora.data.SpeechEngineType
import com.newoether.agora.data.SpeechRecognitionConfig
import com.newoether.agora.data.SpeechRecognitionSettings
import com.newoether.agora.speech.LocalSpeechModelStatus
import com.newoether.agora.speech.LocalSpeechModelStore
import com.newoether.agora.speech.LocalSpeechModels
import com.newoether.agora.ui.settings.SettingsEarsPage
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w400dp-h2000dp")
class SettingsEarsPageTest {
    @get:Rule
    val compose = createComposeRule()

    private val state = MutableStateFlow(EarsState())
    private val settings = MutableStateFlow(EarsSettings())
    private val status = MutableStateFlow<Map<String, LocalSpeechModelStatus>>(mapOf(LocalSpeechModels.ears.id to LocalSpeechModelStatus.Missing))
    private val bin = MutableStateFlow(0)
    private val recognition = MutableStateFlow(SpeechRecognitionSettings())
    private val kept = mockk<EarsPreferences>(relaxed = true) { every { this@mockk.settings } returns this@SettingsEarsPageTest.settings }
    private val ears = mockk<Ears>(relaxed = true) {
        every { name } returns "Juno"
        every { this@mockk.state } returns this@SettingsEarsPageTest.state
        every { preferences } returns kept
        every { writer() } answers { this@SettingsEarsPageTest.recognition.value.active }
        every { bin } returns this@SettingsEarsPageTest.bin
        every { recognition } returns this@SettingsEarsPageTest.recognition
    }
    private val models = mockk<LocalSpeechModelStore>(relaxed = true) { every { this@mockk.status } returns this@SettingsEarsPageTest.status }

    @Test
    fun `the page follows the name and what is going on`() {
        compose.setContent { SettingsEarsPage(ears, models) {} }
        compose.onNodeWithText("Juno is not listening").assertIsDisplayed()
        compose.onNodeWithText("Download").performScrollTo().performClick()
        verify { models.download(LocalSpeechModels.ears, any()) }
        status.value = mapOf(LocalSpeechModels.ears.id to LocalSpeechModelStatus.Installed)
        state.value = EarsState(EarsState.Phase.LISTENING)
        settings.value = EarsSettings(taught = Taught("Juno", listOf("JH UW1 N OW0")), lastUse = EarsUse(30, 1.5f, 4))
        compose.onNodeWithText("Juno is listening").assertIsDisplayed()
        compose.onNodeWithText("Download").assertDoesNotExist()
        compose.onNodeWithText("30 min used 1.5% of the battery. That is 3.0% per hour, with everything else that the phone did.").assertExists()
        compose.onNodeWithText("Again").assertExists()
        compose.onNodeWithText("Stop").performClick()
        verify { ears.stop(any()) }
    }

    @Test
    fun `a lesson for another name does not count`() {
        settings.value = EarsSettings(taught = Taught("Mara", listOf("M AA1 R AH0")))
        compose.setContent { SettingsEarsPage(ears, models) {} }
        compose.onNodeWithText("Teach").assertExists()
    }

    @Test
    fun `an online service is named, and nothing starts before the user agrees`() {
        val service = SpeechRecognitionConfig(name = "Mine", type = SpeechEngineType.CLOUD, baseUrl = "https://api.example.com/v1")
        recognition.value = SpeechRecognitionSettings(configs = listOf(service), activeId = service.id)
        compose.setContent { SettingsEarsPage(ears, models) {} }
        compose.onNodeWithText("Leaves this phone: api.example.com").assertExists()
        compose.onAllNodesWithText("Start")[0].performClick()
        compose.onNodeWithText("Cancel").performClick()
        verify(exactly = 0) { kept.agree(any()) }
        compose.onAllNodesWithText("Start")[0].performClick()
        compose.onNodeWithText("I understand, go on").performClick()
        verify { kept.agree("api.example.com") }
        compose.onAllNodesWithText("Start")[1].performScrollTo().performClick()
        compose.onNodeWithText("I understand, go on").performClick()
        verify { kept.agree("all api.example.com") }
    }

    @Test
    fun `a deleted recording can come back`() {
        compose.setContent { SettingsEarsPage(ears, models) {} }
        compose.onNodeWithText("Bring back").assertDoesNotExist()
        bin.value = 1
        compose.onNodeWithText("Bring back").performScrollTo().performClick()
        verify { ears.bringBack() }
    }
}
