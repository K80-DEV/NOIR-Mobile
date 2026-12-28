package com.newoether.agora.speech

import com.newoether.agora.data.SpeechEngineType
import com.newoether.agora.data.TextToSpeechConfig
import com.newoether.agora.data.TtsProtocols
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Against a small server of its own on this machine. */
@RunWith(RobolectricTestRunner::class)
class CloudTtsClientTest {
    private val server = ServerSocket(0, 10, InetAddress.getLoopbackAddress())
    private val texts = java.util.concurrent.ConcurrentHashMap<Int, String>()
    private val events: MutableList<String> = Collections.synchronizedList(mutableListOf())

    @After fun close() = server.close()

    private fun serve(answer: (Int, Socket) -> Unit) = thread(isDaemon = true) {
        var count = 0
        while (!server.isClosed) {
            val socket = runCatching { server.accept() }.getOrNull() ?: break
            val number = count++
            thread(isDaemon = true) {
                socket.use {
                    val input = it.getInputStream()
                    val head = StringBuilder()
                    while (!head.endsWith("\r\n\r\n")) head.append(input.read().toChar())
                    texts[number] = String(input.readNBytes(Regex("(?i)content-length: (\\d+)").find(head)!!.groupValues[1].toInt()))
                    events += "asked $number"
                    answer(number, it)
                }
            }
        }
    }

    private fun Socket.reply(type: String, body: ByteArray) = getOutputStream().run {
        write("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
        write(body)
        flush()
    }

    private fun config() = TextToSpeechConfig(
        id = "t", name = "t", type = SpeechEngineType.CLOUD, protocol = TtsProtocols.OPENAI,
        baseUrl = "http://127.0.0.1:${server.localPort}/v1", model = "m",
    )

    private inner class Sink(val plays: suspend (Int) -> Unit = {}) : TtsAudioSink {
        var parts = 0
        override fun nextPart() { events += "part ${parts++}" }
        override fun writePcm16(bytes: ByteArray, offset: Int, length: Int, sampleRate: Int) { events += "sound" }
        override fun writeFloatPcm(samples: FloatArray, sampleRate: Int) = Unit
        override suspend fun playEncodedAudio(bytes: ByteArray, extension: String) {
            events += "plays ${bytes[0]} $extension"
            plays(bytes[0].toInt())
            events += "played ${bytes[0]}"
        }
    }

    @Test
    fun stoppingEndsTheRequestAtOnce() = runBlocking<Unit> {
        val asked = CompletableDeferred<Unit>()
        val gone = CountDownLatch(1)
        serve { _, socket ->
            asked.complete(Unit)
            // A server that is still busy with the voice notices that nobody waits any more.
            if (runCatching { socket.getInputStream().read() }.getOrDefault(-1) < 0) gone.countDown()
        }
        val job = launch(Dispatchers.Default) { CloudTtsClient.speak(config(), listOf("Hello."), Sink(), AtomicBoolean(false), onFirstAudio = {}) }
        withTimeout(20_000) { asked.await() }
        withTimeout(5_000) { job.cancelAndJoin() }
        assertTrue(gone.await(5, TimeUnit.SECONDS))
    }

    @Test
    fun allFilesAreMadeWhileOnePlays() = runBlocking<Unit> {
        val third = CompletableDeferred<Unit>()
        serve { number, socket ->
            val which = listOf("One.", "Two.", "Three.").indexOfFirst { it in texts.getValue(number) }
            if (which == 2) third.complete(Unit)
            socket.reply("audio/mpeg", byteArrayOf(which.toByte()))
        }
        withTimeout(20_000) {
            CloudTtsClient.speak(config(), listOf("One.", "Two.", "Three."), Sink { if (it == 0) third.await() }, AtomicBoolean(false), onFirstAudio = {})
        }
        assertEquals(
            listOf("part 0", "plays 0 mp3", "played 0", "part 1", "plays 1 mp3", "played 1", "part 2", "plays 2 mp3", "played 2"),
            events.filterNot { it.startsWith("asked") },
        )
        val last = texts.entries.single { "Three." in it.value }.key      // two are asked at once, in any order
        assertTrue(events.indexOf("asked $last") < events.indexOf("played 0"))
    }

    @Test
    fun aBusyServiceIsAskedAgain() = runBlocking<Unit> {
        serve { number, socket ->
            if (number == 1) socket.getOutputStream().write("HTTP/1.1 429 Too Many Requests\r\nRetry-After: 1\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
            else socket.reply("audio/mpeg", byteArrayOf(number.toByte()))
        }
        withTimeout(20_000) { CloudTtsClient.speak(config(), listOf("One.", "Two."), Sink(), AtomicBoolean(false), onFirstAudio = {}) }
        assertEquals(listOf("plays 0 mp3", "plays 2 mp3"), events.filter { it.startsWith("plays") })
    }

    @Test
    fun plainSoundGoesOnAsItComes() = runBlocking<Unit> {
        var started = 0
        serve { _, socket -> socket.reply("audio/pcm", ByteArray(100)) }
        withTimeout(20_000) { CloudTtsClient.speak(config(), listOf("One.", "Two."), Sink(), AtomicBoolean(false), onFirstAudio = { started++ }) }
        assertEquals(listOf("part 0", "sound", "part 1", "sound"), events.filterNot { it.startsWith("asked") }.fold(listOf<String>()) { all, e -> if (all.lastOrNull() == e) all else all + e })
        assertEquals(1, started)
    }
}
