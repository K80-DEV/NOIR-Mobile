package com.newoether.agora.call

import com.newoether.agora.speech.TtsAudioSink
import com.newoether.agora.speech.TtsException
import com.newoether.agora.speech.floatSamplesToPcm16
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/** Sends a voice to the other app while it is still being made. First the rate, then the sound. */
internal class TalkSound(private val out: OutputStream, private val decode: suspend (ByteArray, String) -> Pair<ByteArray, Int>, private val gone: () -> Unit) : TtsAudioSink {
    private var rate = 0
    val empty get() = rate == 0

    @Synchronized
    override fun writePcm16(bytes: ByteArray, offset: Int, length: Int, sampleRate: Int) {
        val whole = length and 1.inv()
        if (whole <= 0 || offset < 0 || offset + whole > bytes.size) return
        try {
            if (rate == 0) {
                rate = sampleRate
                out.write(ByteArray(4) { (sampleRate shr (8 * it)).toByte() })
            }
            if (sampleRate == rate) out.write(bytes, offset, whole) else out.write(convert(bytes.copyOfRange(offset, offset + whole), sampleRate, rate))
        } catch (_: IOException) {
            // The caller has begun to speak or has hung up. There is nobody left to make a voice for.
            gone()
        }
    }

    override fun writeFloatPcm(samples: FloatArray, sampleRate: Int) = floatSamplesToPcm16(samples).let { writePcm16(it, 0, it.size, sampleRate) }

    override suspend fun playEncodedAudio(bytes: ByteArray, extension: String) {
        val (sound, itsRate) = decode(bytes, extension)
        if (sound.isEmpty()) throw TtsException("The voice sent a sound that this phone cannot read")
        writePcm16(sound, 0, sound.size, itsRate)
    }

    companion object {
        /** A service may change its rate between two sentences. */
        fun convert(sound: ByteArray, from: Int, to: Int): ByteArray {
            val count = sound.size / 2
            fun at(i: Int) = i.coerceAtMost(count - 1).let { (sound[2 * it].toInt() and 0xFF) or (sound[2 * it + 1].toInt() shl 8) }
            val made = ByteArray((count.toLong() * to / from).toInt() * 2)
            for (i in 0 until made.size / 2) {
                val place = i.toDouble() * from / to
                val left = place.toInt()
                val value = (at(left) + (at(left + 1) - at(left)) * (place - left)).toInt()
                made[2 * i] = value.toByte()
                made[2 * i + 1] = (value shr 8).toByte()
            }
            return made
        }

        /** Never more than [most] bytes, whatever the other side sends. */
        fun read(input: InputStream, most: Int): ByteArray {
            val all = java.io.ByteArrayOutputStream()
            val part = ByteArray(16_384)
            while (true) {
                val count = input.read(part)
                if (count < 0) return all.toByteArray()
                if (all.size() + count > most) throw IOException("Too much sound at once")
                all.write(part, 0, count)
            }
        }
    }
}
