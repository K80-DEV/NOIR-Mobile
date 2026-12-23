package com.newoether.agora.data

import kotlinx.serialization.Serializable
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

@Serializable
data class LocalChatModelConfig(
    val id: String = UUID.randomUUID().toString(),
    val modelId: String,
    val alias: String,
    val localFilePath: String = "",
    val mmprojPath: String = "",
    val nCtx: Int = 2048,
    val temperature: Float = 0.7f,
    val topP: Float = 0.9f,
    val maxTokens: Int = 4096
)

internal fun String.isPixelTpuModelPath(): Boolean = endsWith(".litertlm", ignoreCase = true)

/** Whether the model can see images: with its own projector file, or built into the `.litertlm` file. */
internal fun LocalChatModelConfig.readsImages(): Boolean =
    if (localFilePath.isPixelTpuModelPath()) liteRtReadsImages(localFilePath) else mmprojPath.isNotBlank()

private val liteRtImageSupport = ConcurrentHashMap<Triple<String, Long, Long>, Boolean>()

/** A `.litertlm` file starts with a short list of its parts. */
internal fun liteRtReadsImages(path: String): Boolean {
    val file = File(path)
    return liteRtImageSupport.getOrPut(Triple(path, file.length(), file.lastModified())) {
        runCatching {
            RandomAccessFile(file, "r").use { input ->
                val start = ByteArray(32).also(input::readFully)
                val end = ByteBuffer.wrap(start).order(ByteOrder.LITTLE_ENDIAN).getLong(24)
                if (String(start, 0, 8, Charsets.US_ASCII) != "LITERTLM" || end !in 32L..1_048_576L) return@use false
                val parts = ByteArray((end - 32).toInt()).also(input::readFully)
                "tf_lite_vision_encoder" in String(parts, Charsets.ISO_8859_1)
            }
        }.getOrDefault(false)
    }
}
