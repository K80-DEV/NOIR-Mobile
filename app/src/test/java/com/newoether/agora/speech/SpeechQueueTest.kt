package com.newoether.agora.speech

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** With a clock of its own: a service of a given speed, and a player that knows when it had nothing to play. */
@OptIn(ExperimentalCoroutinesApi::class)
class SpeechQueueTest {
    /** Fifteen letters are one second. The first part is shorter, as when a message is read aloud. */
    private val message = listOf("a".repeat(150)) + List(9) { "${it + 1}".repeat(375) }

    private inner class Player(val scope: TestScope) : TtsAudioSink {
        var begun = -1L
        var until = 0L
        val gaps = mutableListOf<Long>()
        val order = mutableListOf<Char>()
        var parts = 0
        override fun nextPart() { parts++ }
        override fun writePcm16(bytes: ByteArray, offset: Int, length: Int, sampleRate: Int) = play(length / 2 / RATE.toDouble(), bytes[0])
        override fun writeFloatPcm(samples: FloatArray, sampleRate: Int) = Unit
        override suspend fun playEncodedAudio(bytes: ByteArray, extension: String) {
            play(bytes.size / 15.0, bytes[0])
            delay(until - scope.currentTime)
        }
        private fun play(seconds: Double, who: Byte) {
            val now = scope.currentTime
            if (begun < 0) begun = now else if (now > until) gaps += now - until
            until = maxOf(until, now) + (seconds * 1000).toLong()
            if (order.lastOrNull() != who.toInt().toChar()) order += who.toInt().toChar()
        }
    }

    /** [speed] is how many seconds of sound one request makes in a second. */
    private inner class Service(val scope: TestScope, val speed: Double, val oneByOne: Boolean = false, val file: Boolean = false, val streams: Boolean = false) {
        val one = Mutex()
        var running = 0
        var most = 0
        var asked = mutableListOf<Long>()
        suspend fun make(text: String, sink: TtsAudioSink) {
            asked += scope.currentTime
            running++
            most = maxOf(most, running)
            try { if (oneByOne) one.withLock { work(text, sink) } else work(text, sink) } finally { running-- }
        }
        private suspend fun work(text: String, sink: TtsAudioSink) {
            val sound = { letters: Int -> ByteArray(letters * RATE * 2 / 15) { text[0].code.toByte() } }
            val millis = { letters: Int -> (letters / 15.0 / speed * 1000).toLong() }
            if (streams) repeat(text.length / 3) { delay(millis(3)); sink.writePcm16(sound(3), sampleRate = RATE) }
            else {
                delay(millis(text.length))
                if (file) sink.playEncodedAudio(ByteArray(text.length) { text[0].code.toByte() }) else sink.writePcm16(sound(text.length), sampleRate = RATE)
            }
        }
    }

    private suspend fun TestScope.speak(service: Service, steady: Boolean = true, texts: List<String> = message, held: () -> Unit = {}): Player {
        val player = Player(this)
        val all = Channel<String>(Channel.UNLIMITED).apply { texts.forEach { trySend(it) }; close() }
        SpeechQueue(steady, 15.0, { currentTime }, EmptyCoroutineContext, service::make).run(all, player, AtomicBoolean(false), onHold = held) {}
        assertEquals(texts.map { it[0] }, player.order)
        assertEquals(texts.size, player.parts)
        return player
    }

    @Test fun aFastVoiceStartsAtOnceWithOneRequestAfterTheOther() = runTest {
        for ((file, streams) in listOf(false to false, true to false, false to true)) {
            val begin = currentTime
            val service = Service(this, 4.0, file = file, streams = streams)
            var held = false
            val player = speak(service) { held = true }
            assertEquals("$file $streams", emptyList<Long>(), player.gaps)
            assertTrue("${player.begun - begin}", player.begun - begin <= 2_600)
            assertEquals(1, service.most)
            assertFalse(held)
            // It never waits for the voice: everything is asked for long before the end.
            assertTrue(service.asked.last() - begin < 60_000)
        }
    }

    @Test fun aSlowVoiceIsMadeSeveralAtATime() = runTest {
        for (file in listOf(false, true)) {
            val begin = currentTime
            val service = Service(this, 0.7, file = file)
            var held = false
            val player = speak(service) { held = true }
            assertEquals("$file", emptyList<Long>(), player.gaps)
            assertEquals(SpeechQueue.SEVERAL, service.most)
            assertTrue("${player.begun - begin}", player.begun - begin < 75_000)
            assertTrue(held)
        }
    }

    @Test fun aServiceThatMakesOneAfterTheOtherGathersFirst() = runTest {
        for (streams in listOf(false, true)) {
            val player = speak(Service(this, 0.85, oneByOne = true, streams = streams))
            assertEquals("$streams", emptyList<Long>(), player.gaps)
        }
    }

    @Test fun aVeryLongTextOnAVerySlowVoiceStartsAnyway() = runTest {
        val service = Service(this, 0.3, oneByOne = true)
        val player = speak(service)
        // The first part takes 33 seconds, and nobody waits more than a minute after it.
        assertTrue("${player.begun}", player.begun in 60_000..95_000)
        assertTrue("${player.gaps}", player.gaps.size < message.size)
    }

    @Test fun textThatIsStillBeingWrittenIsSpokenWithoutWaiting() = runTest {
        val service = Service(this, 1.2, file = true)
        val player = Player(this)
        val texts = Channel<String>(Channel.UNLIMITED)
        launch { for (c in "abcdef") { texts.send(c.toString().repeat(90)); delay(500) }; texts.close() }
        SpeechQueue(false, 15.0, { currentTime }, EmptyCoroutineContext, service::make).run(texts, player, AtomicBoolean(false)) {}
        assertEquals("abcdef".toList(), player.order)
        assertEquals(5_000L, player.begun)
        assertEquals(emptyList<Long>(), player.gaps)
    }

    @Test fun whatIsReadyIsHeardBeforeAnErrorAndBusyServicesGetASecondChance() = runTest {
        val player = Player(this)
        var refused = 0
        val texts = Channel<String>(Channel.UNLIMITED).apply { listOf("a", "b", "c", "d").forEach { trySend(it.repeat(150)) }; close() }
        val service = Service(this, 1.0)
        val error = runCatching {
            SpeechQueue(true, 15.0, { currentTime }, EmptyCoroutineContext) { text, sink ->
                if (text[0] == 'b' && refused++ < 2) throw TtsBusyException("wait", 3_000)
                if (text[0] == 'd') throw IOException("gone")
                service.make(text, sink)
            }.run(texts, player, AtomicBoolean(false)) {}
        }.exceptionOrNull()
        assertEquals("gone", error?.message)
        assertEquals(listOf('a', 'b', 'c'), player.order)
        assertEquals(3, refused)
    }

    @Test fun stoppingEndsEverythingAndAsksForNothingMore() = runTest {
        val aborted = AtomicBoolean(false)
        val service = Service(this, 1.0)
        val texts = Channel<String>(Channel.UNLIMITED).apply { message.forEach { trySend(it) }; close() }
        launch { delay(30_000); aborted.set(true) }
        SpeechQueue(true, 15.0, { currentTime }, EmptyCoroutineContext, service::make).run(texts, Player(this), aborted) {}
        assertTrue("${service.asked}", service.asked.all { it <= 30_000 } && service.asked.size < message.size)
        assertTrue("$currentTime", currentTime < 90_000)
    }

    @Test fun aSentenceEndsWithABreathButOnlyOnce() = runTest {
        /** How much silence lies between the two parts if the voice itself leaves [own] milliseconds. */
        suspend fun pause(first: String, own: Int): Int {
            val all = mutableListOf<Byte>()
            val sink = object : TtsAudioSink {
                override fun writePcm16(bytes: ByteArray, offset: Int, length: Int, sampleRate: Int) { all += bytes.toList() }
                override fun writeFloatPcm(samples: FloatArray, sampleRate: Int) = Unit
                override suspend fun playEncodedAudio(bytes: ByteArray, extension: String) = Unit
            }
            val texts = Channel<String>(Channel.UNLIMITED).apply { trySend(first); trySend("Then"); close() }
            SpeechQueue(true, 15.0, { currentTime }, EmptyCoroutineContext) { _, out ->
                delay(10)
                out.writePcm16(ByteArray(2000) { 50 }, sampleRate = 1000)
                // It comes in small pieces.
                repeat(own / 10) { out.writePcm16(ByteArray(20), sampleRate = 1000) }
            }.run(texts, sink, AtomicBoolean(false)) {}
            return all.drop(2000).indexOfFirst { it != 0.toByte() } / 2
        }
        assertEquals(350, pause("It is done.", 0))
        assertEquals(350, pause("He said \"done.\"", 200))
        assertEquals(600, pause("It is done.", 600))
        assertEquals(150, pause("First this,", 0))
        assertEquals(0, pause("in the middle", 0))
    }

    private companion object { const val RATE = 1500 }
}
