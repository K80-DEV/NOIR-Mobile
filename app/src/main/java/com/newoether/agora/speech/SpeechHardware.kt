package com.newoether.agora.speech

import android.content.Context
import android.content.SharedPreferences
import android.os.Process
import androidx.core.content.edit
import com.newoether.agora.api.HardwareAcceleration
import com.newoether.agora.api.local.LiteRtProcessor
import com.newoether.agora.api.local.tpuReady
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * What models for speech can run on. ONNX models reach the NPU, GPU or DSP through Android (NNAPI), if the phone has a
 * driver for that. Models in LiteRT format run on the GPU of most phones, and on the TPU of a Pixel.
 */
internal enum class SpeechProcessor(val label: String, val provider: String? = null, val liteRt: LiteRtProcessor? = null) {
    CPU("CPU", "cpu", LiteRtProcessor.CPU),
    XNNPACK("CPU (XNNPACK)", "xnnpack"),
    NNAPI("NPU / GPU (NNAPI)", "nnapi"),
    GPU("GPU", liteRt = LiteRtProcessor.GPU),
    TPU("TPU", liteRt = LiteRtProcessor.TPU),
}

/** One result of the comparison. [ms] is null if the model did not run there, and [right] says whether it heard the same as on the CPU. */
internal data class SpeechSpeed(val processor: SpeechProcessor, val ms: Long?, val right: Boolean)

/** Where NOIR calculates speech. Anything but the CPU has to be clearly faster and to hear the same. */
internal fun bestSpeechProcessor(results: List<SpeechSpeed>): SpeechProcessor {
    val cpu = results.find { it.processor == SpeechProcessor.CPU }?.ms
    val others = results.filter { it.processor != SpeechProcessor.CPU && it.ms != null && it.right }
    val fastest = others.minByOrNull { it.ms!! } ?: return SpeechProcessor.CPU
    return if (cpu == null || fastest.ms!! * CLEARLY < cpu) fastest.processor else SpeechProcessor.CPU
}

private const val CLEARLY = 1.2

/** Whether two transcripts say the same. Processors round differently, so a few letters may differ. */
internal fun sameSpeech(one: String, two: String): Boolean {
    fun letters(text: String) = text.lowercase().filter(Char::isLetterOrDigit).take(2_000)
    val a = letters(one)
    val b = letters(two)
    if (a.isEmpty() || b.isEmpty()) return a == b
    var row = IntArray(b.length + 1) { it }
    for (i in a.indices) {
        val next = IntArray(b.length + 1)
        next[0] = i + 1
        for (j in b.indices) next[j + 1] = minOf(next[j] + 1, row[j + 1] + 1, row[j] + if (a[i] == b[j]) 0 else 1)
        row = next
    }
    return row[b.length] <= maxOf(a.length, b.length) / 10
}

/**
 * Remembers what speech models run on. A faulty driver can end the whole app, which nothing can catch, so every run
 * outside the CPU leaves a mark first. If it is still there after a crash, that model never runs there again by itself.
 */
internal object SpeechHardware {
    data class State(
        /** Null lets NOIR measure and choose. */
        val choice: SpeechProcessor? = null,
        /** What was measured to be the best for a model, by its id. */
        val best: Map<String, SpeechProcessor> = emptyMap(),
        /** "model processor" that ended the app. */
        val crashed: Set<String> = emptySet(),
    )

    private const val CHOICE = "choice"
    private const val BEST = "best:"
    private const val RUNNING = "running"
    private const val PID = "pid"
    private const val CRASHED = "crashed"

    private val mutable = MutableStateFlow(State())
    val state: StateFlow<State> = mutable.asStateFlow()
    private var prefs: SharedPreferences? = null

    @Synchronized
    fun initialize(context: Context) {
        if (prefs != null) return
        val store = context.applicationContext.getSharedPreferences("speech_hardware", Context.MODE_PRIVATE)
        store.getString(RUNNING, null)?.let { running ->
            val crashed = HardwareAcceleration.endedBadly(context, store.getInt(PID, 0))
            store.edit(commit = true) {
                remove(RUNNING)
                if (crashed) {
                    putStringSet(CRASHED, store.getStringSet(CRASHED, null).orEmpty() + running)
                    remove(BEST + running.substringBefore(' '))
                }
            }
        }
        prefs = store
        mutable.value = State(
            store.getString(CHOICE, null)?.let(::named),
            store.all.mapNotNull { (key, value) -> if (key.startsWith(BEST)) named(value as? String)?.let { key.removePrefix(BEST) to it } else null }.toMap(),
            store.getStringSet(CRASHED, null).orEmpty(),
        )
    }

    private fun named(name: String?) = SpeechProcessor.entries.find { it.name == name }

    fun choose(processor: SpeechProcessor?) {
        // Someone who picks it again wants to try again.
        val crashed = state.value.crashed.filterNot { processor != null && it.endsWith(" " + processor.name) }.toSet()
        prefs?.edit { if (processor == null) remove(CHOICE) else putString(CHOICE, processor.name); putStringSet(CRASHED, crashed) }
        mutable.update { it.copy(choice = processor, crashed = crashed) }
    }

    /** What a model could run on here, the CPU first. A file made for the TPU runs nowhere else. */
    fun candidates(model: String, kind: LocalSpeechModelKind?, forTpu: Boolean, tpu: Boolean): List<SpeechProcessor> = when {
        kind != LocalSpeechModelKind.LITERT -> listOf(SpeechProcessor.CPU, SpeechProcessor.XNNPACK, SpeechProcessor.NNAPI)
        forTpu && tpu -> listOf(SpeechProcessor.TPU)
        forTpu -> listOf(SpeechProcessor.CPU)
        else -> listOf(SpeechProcessor.CPU, SpeechProcessor.GPU)
    }.filter { it == SpeechProcessor.CPU || it == SpeechProcessor.TPU || "$model ${it.name}" !in state.value.crashed }

    fun candidates(context: Context, model: LocalSpeechModel): List<SpeechProcessor> =
        candidates(model.id, model.kind, model.liteRt?.tensor != null, tpuReady(context))

    /** Where [model] runs now. Nobody has measured it if this is the CPU and [measured] says no. */
    fun processor(model: String, candidates: List<SpeechProcessor>): SpeechProcessor {
        val now = state.value
        return (now.choice ?: now.best[model])?.takeIf { it in candidates } ?: candidates.first()
    }

    fun shouldMeasure(model: String, candidates: List<SpeechProcessor>): Boolean =
        candidates.size > 1 && state.value.choice == null && model !in state.value.best

    fun report(model: String, results: List<SpeechSpeed>) {
        val best = bestSpeechProcessor(results)
        prefs?.edit { putString(BEST + model, best.name) }
        mutable.update { it.copy(best = it.best + (model to best)) }
    }

    /** Measure again, for example after a system update with a new driver. */
    fun forget() {
        prefs?.edit { state.value.best.keys.forEach { remove(BEST + it) }; remove(CRASHED) }
        mutable.update { it.copy(best = emptyMap(), crashed = emptySet()) }
    }

    /** Written straight to disk: after a crash there is no later. */
    fun <T> guard(model: String, processor: SpeechProcessor, work: () -> T): T {
        if (processor == SpeechProcessor.CPU || processor == SpeechProcessor.TPU) return work()
        prefs?.edit(commit = true) { putString(RUNNING, "$model ${processor.name}"); putInt(PID, Process.myPid()) }
        try {
            return work()
        } finally {
            prefs?.edit { remove(RUNNING) }
        }
    }
}
