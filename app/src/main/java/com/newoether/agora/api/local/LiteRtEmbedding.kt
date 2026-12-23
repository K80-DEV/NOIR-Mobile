package com.newoether.agora.api.local

import android.content.Context
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.EmbeddingEngine
import com.google.ai.edge.litertlm.EmbeddingEngineConfig
import com.google.ai.edge.litertlm.InputData
import com.google.ai.edge.litertlm.LiteRtLmJniException
import com.newoether.agora.api.HardwareAcceleration
import com.newoether.agora.api.LocalModelRuntime
import com.newoether.agora.data.embeddingInput
import com.newoether.agora.util.DebugLog
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** True when this build can hand a model to the TPU of this phone. */
internal fun tpuReady(context: Context): Boolean = pixelTpuAvailable() &&
    File(context.applicationInfo.nativeLibraryDir, "libLiteRtDispatch_GoogleTensor.so").isFile

/**
 * Where models for search and speech can run, best first. A file for the TPU runs only there.
 * Not on the GPU: nobody would notice a wrong result, and the CPU is fast enough.
 */
internal fun liteRtToolOrder(tpu: Boolean): List<LiteRtProcessor> =
    listOfNotNull(LiteRtProcessor.TPU.takeIf { tpu }, LiteRtProcessor.CPU)

/** Opens a model on the first processor that takes it. */
internal fun <T> openOnFirst(order: List<LiteRtProcessor>, open: (LiteRtProcessor) -> T): T {
    var failure: Throwable? = null
    for (processor in order) {
        try {
            return open(processor)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            failure = error
        } catch (error: LinkageError) {
            failure = error
        }
        DebugLog.e("LiteRt", "The model does not run on the $processor", failure)
    }
    throw IllegalStateException("No processor could load the model", failure)
}

private fun openEmbedding(context: Context, path: String, order: List<LiteRtProcessor>): EmbeddingEngine = openOnFirst(order) { processor ->
    val engine = EmbeddingEngine(EmbeddingEngineConfig(
        modelPath = path,
        backend = if (processor == LiteRtProcessor.TPU) {
            Backend.NPU(nativeLibraryDir = npuLibraryDir(context))
        } else {
            Backend.CPU()
        },
        cacheDir = context.cacheDir.absolutePath,
    ))
    try {
        guardNpu(path, processor) { engine.initialize() }
        engine
    } catch (error: Throwable) {
        runCatching { engine.close() }
        throw error
    }
}

private val TOO_LONG = Regex("""sequence length \((\d+)\) exceeds maximum supported signature length \((\d+)\)""")

/** These models refuse a text that is too long, so cut its end off until it fits. */
internal fun embedShortened(text: String, embed: (String) -> FloatArray): FloatArray {
    var input = text
    while (true) {
        try {
            return embed(input)
        } catch (error: LiteRtLmJniException) {
            val (length, limit) = TOO_LONG.find(error.message.orEmpty())?.destructured ?: throw error
            // Some models only count a little past their limit, so the real length is unknown.
            val share = minOf(limit.toDouble() / length.toDouble() * 0.95, 0.75)
            val shorter = (input.length * share).toInt()
            if (shorter < 1) throw error
            input = input.take(shorter)
        }
    }
}

/** Leaves a mark while a model uses the TPU or NPU, because a faulty driver can take the whole app down. */
internal inline fun <T> guardNpu(path: String, processor: LiteRtProcessor?, block: () -> T): T {
    if (processor != LiteRtProcessor.TPU) return block()
    HardwareAcceleration.beginNpu(path)
    try {
        return block()
    } finally {
        HardwareAcceleration.endNpu()
    }
}

/** One vector for each text, or null where that failed. */
internal suspend fun liteRtEmbeddings(context: Context, path: String, texts: List<String>, query: Boolean): List<FloatArray?> {
    val caller = currentCoroutineContext()
    var results = texts.map<String, FloatArray?> { null }
    try {
        val order = liteRtToolOrder(npuReady(context, path))
        LocalModelRuntime.runLiteRt(
            path, window = 0, images = 0, order.map { it.name },
            open = { openEmbedding(context, path, order) },
        ) { engine ->
            // Which processor took the model is not known here. The mark also does no harm on the CPU.
            results = guardNpu(path, order.first()) { texts.map { text ->
                caller.ensureActive()
                try {
                    embedShortened(text) {
                        engine.computeEmbedding(listOf(InputData.Text(embeddingInput(path, it, query)))).embedding
                    }
                } catch (error: LiteRtLmJniException) {
                    DebugLog.e("LiteRt", "No embedding for a text of ${text.length} characters", error)
                    null
                }
            } }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        DebugLog.e("LiteRt", "The search model failed", error)
    } catch (error: LinkageError) {
        DebugLog.e("LiteRt", "LiteRT could not load", error)
    }
    return results
}
