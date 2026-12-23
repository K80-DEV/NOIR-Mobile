package com.newoether.agora.api

import com.newoether.agora.api.local.liteRtEmbeddings
import com.newoether.agora.data.isPixelTpuModelPath
import com.newoether.agora.util.DebugLog
import java.io.File
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

object LlamaEngine {
    private const val TAG = "LlamaEngine"

    private var nativeHandle: Long = 0L

    init {
        System.loadLibrary("c++_shared")
        System.loadLibrary("agora_llama")
    }

    private external fun nativeInitializeBackends(nativeLibraryDir: String): Boolean
    private external fun nativeLoadAccelerator(nativeLibraryDir: String, processor: Int): String?
    private external fun nativeCanOpenLibrary(name: String): Boolean
    private external fun nativeLoadModel(path: String, lastToken: Boolean): Long
    private external fun nativeFreeModel(handle: Long)
    private external fun nativeComputeEmbeddings(handle: Long, texts: Array<String>): Array<FloatArray?>?
    private external fun nativeGetEmbeddingDim(handle: Long): Int

    internal fun initializeBackends(nativeLibraryDir: String): Boolean =
        nativeInitializeBackends(nativeLibraryDir)

    /** Loads the driver of an accelerator. False if it does not work on this phone. */
    internal fun loadAccelerator(nativeLibraryDir: String, processor: LocalProcessor): Boolean =
        nativeLoadAccelerator(nativeLibraryDir, processor.ordinal) != null

    internal fun canOpenLibrary(name: String): Boolean = nativeCanOpenLibrary(name)

    fun isModelReady(modelPath: String): Boolean {
        return modelPath.isNotBlank() && File(modelPath).exists() && File(modelPath).length() > 0
    }

    suspend fun computeEmbedding(text: String, modelPath: String): FloatArray? {
        val results = computeEmbeddings(listOf(text), modelPath, query = true)
        return results.firstOrNull()
    }

    suspend fun computeEmbeddings(texts: List<String>, modelPath: String, query: Boolean = false): List<FloatArray?> {
        if (texts.isEmpty()) return emptyList()
        if (modelPath.isPixelTpuModelPath()) {
            return HardwareAcceleration.appContext?.let { liteRtEmbeddings(it, modelPath, texts, query) } ?: texts.map { null }
        }
        val caller = currentCoroutineContext()
        val start = System.currentTimeMillis()
        return LocalModelRuntime.runEmbedding(modelPath) {
            texts.map { com.newoether.agora.data.embeddingInput(modelPath, it, query) }.shortTogether().flatMap { group ->
                caller.ensureActive()
                val vectors = try {
                    nativeComputeEmbeddings(nativeHandle, group.toTypedArray())?.toList()
                } catch (e: Exception) {
                    DebugLog.e(TAG, "Embedding computation crashed", e)
                    null
                } ?: group.map { null }
                val missing = vectors.count { it == null }
                if (missing > 0) DebugLog.e(TAG, "No embedding for $missing of ${group.size} texts")
                vectors
            }
        }?.also {
            DebugLog.d(TAG, "Batch complete: ${texts.size} texts in ${System.currentTimeMillis() - start}ms")
        } ?: texts.map { null }
    }

    internal fun loadResident(modelPath: String): Boolean {
        check(nativeHandle == 0L) { "Embedding model already resident" }
        val start = System.currentTimeMillis()
        val model = com.newoether.agora.data.recommendedEmbedding(modelPath)
        nativeHandle = nativeLoadModel(modelPath, model?.modelId == "qwen3-embedding-0.6b")
        if (nativeHandle == 0L) {
            DebugLog.e(TAG, "Failed to load model (${System.currentTimeMillis() - start}ms)")
            return false
        }
        DebugLog.d(
            TAG,
            "Model loaded in ${System.currentTimeMillis() - start}ms, dim=${nativeGetEmbeddingDim(nativeHandle)}",
        )
        return true
    }

    internal fun unloadResident() {
        val handle = nativeHandle
        nativeHandle = 0L
        if (handle != 0L) nativeFreeModel(handle)
    }
}

/** Groups of up to 8 texts that are faster together. Long ones stay alone, so that stopping stays quick. */
internal fun List<String>.shortTogether(): List<List<String>> {
    val groups = mutableListOf<MutableList<String>>()
    var length = 0
    forEach { text ->
        if (groups.isEmpty() || groups.last().size == 8 || length + text.length > 800) {
            groups += mutableListOf<String>()
            length = 0
        }
        groups.last() += text
        length += text.length
    }
    return groups
}
