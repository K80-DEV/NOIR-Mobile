package com.newoether.agora.api

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.GLES20
import android.os.Build
import android.os.Process
import android.system.Os
import androidx.core.content.edit
import com.newoether.agora.api.local.LiteRtProcessor
import com.newoether.agora.api.local.otherNpu
import com.newoether.agora.api.local.pixelTpuAvailable
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** What GGUF models run on. The order is known to accelerator.h. */
enum class LocalProcessor(val label: String) {
    CPU("CPU"),
    OPENCL("GPU (OpenCL)"),
    VULKAN("GPU (Vulkan)"),
    NPU("NPU"),
}

internal enum class ProcessorSupport { READY, UNTESTED, NOT_IN_BUILD, UNSUPPORTED }

internal data class PhoneHardware(
    val chip: String?,
    val gpuName: String?,
    val openCl: ProcessorSupport,
    val vulkan: ProcessorSupport,
    val hexagonVersion: Int?,
    val npu: ProcessorSupport,
    val pixelTpu: Boolean,
    /** The chip, if `.litertlm` models built for its NPU can run there. Pixels have [pixelTpu] instead. */
    val liteRtNpu: String? = null,
) {
    val processors: List<LocalProcessor> = buildList {
        add(LocalProcessor.CPU)
        if (openCl.usable) add(LocalProcessor.OPENCL)
        if (vulkan.usable) add(LocalProcessor.VULKAN)
        if (npu.usable) add(LocalProcessor.NPU)
    }
}

private val ProcessorSupport.usable get() = this == ProcessorSupport.READY || this == ProcessorSupport.UNTESTED

/** Snapdragon GPUs. llama.cpp lists a few as verified and does not expect phones before the 7 series to work. */
internal fun openClSupport(renderer: String?, inBuild: Boolean, openCl: () -> Boolean): ProcessorSupport {
    val model = Regex("Adreno\\D*(\\d{3})").find(renderer.orEmpty())?.groupValues?.get(1)?.toInt()
    return when {
        model == null || model < 700 -> ProcessorSupport.UNSUPPORTED
        !inBuild -> ProcessorSupport.NOT_IN_BUILD
        !openCl() -> ProcessorSupport.UNSUPPORTED
        model in setOf(750, 810, 830, 840) -> ProcessorSupport.READY
        else -> ProcessorSupport.UNTESTED
    }
}

/** Hexagon generation by chip, from Google's LiteRT list. llama.cpp needs 73 or newer. */
internal fun hexagonVersion(chip: String?): Int? = when (chip?.uppercase()?.take(6)) {
    "SM6450", "SM7435", "SM7550", "SM7675", "SM8550", "SM8635" -> 73
    "SM8650" -> 75
    "SM8750" -> 79
    "SM8845", "SM8850" -> 81
    "SM8950", "SM8975" -> 85
    "SM7425", "SM7450", "SM7475", "SM8450", "SM8475" -> 69
    else -> null
}

/** Any other GPU, and a second way for Snapdragon. llama.cpp needs Vulkan 1.2. */
internal fun vulkanSupport(inBuild: Boolean, version12: Boolean): ProcessorSupport = when {
    !version12 -> ProcessorSupport.UNSUPPORTED
    !inBuild -> ProcessorSupport.NOT_IN_BUILD
    else -> ProcessorSupport.UNTESTED
}

internal fun npuSupport(version: Int?, inBuild: Boolean, driver: () -> Boolean): ProcessorSupport = when {
    version == null || version < 73 -> ProcessorSupport.UNSUPPORTED
    !inBuild -> ProcessorSupport.NOT_IN_BUILD
    !driver() -> ProcessorSupport.UNSUPPORTED
    else -> ProcessorSupport.UNTESTED
}

/** The GPU of the Pixel 10 and newer. */
internal fun isPowerVr(gpuName: String?): Boolean = gpuName.orEmpty().contains("PowerVR", ignoreCase = true)

/**
 * Whether a GGUF file is one of the types from Q2_K to Q6_K. PowerVR GPUs calculate these wrongly
 * with Vulkan, while Q4_0 and Q8_0 work:
 * https://forums.imgtec.com/t/4291
 */
internal fun isKQuant(file: File): Boolean = runCatching {
    val start = file.inputStream().use { input ->
        val buffer = ByteArray(262_144)
        var size = 0
        while (size < buffer.size) {
            val read = input.read(buffer, size, buffer.size - size)
            if (read < 0) break
            size += read
        }
        buffer.copyOf(size)
    }
    // The key is followed by its type, 4 for a whole number, and then by the number itself.
    val key = "general.file_type"
    val at = String(start, Charsets.ISO_8859_1).indexOf(key)
    if (at < 0) return@runCatching Regex("Q[2-6]_K", RegexOption.IGNORE_CASE).containsMatchIn(file.name)
    val value = ByteBuffer.wrap(start, at + key.length, 8).order(ByteOrder.LITTLE_ENDIAN)
    value.getInt() == 4 && value.getInt() in (10..18) + 21
}.getOrDefault(false)

/**
 * Which processor runs GGUF models: the CPU, until the user chooses something else. The choice
 * belongs to the phone, so it is not part of backups.
 *
 * A faulty graphics driver can take the whole app down, which no exception handler can prevent.
 * Every accelerated run therefore leaves a mark first. If the mark is still there at the next start
 * and Android confirms a crash, the choice goes back to the CPU.
 */
internal object HardwareAcceleration {
    data class State(
        /** What GGUF models run on. */
        val processor: LocalProcessor = LocalProcessor.CPU,
        /** Whether NOIR picked [processor] itself. */
        val automatic: Boolean = false,
        /** Whether a speed test has shown which processor is best. */
        val tested: Boolean = false,
        val crashed: LocalProcessor? = null,
        /** The processor that could not load the last model, so that the CPU was used. */
        val refused: LocalProcessor? = null,
        /** Crashed the app before. Not tested again unless the user chooses it. */
        val unsafe: Set<LocalProcessor> = emptySet(),
        /** Wrote nonsense in the last speed test. */
        val wrong: Set<LocalProcessor> = emptySet(),
    )

    private const val CHOICE = "processor"
    private const val AUTOMATIC = "AUTOMATIC"
    private const val FASTEST = "fastest"
    private const val RUNNING = "running"
    private const val RUNNING_PID = "running_pid"
    private const val CRASHED = "crashed"
    private const val UNSAFE = "unsafe"
    private const val WRONG = "wrong"
    private const val LITERT = "litert:"
    private const val NPU_RUNNING = "npu_running"
    private const val NPU_CRASHED = "npu_crashed"

    private val mutable = MutableStateFlow(State())
    val state: StateFlow<State> = mutable.asStateFlow()

    private var prefs: SharedPreferences? = null
    private var nativeLibraryDir = ""
    private var vulkan12 = false

    /** For models in LiteRT format. Kept here because touching [LlamaEngine] loads its native library. */
    @Volatile
    internal var appContext: Context? = null
        private set

    fun initialize(context: Context) {
        appContext = context.applicationContext
        val store = context.getSharedPreferences("hardware_acceleration", Context.MODE_PRIVATE)
        prefs = store
        nativeLibraryDir = context.applicationInfo.nativeLibraryDir.orEmpty()
        vulkan12 = context.packageManager
            .hasSystemFeature(PackageManager.FEATURE_VULKAN_HARDWARE_VERSION, 0x402000)
        // Compiled GPU programs, so that only the first start has to wait for them.
        runCatching {
            Os.setenv("GGML_OPENCL_KERNEL_CACHE_DIR", File(context.cacheDir, "gpu-programs").path, true)
        }
        val interrupted = store.processor(RUNNING)
        if (interrupted != null) {
            val crashed = endedBadly(context, store.getInt(RUNNING_PID, 0))
            store.edit(commit = true) {
                remove(RUNNING)
                if (crashed) {
                    remove(FASTEST)
                    remove(CHOICE)
                    putString(CRASHED, interrupted.name)
                    putStringSet(UNSAFE, (store.processors(UNSAFE) + interrupted).map { it.name }.toSet())
                }
            }
        }
        store.getString(NPU_RUNNING, null)?.let { path ->
            val crashed = endedBadly(context, store.getInt(RUNNING_PID, 0))
            store.edit(commit = true) {
                remove(NPU_RUNNING)
                if (crashed) putStringSet(NPU_CRASHED, store.getStringSet(NPU_CRASHED, null).orEmpty() + path)
            }
        }
        val automatic = store.getString(CHOICE, null) == AUTOMATIC
        mutable.value = State(
            processor = store.processor(if (automatic) FASTEST else CHOICE) ?: LocalProcessor.CPU,
            automatic = automatic,
            tested = store.contains(FASTEST),
            crashed = store.processor(CRASHED),
            unsafe = store.processors(UNSAFE),
            wrong = store.processors(WRONG),
        )
    }

    /** Null lets NOIR pick, which needs a speed test. */
    fun choose(processor: LocalProcessor?) {
        val unsafe = state.value.unsafe - setOfNotNull(processor)
        val wrong = state.value.wrong - setOfNotNull(processor)
        prefs?.edit {
            putString(CHOICE, processor?.name ?: AUTOMATIC)
            putStringSet(UNSAFE, unsafe.map { it.name }.toSet())
            putStringSet(WRONG, wrong.map { it.name }.toSet())
            remove(CRASHED)
        }
        mutable.update {
            State(processor ?: LocalProcessor.CPU, processor == null, it.tested, unsafe = unsafe, wrong = wrong)
        }
        if (processor == null) resolve(phone)
    }

    /** The processor for the next model. The first call takes a moment, because it asks the phone. */
    fun processor(): LocalProcessor {
        if (state.value.automatic) resolve(phone)
        return state.value.processor
    }

    /** The processor for the model in [modelPath], which is the CPU if the GPU is known to calculate it wrongly. */
    fun processor(modelPath: String): LocalProcessor {
        val processor = processor()
        return if (processor == LocalProcessor.VULKAN && isPowerVr(phone.gpuName) && isKQuant(File(modelPath))) {
            LocalProcessor.CPU
        } else {
            processor
        }
    }

    /** The winner of the speed test. Without one there is no proof that anything beats the CPU. */
    private fun resolve(hardware: PhoneHardware) = mutable.update {
        val tested = prefs?.processor(FASTEST)?.takeIf { it in hardware.processors }
        if (it.automatic) it.copy(processor = tested ?: LocalProcessor.CPU) else it
    }

    /** A processor that wrote nonsense is given up, even if the user chose it. */
    fun reportSpeeds(results: List<LocalSpeed<LocalProcessor>>) {
        val ideal = idealProcessor(results, LocalProcessor.CPU)
        val wrong = wrongProcessors(results, LocalProcessor.CPU)
        val giveUp = !state.value.automatic && state.value.processor in wrong
        prefs?.edit {
            putString(FASTEST, ideal.name)
            putStringSet(WRONG, wrong.map { it.name }.toSet())
            if (giveUp) remove(CHOICE)
        }
        mutable.update {
            it.copy(
                processor = if (it.automatic) ideal else if (giveUp) LocalProcessor.CPU else it.processor,
                tested = true,
                wrong = wrong,
            )
        }
    }

    /** What the speed test found best for one `.litertlm` model. */
    fun rememberLiteRt(path: String, processor: LiteRtProcessor) {
        prefs?.edit { putString(LITERT + path, processor.name) }
    }

    fun rememberedLiteRt(path: String): LiteRtProcessor? =
        prefs?.getString(LITERT + path, null)?.let { name -> LiteRtProcessor.entries.find { it.name == name } }

    /** Written straight to disk: after a crash there is no later. */
    fun begin(processor: LocalProcessor) {
        prefs?.edit(commit = true) {
            putString(RUNNING, processor.name)
            putInt(RUNNING_PID, Process.myPid())
        }
    }

    fun end() {
        prefs?.edit { remove(RUNNING) }
    }

    /** The same mark for one `.litertlm` model on the TPU or NPU. A crash there says nothing about other models. */
    fun beginNpu(path: String) {
        prefs?.edit(commit = true) {
            putString(NPU_RUNNING, path)
            putInt(RUNNING_PID, Process.myPid())
        }
    }

    fun endNpu() {
        prefs?.edit { remove(NPU_RUNNING) }
    }

    fun npuCrashed(path: String): Boolean = path in prefs?.getStringSet(NPU_CRASHED, null).orEmpty()

    /** Another library deserves another try. */
    fun forgetNpuCrashes() {
        prefs?.edit { remove(NPU_CRASHED) }
    }

    /** The speed test may try again, and it worked. */
    fun npuWorked(path: String) {
        val crashed = prefs?.getStringSet(NPU_CRASHED, null).orEmpty()
        if (path in crashed) prefs?.edit { putStringSet(NPU_CRASHED, crashed - path) }
    }

    fun reportLoad(asked: LocalProcessor, used: LocalProcessor) =
        mutable.update { it.copy(refused = asked.takeIf { asked != used }) }

    /** Takes a moment the first time: asks the graphics driver for its name. */
    private val detected: PhoneHardware by lazy(::detect)

    /** The user can add or remove the library for the Snapdragon NPU at any time. */
    val phone: PhoneHardware get() = detected.copy(liteRtNpu = appContext?.let(::otherNpu))

    private fun detect(): PhoneHardware {
        val chip = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL.takeIf { it != Build.UNKNOWN } else null
        val gpuName = runCatching(::readGpuName).getOrNull()
        val version = hexagonVersion(chip)
        return PhoneHardware(
            chip = chip,
            gpuName = gpuName,
            openCl = openClSupport(gpuName, inBuild("libnoir_opencl.so")) { canOpen("libOpenCL.so") },
            vulkan = vulkanSupport(inBuild("libnoir_vulkan.so"), vulkan12),
            hexagonVersion = version,
            npu = npuSupport(version, inBuild("libnoir_npu.so")) { canOpen("libcdsprpc.so") },
            pixelTpu = pixelTpuAvailable(),
        )
    }

    private fun inBuild(library: String) = File(nativeLibraryDir, library).isFile

    private fun canOpen(library: String) = try {
        LlamaEngine.canOpenLibrary(library)
    } catch (_: LinkageError) {
        false
    }

    private fun SharedPreferences.processor(key: String) =
        getString(key, null)?.let { name -> LocalProcessor.entries.find { it.name == name } }

    private fun SharedPreferences.processors(key: String) =
        getStringSet(key, null).orEmpty().mapNotNull { name -> LocalProcessor.entries.find { it.name == name } }.toSet()

    internal fun endedBadly(context: Context, pid: Int): Boolean {
        if (Build.VERSION.SDK_INT < 30) return true
        val exit = runCatching {
            context.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(null, pid, 1).firstOrNull()
        }.getOrNull() ?: return true
        return isCrash(exit.reason)
    }

    internal fun isCrash(reason: Int): Boolean = reason in setOf(
        ApplicationExitInfo.REASON_CRASH,
        ApplicationExitInfo.REASON_CRASH_NATIVE,
        ApplicationExitInfo.REASON_SIGNALED,
        ApplicationExitInfo.REASON_ANR,
        ApplicationExitInfo.REASON_LOW_MEMORY,
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE,
    )

    private fun readGpuName(): String? {
        val display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        if (!EGL14.eglInitialize(display, IntArray(1), 0, IntArray(1), 0)) return null
        val configs = arrayOfNulls<EGLConfig>(1)
        val wanted = intArrayOf(
            EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_PBUFFER_BIT, EGL14.EGL_NONE,
        )
        EGL14.eglChooseConfig(display, wanted, 0, configs, 0, 1, IntArray(1), 0)
        val config = configs[0] ?: return null
        val surface = EGL14.eglCreatePbufferSurface(
            display, config, intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0,
        )
        val egl = EGL14.eglCreateContext(
            display, config, EGL14.EGL_NO_CONTEXT,
            intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0,
        )
        try {
            if (!EGL14.eglMakeCurrent(display, surface, surface, egl)) return null
            return GLES20.glGetString(GLES20.GL_RENDERER)
        } finally {
            // The display stays open. The user interface draws with it too.
            EGL14.eglMakeCurrent(
                display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT,
            )
            EGL14.eglDestroyContext(display, egl)
            EGL14.eglDestroySurface(display, surface)
        }
    }
}
