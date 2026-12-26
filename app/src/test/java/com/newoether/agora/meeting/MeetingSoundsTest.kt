package com.newoether.agora.meeting

import java.io.File
import java.io.RandomAccessFile
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MeetingSoundsTest {
    @get:Rule val folder = TemporaryFolder()

    private fun wav(samples: ShortArray): File = folder.newFile().also { file -> file.delete(); WavWriter(file).use { it.write(samples, samples.size) } }

    @Test fun aRecordingGoesOnAndSurvivesACrash() {
        val file = File(folder.root, "a.wav")
        WavWriter(file).use { it.write(shortArrayOf(1, 2, 3, 9), 3); assertEquals(3, it.samples) }
        // The app died in the middle of a sample.
        RandomAccessFile(file, "rw").use { it.seek(it.length()); it.write(7) }
        WavWriter(file).also { it.write(shortArrayOf(4, -5), 2) }
        WavAudio(file).use { audio -> assertArrayEquals(shortArrayOf(1, 2, 3, 4, -5), audio.shorts(0, 100)); assertArrayEquals(shortArrayOf(3, 4), audio.shorts(2, 2)); assertEquals(0, audio.shorts(99, 5).size) }
        WavWriter(file).close()
        val bytes = file.readBytes()
        assertEquals("RIFF", String(bytes, 0, 4))
        assertEquals(10, bytes[40].toInt())
        assertEquals(54, bytes.size)
    }

    @Test fun cutsAreWhereItIsQuiet() {
        // Loud everywhere but at 9.4 seconds and at 17.2.
        val sound = ShortArray(25_000 * PER_MS) { i -> val ms = i / PER_MS; if (ms in 9_350..9_550 || ms in 17_200..17_400) 0 else if (i % 2 == 0) 9_000 else -9_000 }
        WavAudio(wav(sound)).use { audio ->
            val parts = quietCuts(audio, 10_000, 3_000)
            assertEquals(3, parts.size)
            assertEquals(0L, parts.first().first)
            assertEquals(25_000L, parts.last().last)
            assertTrue(parts[0].last in 9_350..9_550 && parts[1].last in 17_200..17_400)
            assertTrue(parts.zipWithNext().all { (a, b) -> a.last == b.first } && parts.all { it.last - it.first <= 10_000 })
            assertEquals(listOf(0L..25_000L), quietCuts(audio, 60_000, 3_000))
        }
    }

    @Test fun cleaningKeepsTheLength() {
        val sound = ShortArray(130_500 * PER_MS) { ((it / 160) % 100 * 100).toShort() }
        val asked = mutableListOf<Int>()
        val tool = object : NoiseTool {
            // Real filters return a little less or more than they got.
            override fun clean(samples: FloatArray): FloatArray { asked += samples.size; return samples.copyOf(samples.size - 100) }
            override fun close() = Unit
        }
        val out = File(folder.root, "clean.wav")
        WavAudio(wav(sound)).use { cleanAll(it, out, tool) {} }
        assertEquals(listOf(60, 62, 12).map { it * 16_000 }.dropLast(1), asked.dropLast(1))
        WavAudio(out).use { clean ->
            assertEquals(sound.size.toLong(), clean.samples)
            for (at in listOf(500L, 60L * 16_000 + 5, 121L * 16_000)) assertTrue(abs(clean.shorts(at, 1)[0] - sound[at.toInt()]) <= 1)
        }
    }

    @Test fun theQuietestMoment() {
        assertEquals(50, quietest(ShortArray(10)))
        assertEquals(250, quietest(ShortArray(500 * PER_MS) { if (it / PER_MS in 200..299) 1 else 500 }))
    }

    @Test fun resamplingKeepsTheTone() {
        for (rate in listOf(8_000, 22_050, 44_100, 48_000)) {
            val out = mutableListOf<Short>()
            val resampler = Resampler(rate, 1) { samples, count -> for (i in 0 until count) out += samples[i] }
            val tone = ShortArray(rate) { (sin(2 * PI * 440 * it / rate) * 10_000).toInt().toShort() }
            // In uneven pieces, as decoders deliver them.
            var at = 0
            while (at < tone.size) { val size = minOf(1_023, tone.size - at); resampler.add(tone.copyOfRange(at, at + size), size); at += size }
            resampler.finish()
            assertTrue("$rate: ${out.size}", abs(out.size - 16_000) <= 2)
            val crossings = (1 until out.size).count { out[it - 1] < 0 && out[it] >= 0 }
            assertTrue("$rate: $crossings", crossings in 438..441)
            assertTrue(out.drop(100).max() in 8_500..10_500)
        }
    }
}
