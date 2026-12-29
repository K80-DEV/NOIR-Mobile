package com.newoether.agora.ears

/** Says whether the name is in what it hears. */
internal interface Spotter : AutoCloseable {
    /** Somebody starts to speak. */
    fun begin()

    /** True once the name was heard since [begin]. */
    fun hear(samples: FloatArray): Boolean

    /** Nothing more will be checked. True if the name was in it. */
    fun end(): Boolean = false
    override fun close() {}
}

/** Says whether somebody speaks. */
internal interface VoiceSense : AutoCloseable {
    fun speaking(samples: FloatArray): Boolean
    fun forget()
    override fun close() {}
}

/**
 * Listens in three steps, so that little runs while nobody speaks: is it loud enough, is it a voice, and only then, is it the name.
 * The name counts only at the start of something that is said. After [START] samples the model rests until the next pause.
 * Sound is kept in memory for half a second, and after the name until the end of the sentence.
 */
internal class EarsListening(private val voice: VoiceSense, private val spotter: Spotter) {
    private enum class Doing { WAITING, CHECKING, IGNORING, TAKING }

    private var doing = Doing.WAITING
    private var before = FloatArray(0)
    private val taken = ArrayList<FloatArray>()
    private var samples = 0
    private var quiet = 0
    private var floor = 0.002f
    private var awake = 0

    val waiting: Boolean get() = doing == Doing.WAITING

    /** The name was heard, and the sentence is not over yet. */
    val taking: Boolean get() = doing == Doing.TAKING

    /** Nobody has spoken since [soFar] gave the sentence. */
    var settled = false; private set

    /** The sentence, once in each pause that may be its end, so that it can already be written down. */
    fun soFar(): FloatArray? = if (doing != Doing.TAKING || settled || quiet < EARLY) null else all().also { settled = true }

    /** For the test of the battery: how much of the time each step ran. */
    var heard = 0L; private set
    var sensed = 0L; private set
    var checked = 0L; private set

    /** What was said, from shortly before the name on, once the sentence is over. Otherwise null. */
    fun add(frame: FloatArray): FloatArray? {
        heard += frame.size
        val speaks = speaks(frame)
        quiet = if (speaks) 0 else quiet + frame.size
        if (speaks) settled = false
        when (doing) {
            Doing.WAITING -> if (speaks) {
                doing = Doing.CHECKING
                samples = 0
                taken += before
                spotter.begin()
                check(before)
                if (doing == Doing.CHECKING) check(frame)
                taken += frame
            }
            Doing.CHECKING -> { taken += frame; check(frame) }
            Doing.IGNORING -> if (quiet >= PAUSE) doing = Doing.WAITING
            Doing.TAKING -> {
                taken += frame
                samples += frame.size
                if (quiet >= END || samples >= LONGEST) return finish()
            }
        }
        before = (before + frame).let { it.copyOfRange(maxOf(0, it.size - BEFORE), it.size) }
        return null
    }

    private fun check(part: FloatArray) {
        if (part.isEmpty()) return
        checked += part.size
        samples += part.size
        val found = spotter.hear(part)
        when {
            found -> take()
            samples >= START || quiet >= PAUSE -> if (spotter.end()) take() else {
                taken.clear()
                doing = if (quiet >= PAUSE) Doing.WAITING else Doing.IGNORING
            }
        }
    }

    private fun take() {
        doing = Doing.TAKING
        samples = 0
        settled = false
    }

    private fun finish(): FloatArray {
        val same = settled
        return all().also { forget(); settled = same }
    }

    private fun all(): FloatArray {
        val all = FloatArray(taken.sumOf { it.size })
        var at = 0
        for (part in taken) { part.copyInto(all, at); at += part.size }
        return all
    }

    fun forget() {
        doing = Doing.WAITING
        taken.clear()
        before = FloatArray(0)
        samples = 0
        quiet = 0
        awake = 0
        settled = false
        voice.forget()
    }

    /** The small model for voices rests while it is as quiet as before. */
    private fun speaks(frame: FloatArray): Boolean {
        var sum = 0.0
        for (value in frame) sum += value * value
        val level = kotlin.math.sqrt(sum / frame.size.coerceAtLeast(1)).toFloat()
        val loud = level > maxOf(floor * LOUDER, LEAST)
        floor = if (level < floor) level else floor + (level - floor) * RISE
        awake = if (loud) AWAKE else (awake - frame.size).coerceAtLeast(0)
        if (awake == 0) return false
        sensed += frame.size
        return voice.speaking(frame).also { if (it) awake = AWAKE }
    }

    internal companion object {
        private const val RATE = 16_000
        const val BEFORE = RATE / 2
        const val START = RATE * 5 / 2
        const val PAUSE = RATE * 3 / 10
        const val END = RATE * 8 / 10
        const val EARLY = RATE * 45 / 100
        const val LONGEST = RATE * 20
        const val AWAKE = RATE * 3 / 2
        private const val LOUDER = 2f
        private const val LEAST = 0.0008f
        private const val RISE = 0.02f
    }
}
