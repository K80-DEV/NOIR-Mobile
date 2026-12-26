package com.newoether.agora.speech

import android.system.Os
import java.io.File
import kotlin.math.roundToInt

/**
 * The voice engine Phonon by Gradium, on the processor. native/phonon/noir_phonon.c has the other side.
 * One call at a time, and none after [close].
 */
internal object PhononLibrary {
    fun interface Sink {
        /** Gets the audio in pieces and returns false to stop. */
        @androidx.annotation.Keep
        fun onSound(samples: FloatArray): Boolean
    }

    const val SAMPLE_RATE = 24_000
    private const val THREADS = "2"

    /** Without these two instructions of newer processors the library would crash. Phones have them since about 2019. */
    val runsHere: Boolean by lazy {
        "arm64-v8a" in android.os.Build.SUPPORTED_ABIS && suits(runCatching { File("/proc/cpuinfo").readText() }.getOrDefault(""))
    }

    fun suits(cpuInfo: String): Boolean {
        val cores = cpuInfo.lines().filter { it.startsWith("Features") }.map { it.substringAfter(':').trim().split(' ') }
        return cores.isNotEmpty() && cores.all { "asimddp" in it && "asimdhp" in it && "fphp" in it }
    }

    private val loaded by lazy {
        // It takes one thread for each core otherwise, and the slow cores of a phone hold the fast ones up.
        runCatching { Os.setenv("RAYON_NUM_THREADS", THREADS, true) }
        System.loadLibrary("noir_phonon")
    }

    fun openFolder(folder: File, language: String): Long {
        loaded
        val handle = open(text(folder.path), text(language))
        check(handle != 0L) { String(problem(0)) }
        return handle
    }

    fun text(value: String): ByteArray = value.replace('\u0000', ' ').toByteArray() + 0

    external fun open(folder: ByteArray, language: ByteArray): Long
    external fun voice(handle: Long, name: ByteArray): Boolean
    external fun speak(handle: Long, text: ByteArray, sink: Sink): Boolean
    external fun problem(handle: Long): ByteArray
    external fun close(handle: Long)
}

internal class PhononVoice(folder: File, private val speed: Float) : PhoneVoice {
    private val handle = PhononLibrary.openFolder(folder, "en")
    @Volatile private var stopped = false

    override fun say(text: String, voice: String, play: (FloatArray, Int) -> Boolean) {
        stopped = false
        done(PhononLibrary.voice(handle, PhononLibrary.text(voice)))
        val tempo = SpeechTempo(speed)
        done(PhononLibrary.speak(handle, PhononLibrary.text(text)) { !stopped && play(tempo.next(it), PhononLibrary.SAMPLE_RATE) })
        if (!stopped) play(tempo.rest(), PhononLibrary.SAMPLE_RATE)
    }

    private fun done(ok: Boolean) {
        if (!ok) throw TtsException(String(PhononLibrary.problem(handle)))
    }

    override fun stop() {
        stopped = true
    }

    override fun close() = PhononLibrary.close(handle)
}

/**
 * Makes speech faster or slower without changing how high it is, for a voice that cannot do that. It puts short pieces
 * together again at another distance, each one where it fits best to the one before.
 */
internal class SpeechTempo(speed: Float) {
    private val same = speed == 1f
    private val step = HALF * speed
    private var input = FloatArray(0)
    /** Where the next piece should begin in [input]. */
    private var place = 0.0
    /** How the last piece would have gone on. */
    private var tail: FloatArray? = null

    fun next(samples: FloatArray): FloatArray {
        if (same) return samples
        input += samples
        val pieces = ArrayList<FloatArray>()
        while (place.roundToInt() + SEARCH + 2 * HALF <= input.size) pieces += piece()
        val used = (place.roundToInt() - SEARCH).coerceIn(0, input.size)
        input = input.copyOfRange(used, input.size)
        place -= used
        return join(pieces)
    }

    /** What is left at the end. */
    fun rest(): FloatArray {
        if (same) return FloatArray(0)
        val end = tail
        val left = (input.size - place.roundToInt()).coerceAtLeast(0)
        input += FloatArray(SEARCH + 2 * HALF)
        val pieces = ArrayList<FloatArray>()
        repeat(Math.ceil((left / step).toDouble()).toInt()) { pieces += piece() }
        if (pieces.isEmpty() && end != null) pieces += end
        return join(pieces)
    }

    private fun piece(): FloatArray {
        val wanted = place.roundToInt()
        val before = tail
        val start = if (before == null) wanted else ((wanted - SEARCH).coerceAtLeast(0)..(wanted + SEARCH).coerceAtMost(input.size - 2 * HALF)).maxBy { likeness(before, it) }
        val out = FloatArray(HALF) { i ->
            if (before == null) input[start + i] else before[i] + (input[start + i] - before[i]) * i / HALF
        }
        tail = input.copyOfRange(start + HALF, start + 2 * HALF)
        place += step
        return out
    }

    private fun likeness(before: FloatArray, at: Int): Float {
        var both = 0f
        var power = 1e-6f
        for (i in 0 until HALF step 2) {
            both += before[i] * input[at + i]
            power += input[at + i] * input[at + i]
        }
        return both / kotlin.math.sqrt(power)
    }

    private fun join(pieces: List<FloatArray>): FloatArray {
        val out = FloatArray(pieces.sumOf { it.size })
        var at = 0
        for (piece in pieces) {
            piece.copyInto(out, at)
            at += piece.size
        }
        return out
    }

    private companion object {
        /** 15 and 8 thousandths of a second. */
        const val HALF = 360
        const val SEARCH = 192
    }
}
