package com.newoether.agora.meeting

import com.newoether.agora.speech.SpeechAudioFormat
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Samples per millisecond of the one format used here: 16 kHz, one channel, 16 bits. */
internal const val PER_MS = SpeechAudioFormat.SAMPLE_RATE / 1000

private const val HEADER = 44
private const val LARGEST = 0xFFFF_FFFFL - HEADER

private fun header(bytes: Long): ByteArray = ByteBuffer.allocate(HEADER).order(ByteOrder.LITTLE_ENDIAN).apply {
    put("RIFF".toByteArray()).putInt((36 + bytes).toInt()).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
    putInt(SpeechAudioFormat.SAMPLE_RATE).putInt(SpeechAudioFormat.BYTES_PER_SECOND).putShort(2).putShort(16)
    put("data".toByteArray()).putInt(bytes.toInt())
}.array()

/**
 * A recording that grows on disk. Nothing but the last moments is lost if the phone dies: the sizes in the header are
 * only written at the end, and [WavAudio] goes by the size of the file.
 */
internal class WavWriter(private val file: File) : Closeable {
    private val out = RandomAccessFile(file, "rw")

    init {
        // Goes on where an earlier part of the same recording ended.
        if (out.length() < HEADER) { out.setLength(0); out.write(header(0)) } else out.setLength(out.length() - (out.length() - HEADER) % 2)
        out.seek(out.length())
    }

    @get:Synchronized
    val samples: Long get() = (out.length() - HEADER) / 2

    @Synchronized
    fun write(samples: ShortArray, count: Int) {
        if (out.length() + count * 2L > LARGEST) throw IOException("The recording is too long")
        val bytes = ByteBuffer.allocate(count * 2).order(ByteOrder.LITTLE_ENDIAN)
        bytes.asShortBuffer().put(samples, 0, count)
        out.write(bytes.array())
    }

    @Synchronized
    override fun close() {
        val bytes = out.length() - HEADER
        out.seek(0)
        out.write(header(bytes))
        out.close()
    }
}

/** Any part of a recording, without ever loading all of it: three hours would not fit into the memory of an app. */
internal class WavAudio(private val file: File) : Closeable {
    private val input = RandomAccessFile(file, "r")
    val samples: Long = ((input.length() - HEADER) / 2).coerceAtLeast(0)
    val durationMs: Long get() = samples / PER_MS

    @Synchronized
    fun shorts(from: Long, count: Int): ShortArray {
        val start = from.coerceIn(0, samples)
        val size = minOf(count.toLong(), samples - start).toInt()
        val bytes = ByteArray(size * 2)
        input.seek(HEADER + start * 2)
        input.readFully(bytes)
        return ShortArray(size).also { ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer().get(it) }
    }

    fun floats(from: Long, count: Int): FloatArray = shorts(from, count).let { part -> FloatArray(part.size) { part[it] / 32768f } }

    /** What was said from [startMs] to [endMs]. */
    fun between(startMs: Long, endMs: Long): FloatArray = floats(startMs * PER_MS, ((endMs - startMs) * PER_MS).coerceIn(0, Int.MAX_VALUE.toLong()).toInt())

    override fun close() = input.close()
}

/**
 * Where to cut a recording into parts of at most [longestMs]: at the quietest moment of the last [searchMs], so no word is torn.
 */
internal fun quietCuts(audio: WavAudio, longestMs: Long, searchMs: Long): List<LongRange> {
    val parts = mutableListOf<LongRange>()
    var start = 0L
    while (audio.durationMs - start > longestMs) {
        val from = start + longestMs - searchMs
        val sound = audio.shorts(from * PER_MS, (searchMs * PER_MS).toInt())
        val cut = from + quietest(sound)
        parts += start..cut
        start = cut
    }
    if (audio.durationMs > start) parts += start..audio.durationMs
    return parts
}

/** The middle of the quietest tenth of a second, in milliseconds. */
internal fun quietest(sound: ShortArray): Long {
    val frame = FRAME_MS * PER_MS
    val best = (0 until (sound.size / frame).coerceAtLeast(1)).minBy { index ->
        var sum = 0L
        for (i in index * frame until minOf((index + 1) * frame, sound.size)) sum += sound[i].toLong() * sound[i]
        sum
    }
    return best * FRAME_MS.toLong() + FRAME_MS / 2
}

private const val FRAME_MS = 100
