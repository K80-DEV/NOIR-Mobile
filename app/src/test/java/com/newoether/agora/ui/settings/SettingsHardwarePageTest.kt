package com.newoether.agora.ui.settings

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.newoether.agora.api.HardwareAcceleration
import com.newoether.agora.api.LocalProcessor
import com.newoether.agora.api.LocalSpeed
import com.newoether.agora.api.PhoneHardware
import com.newoether.agora.api.ProcessorSupport
import com.newoether.agora.api.local.LiteRtProcessor
import com.newoether.agora.api.local.QualcommLibrary
import com.newoether.agora.data.LocalChatModelConfig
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
    private var measured = emptyList<LocalSpeed<LocalProcessor>>()
    private var liteRtMeasured = emptyList<LocalSpeed<LiteRtProcessor>>()
    private val tested = mutableListOf<String>()
    private val chosen = mutableListOf<LocalProcessor?>()

    private fun show(
        phone: PhoneHardware = moto,
        state: HardwareAcceleration.State = HardwareAcceleration.State(),
        models: List<LocalChatModelConfig> = listOf(model("Tiny")),
        liteRt: (LiteRtProcessor) -> LocalSpeed<LiteRtProcessor> = { LocalSpeed(it, null) },
    ) = compose.setContent {
        MaterialTheme {
            HardwareSettings(
                phone, state, models, { chosen += it }, { measured = it },
                measure = { model, processor ->
                    tested += model.alias
                    if (processor == LocalProcessor.CPU) LocalSpeed(processor, 8.25, 1.5, "One, two, three")
                    else LocalSpeed(processor, null)
                },
                onLiteRtMeasured = { _, results -> liteRtMeasured = results },
                measureLiteRt = { _, processor -> liteRt(processor) },
            )
        }
    }

    private fun model(name: String, file: String = "$name.gguf") =
        LocalChatModelConfig(id = name, modelId = name, alias = name, localFilePath = file)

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
        assertEquals(emptyList<LocalSpeed<LocalProcessor>>(), measured)
    }

    @Test
    fun `speed test needs a model`() {
        show(models = emptyList())
        compose.onNodeWithText("Import a GGUF model first").assertIsNotEnabled()
    }

    @Test
    fun `explains why the CPU is back`() {
        show(state = HardwareAcceleration.State(crashed = LocalProcessor.OPENCL))
        compose.onNodeWithText("while using the GPU (OpenCL)", substring = true).assertExists()
    }

    @Test
    fun `the user picks the model to test`() {
        show(models = listOf(model("Tiny"), model("Large"), model("Gemma", "gemma.litertlm")))
        compose.onNodeWithText("Tiny").performClick()
        compose.onNodeWithText("Large").performClick()
        compose.onAllNodesWithText("Compare speed").onFirst().performClick()
        compose.waitForIdle()
        assertEquals(setOf("Large"), tested.toSet())
    }

    @Test
    fun `a model built for the TPU is only tested there`() {
        show(moto.copy(pixelTpu = true), models = listOf(model("Gemma", "gemma.litertlm"))) {
            LocalSpeed(it, 20.0, 0.3, "One, two, three")
        }
        compose.onAllNodesWithText("Compare speed").onLast().performClick()
        compose.waitForIdle()
        assertEquals(listOf(LiteRtProcessor.TPU), liteRtMeasured.map { it.processor })
    }

    @Test
    fun `any other litertlm model is tested on the CPU and GPU and nonsense is marked`() {
        show(moto.copy(pixelTpu = true), models = listOf(model("Qwen", "qwen.litertlm"))) {
            when (it) {
                LiteRtProcessor.TPU -> LocalSpeed(it, null)
                LiteRtProcessor.CPU -> LocalSpeed(it, 9.0, 0.3, "One, two, three")
                LiteRtProcessor.GPU -> LocalSpeed(it, 30.0, 0.3, "ouslyously")
            }
        }
        compose.onAllNodesWithText("Compare speed").onLast().performClick()
        compose.waitForIdle()
        assertEquals(listOf(LiteRtProcessor.TPU, LiteRtProcessor.CPU, LiteRtProcessor.GPU), liteRtMeasured.map { it.processor })
        compose.onNodeWithText("Incompatible with TPU").assertExists()
        compose.onNodeWithText("Wrong answer. NOIR does not use this processor.\nouslyously").assertExists()
    }

    @Test
    fun `another phone calls it NPU`() {
        show(moto.copy(liteRtNpu = "MT6991"), models = listOf(model("Qwen", "qwen.litertlm"))) {
            LocalSpeed(it, if (it == LiteRtProcessor.TPU) null else 9.0, 0.3, "One, two, three")
        }
        compose.onNodeWithText("MT6991", substring = true).assertExists()
        compose.onAllNodesWithText("Compare speed").onLast().performClick()
        compose.waitForIdle()
        assertEquals(LiteRtProcessor.TPU, liteRtMeasured.first().processor)
        compose.onNodeWithText("Incompatible with NPU").assertExists()
    }

    @Test
    fun `without litertlm models there is no second test`() {
        show()
        compose.onNodeWithText("litertlm", substring = true).assertDoesNotExist()
    }

    @Test
    fun `the download needs the terms and the import does not`() {
        var imports = 0
        compose.setContent {
            MaterialTheme { SnapdragonNpuGroup(QualcommLibrary.State.NONE, false, null, { imports++ }, {}) }
        }
        compose.onNodeWithText("Remove").assertDoesNotExist()
        compose.onNodeWithText("Set up").performClick()
        compose.onNodeWithText("unclear whether it covers personal use", substring = true).assertExists()
        compose.onNodeWithText("Download (84 MB)").assertIsNotEnabled()
        compose.onNodeWithText("accept Qualcomm", substring = true).performClick()
        compose.onNodeWithText("Download (84 MB)").assertIsEnabled()
        compose.onNodeWithText("Import file").performClick()
        assertEquals(1, imports)
    }

    @Test
    fun `an unknown library stays usable, with a warning`() {
        var imported = false
        var removed = false
        compose.setContent {
            MaterialTheme {
                SnapdragonNpuGroup(QualcommLibrary.State.OTHER, false, null, {}, { removed = true })
                UnknownNpuFile({}, { imported = true })
            }
        }
        compose.onNodeWithText("does not recognize this library", substring = true).assertExists()
        compose.onNodeWithText("could read your chats and keys", substring = true).assertExists()
        compose.onNodeWithText("Import anyway").performClick()
        compose.onNodeWithText("Remove").performClick()
        assertEquals(true to true, imported to removed)
    }
}
