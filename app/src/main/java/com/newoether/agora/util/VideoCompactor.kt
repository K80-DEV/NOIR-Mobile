package com.newoether.agora.util

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** Bitrate and picture size for a clip, chosen from its length only. */
internal data class VideoCompactionPlan(val bitrate: Int, val shortSide: Int)

/**
 * Makes a clip small enough to travel inside a chat request: an MP4 with H.264 and its sound.
 *
 * Alibaba refuses more than 10 MB of Base64, about 7 MB of file, so that is the goal. A long clip
 * stops shrinking at the lowest bitrate that is still useful and may then be larger.
 */
internal class VideoCompactor(private val context: Context) {
    /** Returns [source] itself when it is already small and widely readable. */
    suspend fun compact(source: String, durationMs: Long, outputOwner: Any?): String {
        val input = File(source)
        if (input.length() <= TARGET_BYTES && isPlainMp4(source)) return source
        val target = File(input.parentFile, "compact-${UUID.randomUUID()}.mp4")
        outputOwner?.let { AttachmentFiles.retainLivePath(it, target.absolutePath) }
        try {
            transcode(input, target, plan(durationMs))
            check(target.length() in 1..AttachmentFiles.MAX_ATTACHMENT_BYTES) { "Compacted video is unusable" }
            return target.absolutePath
        } catch (cancelled: CancellationException) {
            target.delete()
            throw cancelled
        } catch (failure: Exception) {
            target.delete()
            // The phone cannot convert this clip. A small one is still worth sending as it is.
            if (input.length() <= TARGET_BYTES) return source
            throw failure
        }
    }

    // Transformer belongs to one Looper thread and reports there; its work runs on its own threads.
    @OptIn(UnstableApi::class)
    private suspend fun transcode(input: File, target: File, plan: VideoCompactionPlan) {
        val shortSide = minOf(plan.shortSide, shortSide(input.path) ?: plan.shortSide)
        withContext(Dispatchers.Main) {
            suspendCancellableCoroutine { continuation ->
                val transformer = Transformer.Builder(context)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .setEncoderFactory(
                        DefaultEncoderFactory.Builder(context)
                            .setRequestedVideoEncoderSettings(
                                VideoEncoderSettings.Builder().setBitrate(plan.bitrate).build(),
                            ).build(),
                    )
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, result: ExportResult) {
                            if (continuation.isActive) continuation.resume(Unit)
                        }

                        override fun onError(
                            composition: Composition, result: ExportResult, exception: ExportException,
                        ) {
                            if (continuation.isActive) continuation.resumeWithException(exception)
                        }
                    }).build()
                val item = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(input)))
                    .setEffects(Effects(emptyList(), listOf(Presentation.createForShortSide(shortSide))))
                    .build()
                val composition = Composition.Builder(EditedMediaItemSequence.Builder(item).build())
                    .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
                    .build()
                continuation.invokeOnCancellation { context.mainExecutor().execute { transformer.cancel() } }
                transformer.start(composition, target.absolutePath)
            }
        }
    }

    private fun shortSide(source: String): Int? = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(source)
            fun size(key: Int) = retriever.extractMetadata(key)?.toIntOrNull()
            val width = size(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
            val height = size(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            if (width == null || height == null) null else minOf(width, height).takeIf { it > 0 }?.let { it - it % 2 }
        } finally {
            retriever.release()
        }
    }.getOrNull()

    private fun isPlainMp4(source: String): Boolean = runCatching {
        val brand = File(source).inputStream().use { input -> ByteArray(12).also { input.read(it) } }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(source)
            String(brand, 4, 4, Charsets.US_ASCII) == "ftyp" && String(brand, 8, 2, Charsets.US_ASCII) != "qt" &&
                (0 until extractor.trackCount).mapNotNull {
                    extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)
                }.filter { it.startsWith("video/") } == listOf(MimeTypes.VIDEO_H264)
        } finally {
            extractor.release()
        }
    }.getOrDefault(false)

    companion object {
        const val TARGET_BYTES = 7_000_000L
        private const val AUDIO_BITS = 130_000L

        fun plan(durationMs: Long): VideoCompactionPlan {
            val seconds = durationMs.coerceAtLeast(1_000L) / 1_000.0
            val bitrate = (TARGET_BYTES * 0.9 * 8 / seconds - AUDIO_BITS).toLong().coerceIn(250_000L, 2_000_000L)
            return VideoCompactionPlan(bitrate.toInt(), if (bitrate >= 1_000_000L) 720 else 480)
        }
    }
}

private fun Context.mainExecutor() = androidx.core.content.ContextCompat.getMainExecutor(this)
