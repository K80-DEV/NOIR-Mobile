package com.newoether.agora.call

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class TalkSoundTest {
    private val out = ByteArrayOutputStream()
    private var gone = 0
    private fun sink(to: OutputStream = out) = TalkSound(to, { bytes, _ -> bytes to 24_000 }) { gone++ }
    private fun sound(vararg all: Int) = ByteArray(all.size * 2) { (all[it / 2] shr (8 * (it % 2))).toByte() }

    @Test fun theRateComesOnceAndFirst() {
        val sink = sink()
        assertTrue(sink.empty)
        sink.writePcm16(sound(1, -2), 0, 4, 24_000)
        sink.writePcm16(sound(3), 0, 2, 24_000)
        assertArrayEquals(byteArrayOf(0xC0.toByte(), 0x5D, 0, 0) + sound(1, -2, 3), out.toByteArray())
    }

    @Test fun anotherRateIsConverted() {
        assertArrayEquals(sound(0, 50, 100, 100), TalkSound.convert(sound(0, 100), 8_000, 16_000))
        assertArrayEquals(sound(-30_000, 30_000), TalkSound.convert(sound(-30_000, 0, 30_000, 5), 16_000, 8_000))
        val sink = sink()
        sink.writePcm16(sound(1), 0, 2, 16_000)
        sink.writePcm16(sound(0, 100), 0, 4, 8_000)
        assertEquals(4 + 2 + 8, out.size())
    }

    @Test fun packedSoundIsUnpacked() = runTest {
        sink().playEncodedAudio(sound(7, 8))
        assertArrayEquals(sound(7, 8), out.toByteArray().drop(4).toByteArray())
    }

    @Test fun aClosedPipeEndsTheVoice() {
        sink(object : OutputStream() { override fun write(b: Int) = throw IOException("closed") }).writePcm16(sound(1), 0, 2, 16_000)
        assertEquals(1, gone)
    }

    @Test fun tooMuchSoundIsRefused() {
        assertEquals(10, TalkSound.read(ByteArrayInputStream(ByteArray(10)), 10).size)
        assertThrows(IOException::class.java) { TalkSound.read(ByteArrayInputStream(ByteArray(11)), 10) }
    }
}
