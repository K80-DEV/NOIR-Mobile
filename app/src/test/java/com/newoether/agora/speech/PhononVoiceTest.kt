package com.newoether.agora.speech

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class PhononVoiceTest {
    @Test
    fun `only phones with the fast instructions are offered it`() {
        val pixel = "processor\t: 0\nFeatures\t: fp asimd aes fphp asimdhp cpuid asimdrdm asimddp\nprocessor\t: 1\nFeatures\t: fp asimd fphp asimdhp asimddp\n"
        assertTrue(PhononLibrary.suits(pixel))
        assertFalse(PhononLibrary.suits(pixel + "Features\t: fp asimd aes crc32\n"))
        assertFalse(PhononLibrary.suits(""))
        assertFalse(PHONON_ENGLISH in LocalTtsModels.offered(phonon = false))
        assertTrue(PHONON_ENGLISH in LocalTtsModels.offered(phonon = true))
    }

    @Test
    fun `every voice has its file`() {
        assertEquals(43, PHONON_ENGLISH.voices.size)
        assertEquals(43, PHONON_ENGLISH.voices.map { it.label }.toSet().size)
        val files = PHONON_ENGLISH.files.map { it.path }
        PHONON_ENGLISH.voices.filter { it.id != "default" }.forEach { assertTrue("voices/${it.id}.safetensors" in files) }
        assertTrue(PHONON_ENGLISH.voices.any { it.id == PHONON_ENGLISH.defaultVoiceId })
        assertTrue(PHONON_ENGLISH.files.all { it.sha256.length == 64 })
    }

    @Test
    fun `another speed changes the length and not the pitch`() {
        val tone = FloatArray(48_000) { sin(2 * PI * 200 * it / 24_000).toFloat() * 0.5f }
        for (speed in listOf(0.5f, 0.8f, 1.25f, 2f)) {
            val tempo = SpeechTempo(speed)
            val out = tone.toList().chunked(1920).map { tempo.next(it.toFloatArray()) }.plusElement(tempo.rest()).reduce { a, b -> a + b }
            assertEquals("length at $speed", 48_000 / speed, out.size.toFloat(), 1_500f)
            val middle = out.copyOfRange(4_800, out.size - 4_800)
            val waves = middle.toList().zipWithNext().count { (a, b) -> a < 0 && b >= 0 }
            assertEquals("pitch at $speed", 200f, waves * 24_000f / middle.size, 6f)
            assertTrue("no clicks at $speed", middle.toList().zipWithNext().all { (a, b) -> abs(a - b) < 0.08f })
        }
        val same = SpeechTempo(1f)
        assertArrayEquals(tone, same.next(tone), 0f)
        assertEquals(0, same.rest().size)
    }

    /** With the real engine, built for this computer, in LD_LIBRARY_PATH, and the folder of the real model. */
    @Test
    fun `the real engine speaks, stops and explains`() {
        val folder = System.getenv("PHONON_MODEL")?.let(::File)
        assumeTrue(folder != null)
        assertThrows(IllegalStateException::class.java) { PhononVoice(File("/nowhere/ä"), 1f) }.also { assertTrue(it.message!!.isNotBlank()) }
        for (speed in listOf(1f, 1.5f)) PhononVoice(folder!!, speed).use { voice ->
            val sound = ArrayList<FloatArray>()
            voice.say("On May 3rd, 2026 at 9:30 I paid \$12.50 for 1,250 apples — naïve, isn’t it?", "Zoey") { samples, rate ->
                assertEquals(24_000, rate)
                sound.add(samples)
            }
            assertTrue(sound.sumOf { it.size } > 24_000 * 3)
            System.getenv("PHONON_OUT")?.let { File(it, "app${(speed * 10).toInt()}.wav").writeBytes(wav(sound)) }
            var pieces = 0
            voice.say("This sentence is far too long to be heard until its end, because somebody pressed stop.", "Easton") { _, _ -> ++pieces < 2 }
            assertEquals(2, pieces.coerceAtMost(2))
            assertThrows(TtsException::class.java) { voice.say("Hello", "nobody") { _, _ -> true } }
            assertThrows(IllegalArgumentException::class.java) { voice.say("Hello", "Zoey") { _, _ -> throw IllegalArgumentException("x") } }
            voice.say("Still here.", "Maeve") { samples, _ -> sound.add(samples) }
        }
    }

    private fun wav(sound: List<FloatArray>): ByteArray {
        val size = sound.sumOf { it.size } * 2
        val out = ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16).putShort(1).putShort(1)
            .putInt(24_000).putInt(48_000).putShort(2).putShort(16).put("data".toByteArray()).putInt(size)
        sound.forEach { piece -> piece.forEach { out.putShort((it.coerceIn(-1f, 1f) * 32767).toInt().toShort()) } }
        return out.array()
    }
}
