package com.newoether.agora.meeting

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer

/** Puts the sound of a recording under its video. Neither is compressed again. */
internal object MeetingVideo {
    /** The video begins [offsetMs] after the sound. */
    fun join(video: File, sound: File, offsetMs: Long, target: File, alive: () -> Unit = {}) {
        val part = File(target.path + ".new")
        val pictures = MediaExtractor()
        val audio = MediaExtractor()
        var muxer: MediaMuxer? = null
        try {
            pictures.setDataSource(video.path)
            audio.setDataSource(sound.path)
            val out = MediaMuxer(part.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { muxer = it }
            val shown = pictures.choose("video/")
            if (shown.containsKey(MediaFormat.KEY_ROTATION)) out.setOrientationHint(shown.getInteger(MediaFormat.KEY_ROTATION))
            val videoTrack = out.addTrack(shown)
            val audioTrack = out.addTrack(audio.choose("audio/"))
            out.start()
            val size = if (shown.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) shown.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
            val buffer = ByteBuffer.allocate(maxOf(size, 4 * 1024 * 1024))
            // One after the other in time, or players would have to jump around in the file.
            while (pictures.sampleTime >= 0 || audio.sampleTime >= 0) {
                alive()
                val soundAt = if (audio.sampleTime < 0) Long.MAX_VALUE else audio.sampleTime - offsetMs * 1000
                if (soundAt < 0) { audio.advance(); continue }
                val pictureAt = if (pictures.sampleTime < 0) Long.MAX_VALUE else pictures.sampleTime
                if (pictureAt <= soundAt) out.copy(pictures, videoTrack, pictureAt, buffer) else out.copy(audio, audioTrack, soundAt, buffer)
            }
            out.stop()
            if (!part.renameTo(target)) throw IOException("The video could not be saved")
        } catch (failure: IllegalStateException) {
            if (failure is kotlinx.coroutines.CancellationException) throw failure
            throw IOException("Sound and video could not be put together", failure)
        } catch (failure: IllegalArgumentException) {
            throw IOException("Sound and video could not be put together", failure)
        } finally {
            runCatching { muxer?.release() }
            pictures.release()
            audio.release()
            part.delete()
        }
    }

    private fun MediaExtractor.choose(kind: String): MediaFormat {
        for (index in 0 until trackCount) {
            val format = getTrackFormat(index)
            if (format.getString(MediaFormat.KEY_MIME)?.startsWith(kind) == true) { selectTrack(index); return format }
        }
        throw IOException("The recording is not complete")
    }

    private fun MediaMuxer.copy(from: MediaExtractor, track: Int, time: Long, buffer: ByteBuffer) {
        buffer.clear()
        val count = from.readSampleData(buffer, 0)
        if (count > 0) {
            val flags = if (from.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
            writeSampleData(track, buffer, MediaCodec.BufferInfo().apply { set(0, count, time, flags) })
        }
        from.advance()
    }
}
