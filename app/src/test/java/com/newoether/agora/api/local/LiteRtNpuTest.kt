package com.newoether.agora.api.local

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Process
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.api.HardwareAcceleration
import com.newoether.agora.api.LocalProcessor
import com.newoether.agora.data.HubModel
import com.newoether.agora.data.HubSibling
import com.newoether.agora.data.ModelUse
import com.newoether.agora.data.pickPixelFiles
import com.newoether.agora.data.pixelGeneration
import com.newoether.agora.data.pixelModels
import java.io.File
import java.nio.file.Files
import java.nio.file.Paths
import java.security.MessageDigest
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowActivityManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LiteRtNpuTest {
    @get:Rule val temp = TemporaryFolder()
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val link = { target: String, path: String -> Files.createSymbolicLink(Paths.get(path), Paths.get(target)); Unit }

    @Test fun `knows whose NPU a phone has`() {
        assertEquals(NpuMaker.MEDIATEK, npuMaker("MT6991Z/CZA"))
        assertEquals(NpuMaker.QUALCOMM, npuMaker("SM8750-AB"))
        assertEquals(NpuMaker.QUALCOMM, npuMaker("SM6450"))
        for (chip in listOf("s5e9965", "Tensor G5", "GS201", "MT6877", "SM6375", "T760", "", null)) assertNull(chip, npuMaker(chip))
    }

    @Test fun `Snapdragon needs the library that the user imports`() {
        val libraries = temp.newFolder()
        val imported = temp.newFolder()
        assertNull(usableNpuMaker("MT6991", libraries, imported))
        NpuMaker.entries.forEach { File(libraries, it.library).createNewFile() }
        assertEquals(NpuMaker.MEDIATEK, usableNpuMaker("MT6991", libraries, imported))
        assertNull(usableNpuMaker("SM8750", libraries, imported))
        for (name in listOf("libQnnHtp.so", "libQnnSystem.so")) File(imported, name).createNewFile()
        assertEquals(NpuMaker.QUALCOMM, usableNpuMaker("SM8750", libraries, imported))
    }

    @Test fun `LiteRT only sees the library for this chip, also after an update of the app`() {
        fun install(name: String) = temp.newFolder(name).also { folder ->
            (NpuMaker.entries.map { it.library } + listOf("libLiteRtDispatch_GoogleTensor.so", "libother.so"))
                .forEach { File(folder, it).writeText("$name/$it") }
        }
        val old = install("old")
        val imported = temp.newFolder("imported")
        for (name in listOf("libQnnHtp.so", "source.txt")) File(imported, name).writeText("imported/$name")
        val folder = File(temp.root, "litert-npu")
        fun seen() = folder.listFiles()!!.associate { it.name to it.readText() }
        linkNpuLibraries(NpuMaker.MEDIATEK, old, imported, folder, link)
        assertEquals(mapOf("libLiteRtDispatch_MediaTek.so" to "old/libnoir_litert_mediatek.so"), seen())
        linkNpuLibraries(NpuMaker.MEDIATEK, old, imported, folder) { _, _ -> error("already there") }

        val new = install("new")
        old.deleteRecursively()
        linkNpuLibraries(NpuMaker.MEDIATEK, new, imported, folder, link)
        assertEquals(mapOf("libLiteRtDispatch_MediaTek.so" to "new/libnoir_litert_mediatek.so"), seen())
        linkNpuLibraries(NpuMaker.QUALCOMM, new, imported, folder, link)
        assertEquals(
            mapOf("libLiteRtDispatch_Qualcomm.so" to "new/libnoir_litert_qualcomm.so", "libQnnHtp.so" to "imported/libQnnHtp.so"), seen(),
        )
        assertTrue("the libraries themselves stay", new.listFiles()!!.size == 4 && imported.listFiles()!!.size == 2)
    }

    @Test fun `the app's own folder has only the library for Tensor under a name LiteRT looks for`() {
        val libraries = File("src/main/jniLibs/arm64-v8a")
        assertEquals(
            listOf("libLiteRtDispatch_GoogleTensor.so"),
            libraries.list()!!.filter { it.startsWith("libLiteRtDispatch") },
        )
        val notice = File("src/main/assets/noir-npu-notice.txt").readText()
        for (maker in NpuMaker.entries) {
            val sha = MessageDigest.getInstance("SHA-256").digest(File(libraries, maker.library).readBytes())
                .joinToString("") { "%02x".format(it) }
            assertTrue(maker.name, maker.library in notice && sha in notice)
        }
    }

    @Test fun `every phone gets its own files and never those of another chip`() {
        fun hub(id: String, vararg files: String) = HubModel(
            "litert-community/$id", "a", JsonPrimitive(false), null, siblings = files.map(::HubSibling),
        )
        val hub = listOf(
            hub("Qwen3-0.6B", "Qwen3-0.6B.litertlm", "Qwen3-0.6B.mediatek.mt6993.litertlm"),
            hub("LFM3-1.7B", "LFM3-1.7B_Qualcomm_SM8850.litertlm", "LFM3-1.7B_Google_Tensor_G6.litertlm"),
        )
        fun files(chip: String, pixel: Boolean = false) =
            pickPixelFiles(hub, pixelGeneration(chip), pixel = pixel).map { it.file to it.quantization }
        assertEquals(listOf("Qwen3-0.6B.mediatek.mt6993.litertlm" to "MT6993 NPU"), files("MT6993"))
        assertEquals(
            listOf("LFM3-1.7B_Qualcomm_SM8850.litertlm" to "SM8850 NPU", "Qwen3-0.6B.litertlm" to "GPU / CPU"), files("SM8850"),
        )
        assertEquals(listOf("Qwen3-0.6B.litertlm" to "GPU / CPU"), files(""))
        assertEquals(
            listOf("LFM3-1.7B_Google_Tensor_G6.litertlm" to "Tensor G6 TPU", "Qwen3-0.6B.litertlm" to "GPU / CPU"),
            files("Tensor G6", pixel = true),
        )
        for (chip in listOf("", "MT6991", "SM8750")) for (use in ModelUse.entries) {
            assertTrue("$chip $use", pixelModels(chip, use).isNotEmpty() && pixelModels(chip, use).all { it.tensor == null })
        }
    }

    @Test fun `a crash on the NPU rules it out for that model until it works again`() {
        HardwareAcceleration.initialize(context)
        HardwareAcceleration.choose(LocalProcessor.OPENCL)
        HardwareAcceleration.beginNpu("/a.litertlm")
        shadowOf(context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).addApplicationExitInfo(
            ShadowActivityManager.ApplicationExitInfoBuilder.newBuilder().setProcessName(context.packageName)
                .setPid(Process.myPid()).setReason(ApplicationExitInfo.REASON_CRASH_NATIVE).build(),
        )
        HardwareAcceleration.initialize(context)
        assertTrue(HardwareAcceleration.npuCrashed("/a.litertlm"))
        assertFalse(HardwareAcceleration.npuCrashed("/b.litertlm"))
        assertEquals("GGUF models are not affected", LocalProcessor.OPENCL, HardwareAcceleration.state.value.processor)
        HardwareAcceleration.npuWorked("/a.litertlm")
        assertFalse(HardwareAcceleration.npuCrashed("/a.litertlm"))

        HardwareAcceleration.beginNpu("/b.litertlm")
        HardwareAcceleration.endNpu()
        HardwareAcceleration.initialize(context)
        assertFalse(HardwareAcceleration.npuCrashed("/b.litertlm"))
    }
}
