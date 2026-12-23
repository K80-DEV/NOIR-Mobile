package com.newoether.agora.api

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.api.local.LiteRtProcessor
import com.newoether.agora.api.local.liteRtOrder
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HardwareAccelerationTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val state get() = HardwareAcceleration.state.value

    @Test
    fun `finds out what the Moto G Stylus 5G 2023 can do`() {
        assertEquals(ProcessorSupport.UNTESTED, openClSupport("Adreno (TM) 710", true) { true })
        assertEquals(73, hexagonVersion("SM6450"))
        assertEquals(ProcessorSupport.NOT_IN_BUILD, npuSupport(73, false) { true })
        assertEquals(ProcessorSupport.UNTESTED, npuSupport(73, true) { true })
    }

    @Test
    fun `offers only what can work`() {
        assertEquals(ProcessorSupport.READY, openClSupport("Adreno (TM) 750", true) { true })
        assertEquals(ProcessorSupport.UNSUPPORTED, openClSupport("Adreno (TM) 750", true) { false })
        assertEquals(ProcessorSupport.UNSUPPORTED, openClSupport("Adreno (TM) 619", true) { true })
        assertEquals(ProcessorSupport.UNSUPPORTED, openClSupport("Mali-G78", true) { true })
        assertEquals(ProcessorSupport.UNSUPPORTED, openClSupport(null, true) { true })
        assertEquals(ProcessorSupport.UNSUPPORTED, npuSupport(hexagonVersion("SM8475"), true) { true })
        assertEquals(ProcessorSupport.UNSUPPORTED, npuSupport(hexagonVersion("Tensor G4"), true) { true })
        assertEquals(79, hexagonVersion("SM8750-AB"))
    }

    @Test
    fun `uses the CPU until the user chooses and remembers the choice`() {
        HardwareAcceleration.initialize(context)
        assertEquals(HardwareAcceleration.State(), state)
        HardwareAcceleration.choose(LocalProcessor.OPENCL)
        HardwareAcceleration.initialize(context)
        assertEquals(HardwareAcceleration.State(LocalProcessor.OPENCL), state)
    }

    @Test
    fun `goes back to the CPU after a crash and says so until the next choice`() {
        interruptedRun(ApplicationExitInfo.REASON_CRASH_NATIVE)
        assertEquals(
            HardwareAcceleration.State(crashed = LocalProcessor.OPENCL, unsafe = setOf(LocalProcessor.OPENCL)), state,
        )
        HardwareAcceleration.initialize(context)
        assertEquals(LocalProcessor.OPENCL, state.crashed)
        HardwareAcceleration.choose(LocalProcessor.OPENCL)
        assertNull(state.crashed)
    }

    @Test
    fun `closing the app during an answer is not a crash`() {
        interruptedRun(ApplicationExitInfo.REASON_USER_REQUESTED)
        assertEquals(HardwareAcceleration.State(LocalProcessor.OPENCL), state)
    }

    @Test
    fun `a finished run leaves no mark`() {
        HardwareAcceleration.initialize(context)
        HardwareAcceleration.choose(LocalProcessor.OPENCL)
        HardwareAcceleration.begin(LocalProcessor.OPENCL)
        HardwareAcceleration.end()
        HardwareAcceleration.initialize(context)
        assertEquals(HardwareAcceleration.State(LocalProcessor.OPENCL), state)
    }

    @Test
    fun `speed counts the tokens after the first one`() {
        assertEquals(10.0, tokensPerSecond(21, 1_000_000_000, 3_000_000_000)!!, 0.001)
        assertNull(tokensPerSecond(1, 5, 5))
    }

    @Test
    fun `other phones can use Vulkan`() {
        assertEquals(ProcessorSupport.UNTESTED, vulkanSupport(inBuild = true, version12 = true))
        assertEquals(ProcessorSupport.UNSUPPORTED, vulkanSupport(inBuild = true, version12 = false))
        val pixel = PhoneHardware("Tensor G4", "Mali-G715", ProcessorSupport.UNSUPPORTED,
            ProcessorSupport.UNTESTED, null, ProcessorSupport.UNSUPPORTED, true)
        assertEquals(listOf(LocalProcessor.CPU, LocalProcessor.VULKAN), pixel.processors)
    }

    @Test
    fun `automatic only leaves the CPU for a clearly faster processor with a right answer`() {
        val cpu = LocalSpeed(LocalProcessor.CPU, 8.0, 1.0, "One, two, three")
        val vulkan = LocalSpeed(LocalProcessor.VULKAN, 20.0, 1.0, "one two three four")
        val nonsense = LocalSpeed(LocalProcessor.OPENCL, 90.0, 1.0, "@@@@")
        assertEquals(LocalProcessor.VULKAN, idealProcessor(listOf(cpu, vulkan, nonsense), LocalProcessor.CPU))
        assertEquals(LocalProcessor.CPU, idealProcessor(listOf(cpu, vulkan.copy(tokensPerSecond = 9.0)), LocalProcessor.CPU))
        assertEquals(LocalProcessor.CPU, idealProcessor(listOf(cpu, nonsense), LocalProcessor.CPU))
        assertEquals(LocalProcessor.CPU, idealProcessor(listOf(LocalSpeed(LocalProcessor.CPU, null)), LocalProcessor.CPU))

        HardwareAcceleration.initialize(context)
        HardwareAcceleration.reportSpeeds(listOf(cpu, vulkan))
        assertEquals("a test changes nothing by itself", LocalProcessor.CPU, state.processor)
        HardwareAcceleration.choose(LocalProcessor.CPU)
        HardwareAcceleration.reportSpeeds(listOf(cpu, vulkan))
        assertEquals(LocalProcessor.CPU, state.processor)
    }

    @Test
    fun `a processor that writes nonsense is given up even if the user chose it`() {
        val cpu = LocalSpeed(LocalProcessor.CPU, 16.5, 0.5, "1. One\n2. Two\n3. Three")
        val nonsense = LocalSpeed(LocalProcessor.VULKAN, 8.6, 1.1, "numericismsicallyicallyallyuously")
        assertEquals(setOf(LocalProcessor.VULKAN), wrongProcessors(listOf(cpu, nonsense), LocalProcessor.CPU))
        assertEquals("then the model is to blame", emptySet<LocalProcessor>(),
            wrongProcessors(listOf(cpu.copy(reply = "?"), nonsense), LocalProcessor.CPU))

        HardwareAcceleration.initialize(context)
        HardwareAcceleration.choose(LocalProcessor.VULKAN)
        HardwareAcceleration.reportSpeeds(listOf(cpu, nonsense))
        assertEquals(LocalProcessor.CPU, state.processor)
        HardwareAcceleration.initialize(context)
        assertEquals(LocalProcessor.CPU, state.processor)
        assertEquals(setOf(LocalProcessor.VULKAN), state.wrong)
        HardwareAcceleration.choose(LocalProcessor.VULKAN)
        assertEquals(HardwareAcceleration.State(LocalProcessor.VULKAN, tested = true), state)
    }

    @Test
    fun `an empty thought is not part of the answer`() {
        assertEquals("One", withoutThoughts("<think>\n\n</think>\n\nOne"))
        assertEquals("", withoutThoughts("<think>still thinking"))
        assertEquals("One <b>", withoutThoughts("One <b>"))
    }

    @Test
    fun `knows the files that PowerVR calculates wrongly`() {
        fun gguf(name: String, type: Int?) = File(context.cacheDir, name).apply {
            val key = if (type == null) byteArrayOf() else "general.file_type".toByteArray() +
                byteArrayOf(4, 0, 0, 0, type.toByte(), 0, 0, 0)
            writeBytes("GGUF1234".toByteArray() + key)
        }
        for (type in (10..18) + 21) assertTrue(isKQuant(gguf("a.gguf", type)))
        // F16, Q4_0, Q8_0. The number in the file counts, not the name.
        for (type in listOf(1, 2, 7)) assertFalse(isKQuant(gguf("b-Q4_K_M.gguf", type)))
        assertTrue(isKQuant(gguf("Qwen3.5-0.8B-Q4_K_M.gguf", null)))
        assertFalse(isKQuant(gguf("Qwen3.5-0.8B-Q4_0.gguf", null)))
        assertFalse(isKQuant(File("missing.gguf")))
        assertTrue(isPowerVr("PowerVR D-Series DXT-48-1536 MC1"))
        assertFalse(isPowerVr("Mali-G715") || isPowerVr(null))
    }

    @Test
    fun `automatic waits for a test and keeps its result`() {
        val cpu = LocalSpeed(LocalProcessor.CPU, 8.0, 1.0, "One, two, three")
        HardwareAcceleration.initialize(context)
        HardwareAcceleration.choose(null)
        assertEquals(HardwareAcceleration.State(automatic = true), state)
        HardwareAcceleration.reportSpeeds(listOf(cpu, cpu.copy(processor = LocalProcessor.VULKAN, tokensPerSecond = 20.0)))
        HardwareAcceleration.initialize(context)
        assertEquals(HardwareAcceleration.State(LocalProcessor.VULKAN, automatic = true, tested = true), state)
    }

    @Test
    fun `a processor that crashed stays out of automatic until it is chosen`() {
        HardwareAcceleration.initialize(context)
        HardwareAcceleration.begin(LocalProcessor.VULKAN)
        HardwareAcceleration.initialize(context)
        HardwareAcceleration.choose(null)
        assertEquals(setOf(LocalProcessor.VULKAN), state.unsafe)
        HardwareAcceleration.initialize(context)
        assertEquals(setOf(LocalProcessor.VULKAN), state.unsafe)
        HardwareAcceleration.choose(LocalProcessor.VULKAN)
        assertEquals(emptySet<LocalProcessor>(), state.unsafe)
    }

    @Test
    fun `litertlm models try the TPU, then the GPU, then the CPU`() {
        val auto = HardwareAcceleration.State(automatic = true)
        assertEquals(listOf(LiteRtProcessor.TPU, LiteRtProcessor.GPU, LiteRtProcessor.CPU), liteRtOrder(true, auto))
        assertEquals(listOf(LiteRtProcessor.GPU, LiteRtProcessor.CPU), liteRtOrder(false, auto))
        assertEquals(
            listOf(LiteRtProcessor.TPU, LiteRtProcessor.CPU),
            liteRtOrder(true, HardwareAcceleration.State(crashed = LocalProcessor.OPENCL)),
        )
        assertEquals(listOf(LiteRtProcessor.CPU), liteRtOrder(false, HardwareAcceleration.State()))
    }

    @Test
    fun `native code never picks an accelerator by itself`() {
        val chat = cpp("llama_chat_jni.cpp")
        assertTrue(chat.contains("model_params.devices = devices;"))
        assertTrue(chat.contains("ctx_params.type_v = GGML_TYPE_F16;"))
        assertTrue(cpp("llama_jni.cpp").contains("model_params.devices = cpu_only;"))
        // Names that llama.cpp would load at startup.
        val cmake = cpp("CMakeLists.txt")
        listOf("noir_opencl", "noir_vulkan", "noir_npu").forEach { assertTrue(cmake.contains("OUTPUT_NAME $it")) }
        val header = cpp("accelerator.h")
        LocalProcessor.entries.forEach {
            assertTrue(header.contains("constexpr int ${it.name} = ${it.ordinal};"))
        }
        assertFalse(File("src/main/jniLibs/arm64-v8a/libOpenCL.so").exists())
        assertTrue(File("build.gradle.kts").readText().contains("excludes += \"**/libOpenCL.so\""))
    }

    private fun cpp(name: String) = File("src/main/cpp", name).readText()

    private fun interruptedRun(reason: Int) {
        HardwareAcceleration.initialize(context)
        HardwareAcceleration.choose(LocalProcessor.OPENCL)
        HardwareAcceleration.begin(LocalProcessor.OPENCL)
        shadowOf(context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).addApplicationExitInfo(
            ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder()
                .setProcessName(context.packageName).setPid(Process.myPid()).setReason(reason).build(),
        )
        HardwareAcceleration.initialize(context)
    }
}
