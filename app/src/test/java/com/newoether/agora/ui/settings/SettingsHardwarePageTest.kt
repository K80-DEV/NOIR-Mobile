package com.newoether.agora.ui.settings

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.newoether.agora.api.HardwareAcceleration
import com.newoether.agora.api.LocalProcessor
import com.newoether.agora.api.LocalSpeed
import com.newoether.agora.api.PhoneHardware
import com.newoether.agora.api.ProcessorSupport
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w400dp-h1600dp-mdpi")
class SettingsHardwarePageTest {
    @get:Rule val compose = createComposeRule()

    private val moto = PhoneHardware(
        "SM6450", "Adreno (TM) 710", ProcessorSupport.UNTESTED, ProcessorSupport.UNSUPPORTED, 73, ProcessorSupport.NOT_IN_BUILD, false,
    )
    private var measured = emptyList<LocalSpeed>()
    private val chosen = mutableListOf<LocalProcessor?>()

    private fun show(
        phone: PhoneHardware = moto,
        state: HardwareAcceleration.State = HardwareAcceleration.State(),
        model: String? = "Tiny",
    ) = compose.setContent {
        MaterialTheme {
            HardwareSettings(phone, state, model, { chosen += it }, { measured = it }) {
                if (it == LocalProcessor.CPU) LocalSpeed(it, 8.25, 1.5, "One, two, three") else LocalSpeed(it, null)
            }
        }
    }

    private fun choice(name: String) = compose.onNode(hasText(name) and hasClickAction())

    @Test
    fun `offers the usable processors and hides the others`() {
        show()
        choice("NPU").assertDoesNotExist()
        compose.onNodeWithText("Hexagon v73", substring = true).assertExists()
        choice("GPU (Vulkan)").assertDoesNotExist()
        choice("GPU (OpenCL)").performClick()
        choice("Automatic").performClick()
        assertEquals(listOf(LocalProcessor.OPENCL, null), chosen)
    }

    @Test
    fun `speed test shows the answer and the failure`() {
        show()
        compose.onNodeWithText("Compare speed").performClick()
        compose.onNodeWithText("8.3 tokens per second, first word after 1.5 s\nOne, two, three").assertExists()
        compose.onNodeWithText("Could not run this model").assertExists()
        assertEquals(listOf(LocalProcessor.CPU, LocalProcessor.OPENCL), measured.map { it.processor })
    }

    @Test
    fun `automatic tests the phone once, without what crashed before`() {
        show(
            phone = moto.copy(vulkan = ProcessorSupport.UNTESTED),
            state = HardwareAcceleration.State(automatic = true, unsafe = setOf(LocalProcessor.OPENCL)),
        )
        compose.waitForIdle()
        assertEquals(listOf(LocalProcessor.CPU, LocalProcessor.VULKAN), measured.map { it.processor })
    }

    @Test
    fun `automatic does not repeat a finished test`() {
        show(state = HardwareAcceleration.State(automatic = true, tested = true))
        compose.waitForIdle()
        assertEquals(emptyList<LocalSpeed>(), measured)
    }

    @Test
    fun `speed test needs a model`() {
        show(model = null)
        compose.onNodeWithText("Import a GGUF model first").assertIsNotEnabled()
    }

    @Test
    fun `explains why the CPU is back`() {
        show(state = HardwareAcceleration.State(crashed = LocalProcessor.OPENCL))
        compose.onNodeWithText("while using the GPU (OpenCL)", substring = true).assertExists()
    }
}
