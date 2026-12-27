package com.newoether.agora.speech

import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The service has too much to do right now. The same request may work a little later. */
internal class TtsBusyException(message: String, val waitMillis: Long = 0) : TtsException(message)

/**
 * Has the parts of a text spoken by a service far away, and goes on doing so while they play.
 *
 * It begins with one request after the other. If the voice turns out to be hardly faster than speech, it makes several parts
 * at once. If that is still too slow and [steady] is set, it lets sound gather before it plays, so that there is
 * one wait at the start and not one after every part. [run] must be called on one thread at a time; [make] and the player are
 * called on [work].
 */
internal class SpeechQueue(
    private val steady: Boolean,
    private val lettersPerSecond: Double,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val work: CoroutineContext = Dispatchers.IO,
    private val make: suspend (String, TtsAudioSink) -> Unit,
) {
    private class Sound(val bytes: ByteArray, val rate: Int, val file: String?) {
        private fun loud(at: Int) = (bytes[2 * at + 1].toInt() shl 8 or (bytes[2 * at].toInt() and 0xFF)) !in -QUIET..QUIET
        private fun millis(samples: Int) = samples * 1000L / rate
        private val size get() = bytes.size / 2
        val silentBefore get() = millis((0 until size).firstOrNull(::loud) ?: size)
        val silentAfter get() = millis(size - 1 - ((size - 1 downTo 0).firstOrNull(::loud) ?: -1))
        val silent get() = file == null && silentBefore == millis(size)

        val seconds get() = if (file != null || rate <= 0) 0.0 else bytes.size / 2.0 / rate
    }

    /** One part. The service writes into it, and the player takes from it. */
    private inner class Part(val text: String) : TtsAudioSink {
        val sounds = Channel<Sound>(Channel.UNLIMITED)
        val letters = text.length.coerceAtLeast(1)
        var started = 0L
        var done = false
        var streams = false
        var failure: Throwable? = null
        @Volatile var firstSound = 0L
        @Volatile var seconds = 0.0

        private fun add(sound: Sound) {
            if (sound.bytes.isEmpty()) return
            if (firstSound == 0L) firstSound = now().coerceAtLeast(1)
            seconds += sound.seconds
            sounds.trySend(sound)
        }

        override fun writePcm16(bytes: ByteArray, offset: Int, length: Int, sampleRate: Int) =
            add(Sound(bytes.copyOfRange(offset, offset + (length and 1.inv())), sampleRate, null))

        override fun writeFloatPcm(samples: FloatArray, sampleRate: Int) = error("Services send whole numbers")

        override suspend fun playEncodedAudio(bytes: ByteArray, extension: String) = add(Sound(bytes, 0, extension))

        /** Of a file nobody knows the length, so it is a guess from the text. */
        val length get() = if (done && seconds > 0) seconds else letters * secondsPerLetter

        /** What the service still has to do, in letters. */
        val rest get() = if (done) 0.0 else (letters - seconds / secondsPerLetter).coerceAtLeast(letters * 0.05)
    }

    private val parts = mutableListOf<Part>()
    private val changed = MutableStateFlow(0)
    private var atOnce = 1
    private var mayGrow = true
    private var running = 0
    private var ahead = 0
    private var failed = false

    private var secondsPerLetter = 1 / lettersPerSecond

    /** Milliseconds for one letter, over all requests together, since [since]. */
    private var pace = 0.0
    private var since = 0L
    private var sinceLetters = 0
    private var lastDone = 0L

    /**
     * Speaks everything from [texts] until it is closed. [onHold] is called once if the voice has to gather first,
     * [onSound] when the service has sent its first sound, and [onFirstAudio] when it is heard.
     */
    suspend fun run(
        texts: ReceiveChannel<String>,
        player: TtsAudioSink,
        aborted: AtomicBoolean,
        onSound: () -> Unit = {},
        onHold: () -> Unit = {},
        onFirstAudio: () -> Unit,
    ) = coroutineScope {
        val order = Channel<Part>(Channel.UNLIMITED)
        launch {
            for (text in texts) {
                val part = Part(text)
                parts += part
                order.send(part)
            }
            order.close()
        }
        val toMake = Channel<Part>(Channel.UNLIMITED)
        val maker = launch {
            for (part in toMake) {
                changed.first { running < atOnce && (ahead == 0 || ahead + part.letters <= MAX_AHEAD_LETTERS) }
                // Whoever waits for a part that is not made any more must not wait for ever.
                if (aborted.get() || failed) part.sounds.close() else begin(part, aborted)
            }
        }
        val toPlay = Channel<Part>(Channel.UNLIMITED)
        launch {
            for (part in order) {
                toMake.send(part)
                toPlay.send(part)
            }
            toMake.close()
            toPlay.close()
        }

        var heard = false
        var held = false
        var playsUntil = 0L
        var index = 0
        var before: Part? = null
        var silence = 0L
        for (part in toPlay) {
            var announced = false
            for (sound in part.sounds) {
                if (aborted.get()) break
                if (!heard) onSound()
                if (steady && now() >= playsUntil) {
                    // Nothing is playing. At the start this is normal; later the voice was too slow, and one longer pause is better than many.
                    val begun = now()
                    val most = if (heard) MAX_PAUSE_MILLIS else MAX_START_MILLIS
                    while (!aborted.get() && !failed && now() - begun < most && !playsThrough(index)) {
                        if (!held && now() - begun >= HOLD_NOTICE_MILLIS) {
                            held = true
                            onHold()
                        }
                        delay(CHECK_MILLIS)
                    }
                    if (aborted.get()) break
                }
                if (!announced) {
                    announced = true
                    // Many voices leave a little silence at the end of a part, and some leave none.
                    val missing = before?.let { pauseAfter(it.text) - silence - (if (sound.file == null) sound.silentBefore else 0) } ?: 0
                    if (missing > 0) {
                        if (sound.file != null) delay(missing)
                        else {
                            playsUntil = maxOf(playsUntil, now()) + missing
                            withContext(work) { player.writePcm16(ByteArray((missing * sound.rate / 1000).toInt() * 2), sampleRate = sound.rate) }
                        }
                    }
                    player.nextPart()
                }
                silence = when {
                    sound.file != null -> FILE_CHANGE_MILLIS
                    sound.silent -> silence + (sound.seconds * 1000).toLong()
                    else -> sound.silentAfter
                }
                if (!heard) {
                    heard = true
                    onFirstAudio()
                }
                playsUntil = maxOf(playsUntil, now()) + (sound.seconds * 1000).toLong()
                withContext(work) {
                    if (sound.file != null) player.playEncodedAudio(sound.bytes, sound.file)
                    else player.writePcm16(sound.bytes, sampleRate = sound.rate)
                }
            }
            if (aborted.get()) break
            part.failure?.let { throw it }
            if (!announced) player.nextPart()
            if (announced) before = part
            index++
            ahead -= part.letters
            changed.update { it + 1 }
        }
        maker.cancel()
    }

    private fun CoroutineScope.begin(part: Part, aborted: AtomicBoolean) {
        running++
        ahead += part.letters
        part.started = now()
        if (since == 0L) since = part.started
        launch {
            try {
                var tries = 0
                while (true) {
                    try {
                        withContext(work) { make(part.text, part) }
                        break
                    } catch (e: IOException) {
                        // A service that makes one voice after the other lets the others wait, maybe for too long.
                        val busy = e is TtsBusyException || e is InterruptedIOException && running > 1
                        if (!busy || part.firstSound != 0L || ++tries > MAX_TRIES || aborted.get()) throw e
                        atOnce = 1
                        mayGrow = false
                        delay(maxOf((e as? TtsBusyException)?.waitMillis ?: 0, 500L shl tries).coerceAtMost(MAX_BUSY_MILLIS))
                    }
                }
                finished(part)
            } catch (e: IOException) {
                // What came before is still heard.
                part.failure = e
                failed = true
            } finally {
                part.sounds.close()
                running--
                changed.update { it + 1 }
            }
        }
    }

    private fun finished(part: Part) {
        val time = now()
        val took = (time - part.started).coerceAtLeast(1)
        part.done = true
        part.streams = part.firstSound != 0L && part.firstSound - part.started < took / 2
        val heard = parts.filter { it.done && it.seconds > 0 }
        if (heard.isNotEmpty()) secondsPerLetter = heard.sumOf { it.seconds } / heard.sumOf { it.letters }
        sinceLetters += part.letters
        lastDone = time
        pace = (time - since).coerceAtLeast(1).toDouble() / sinceLetters
        if (atOnce == 1 && mayGrow && part.length * 1000 < took * ENOUGH) {
            atOnce = SEVERAL
            since = time
            sinceLetters = 0
        }
    }

    /** Whether the sound lasts until the end if part [from] starts now, as far as the pace up to now tells. */
    private fun playsThrough(from: Int): Boolean {
        val left = parts.drop(from)
        if (left.all { it.done }) return true
        val time = now()
        val coming = left.firstOrNull { !it.done && it.seconds > 0 }
        val perLetter = when {
            pace > 0 -> pace
            coming != null -> (time - coming.started) / (coming.seconds / secondsPerLetter)
            else -> return false
        }
        // The time since the last part is work that is done but not seen yet.
        val credit = if (coming == null) time - lastDone else 0
        val streams = parts.none { it.done && !it.streams }
        var work = 0.0
        var played = 0.0
        for (part in left) {
            if (!part.done) {
                work += part.rest
                val ready = (work * perLetter - credit).coerceAtLeast(1.0) * MARGIN - (if (streams) part.length * 1000 else 0.0)
                if (ready > played) return false
            }
            played += part.length * 1000
        }
        return true
    }

    companion object {
        private const val QUIET = 330
        /** About what a player needs to open the next file. */
        private const val FILE_CHANGE_MILLIS = 100L

        /** How long somebody who reads aloud pauses after [text]. */
        fun pauseAfter(text: String): Long = when (text.trimEnd().trimEnd('"', '\'', '”', '’', '»', ')', '」', '』', '）', '*').lastOrNull()) {
            '.', '!', '?', '…', '。', '！', '？', '؟', '।' -> 350
            ':', ';', '：', '；', '؛' -> 250
            ',', '，', '、', '،', '-', '–', '—' -> 150
            else -> 0
        }

        const val SEVERAL = 3
        /** So much faster than speech is enough for one request after the other. */
        private const val ENOUGH = 1.5
        private const val MARGIN = 1.15
        /** Six to seven minutes. More could be paid for and never heard. */
        const val MAX_AHEAD_LETTERS = 6_000
        private const val MAX_TRIES = 4
        private const val MAX_BUSY_MILLIS = 20_000L
        const val MAX_START_MILLIS = 60_000L
        private const val MAX_PAUSE_MILLIS = 20_000L
        private const val HOLD_NOTICE_MILLIS = 4_000L
        private const val CHECK_MILLIS = 50L
    }
}
