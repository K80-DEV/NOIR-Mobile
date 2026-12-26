package com.newoether.agora.meeting

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import com.newoether.agora.speech.SpeechAudioFormat
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Turns any sound into 16 kHz with one channel. Works on a stream, so nothing is torn between two parts. */
internal class Resampler(private val rate: Int, private val channels: Int, private val out: (ShortArray, Int) -> Unit) {
    private val step = rate.toDouble() / SpeechAudioFormat.SAMPLE_RATE
    /** Averages over one output sample when the source has more, which keeps high tones from turning into noise. */
    private val width = maxOf(1.0, step)
    private var seen = 0L
    private var made = 0L
    private var sum = 0.0
    private var weight = 0.0
    private var before = 0.0
    private val buffer = ShortArray(4096)
    private var filled = 0

    fun add(samples: ShortArray, count: Int) {
        for (frame in 0 until count / channels) {
            var mix = 0
            for (channel in 0 until channels) mix += samples[frame * channels + channel]
            one(mix.toDouble() / channels)
        }
    }

    private fun one(value: Double) {
        if (width > 1.0) {
            // This input covers the time from seen to seen + 1.
            var from = seen.toDouble()
            val to = from + 1
            while (true) {
                val end = (made + 1) * step
                val part = minOf(to, end) - from
                if (part > 0) { sum += value * part; weight += part }
                if (to < end) break
                emit(if (weight > 0) sum / weight else value)
                sum = 0.0
                weight = 0.0
                from = end
            }
        } else {
            while (made * step <= seen) {
                val at = (made * step - (seen - 1)).coerceIn(0.0, 1.0)
                emit(before + (value - before) * at)
            }
            before = value
        }
        seen++
    }

    private fun emit(value: Double) {
        buffer[filled++] = value.toInt().coerceIn(-32768, 32767).toShort()
        made++
        if (filled == buffer.size) finish()
    }

    fun finish() {
        if (filled > 0) out(buffer, filled)
        filled = 0
    }
}

/** Reads and writes sound files with what the phone brings along. */
internal object MeetingSound {
    private const val WAIT_US = 10_000L
    private const val BIT_RATE = 32_000

    /** Any sound or video file that Android can open becomes [target]. */
    fun decode(context: Context, source: Uri, target: File, alive: () -> Unit) = decode(target, alive) { it.setDataSource(context, source, null) }

    fun decode(source: File, target: File, alive: () -> Unit) = decode(target, alive) { it.setDataSource(source.path) }

    private fun decode(target: File, alive: () -> Unit, open: (MediaExtractor) -> Unit) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        target.delete()
        try {
            open(extractor)
            val track = (0 until extractor.trackCount).firstOrNull { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/") }
                ?: throw IOException("There is no sound in this file")
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            val decoder = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).also { codec = it }
            decoder.configure(format, null, null, 0)
            decoder.start()
            WavWriter(target).use { writer -> pump(extractor, decoder, writer, alive) }
        } catch (e: RuntimeException) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            throw IOException("This file could not be read as sound", e)
        } finally {
            codec?.let { runCatching { it.stop() }; it.release() }
            extractor.release()
        }
    }

    private fun pump(extractor: MediaExtractor, decoder: MediaCodec, writer: WavWriter, alive: () -> Unit) {
        val info = MediaCodec.BufferInfo()
        var resampler: Resampler? = null
        var float = false
        var allRead = false
        while (true) {
            alive()
            if (!allRead) {
                val index = decoder.dequeueInputBuffer(WAIT_US)
                if (index >= 0) {
                    val size = extractor.readSampleData(decoder.getInputBuffer(index)!!, 0)
                    allRead = size < 0
                    if (allRead) decoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    else decoder.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
                    extractor.advance()
                }
            }
            val index = decoder.dequeueOutputBuffer(info, WAIT_US)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) resampler = null
            if (index < 0) continue
            if (info.size > 0) {
                val active = resampler ?: decoder.outputFormat.let { format ->
                    float = format.containsKey(MediaFormat.KEY_PCM_ENCODING) && format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    Resampler(format.getInteger(MediaFormat.KEY_SAMPLE_RATE), format.getInteger(MediaFormat.KEY_CHANNEL_COUNT), writer::write).also { resampler = it }
                }
                val data = decoder.getOutputBuffer(index)!!.apply { position(info.offset); limit(info.offset + info.size) }
                val samples = shorts(data, float)
                active.add(samples, samples.size)
            }
            decoder.releaseOutputBuffer(index, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
        }
        resampler?.finish()
    }

    private fun shorts(data: ByteBuffer, float: Boolean): ShortArray {
        data.order(ByteOrder.nativeOrder())
        if (!float) return data.asShortBuffer().let { from -> ShortArray(from.remaining()).also(from::get) }
        val from = data.asFloatBuffer()
        return ShortArray(from.remaining()) { (from.get(it).coerceIn(-1f, 1f) * 32767).toInt().toShort() }
    }

    /** Writes the time from [startMs] to [endMs] as AAC, which is small and which every service and app understands. */
    fun encode(source: WavAudio, target: File, startMs: Long = 0, endMs: Long = source.durationMs, alive: () -> Unit = {}) {
        val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SpeechAudioFormat.SAMPLE_RATE, 1).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16_384)
        }
        val part = File(target.path + ".new")
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        val muxer = MediaMuxer(part.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        try {
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
            var position = startMs * PER_MS
            val end = minOf(endMs * PER_MS, source.samples)
            var track = -1
            var allRead = false
            val info = MediaCodec.BufferInfo()
            while (true) {
                alive()
                if (!allRead) {
                    val index = codec.dequeueInputBuffer(WAIT_US)
                    if (index >= 0) {
                        val input = codec.getInputBuffer(index)!!.apply { clear(); order(ByteOrder.nativeOrder()) }
                        val samples = source.shorts(position, minOf((input.remaining() / 2).toLong(), end - position).coerceAtLeast(0).toInt())
                        input.asShortBuffer().put(samples)
                        val time = (position - startMs * PER_MS) * 1000 / PER_MS
                        position += samples.size
                        allRead = position >= end || samples.isEmpty()
                        codec.queueInputBuffer(index, 0, samples.size * 2, time, if (allRead) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0)
                    }
                }
                val index = codec.dequeueOutputBuffer(info, WAIT_US)
                if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { track = muxer.addTrack(codec.outputFormat); muxer.start() }
                if (index < 0) continue
                if (info.size > 0 && info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0) muxer.writeSampleData(track, codec.getOutputBuffer(index)!!, info)
                codec.releaseOutputBuffer(index, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
            muxer.stop()
        } catch (e: IllegalStateException) {
            part.delete()
            if (e is kotlinx.coroutines.CancellationException) throw e
            throw IOException("The sound could not be compressed", e)
        } finally {
            runCatching { codec.stop() }
            codec.release()
            runCatching { muxer.release() }
        }
        if (!part.renameTo(target)) throw IOException("The sound could not be saved")
    }
}
