package com.newoether.agora.speech

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.google.mediapipe.tasks.audio.texttospeech.AudioChunk
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeech
import com.google.mediapipe.tasks.audio.texttospeech.TtsStream
import com.newoether.agora.api.local.LiteRtProcessor
import com.newoether.agora.data.ModelUse
import com.newoether.agora.data.RecommendedGguf
import com.newoether.agora.data.SpeechEngineType
import com.newoether.agora.data.TextToSpeechConfig
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LocalTtsEngineTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val release = CountDownLatch(1)
    private val opened = java.util.Collections.synchronizedList(mutableListOf<List<LiteRtProcessor>>())
    private val closed = AtomicInteger(0)
    private val store = mockk<LocalTtsModelStore>(relaxed = true) {
        every { isInstalled(any()) } returns true
        every { directory(any()) } returns File("/nowhere")
    }

    private fun model(chip: String?, letter: Char) = RecommendedGguf(
        "voice$letter", "Voice $letter", "litert-community/Kokoro-82M", "1", "kokoro_$letter.litertlm", 1, letter.toString().repeat(64),
        tensor = chip, use = ModelUse.SPEAK,
    ).also { LocalTtsModels.know(listOf(it)) }

    private fun config(model: RecommendedGguf) =
        TextToSpeechConfig(id = "x", name = "x", type = SpeechEngineType.LOCAL, presetId = model.speechId())

    private class Sink : TtsAudioSink {
        val sound = AtomicInteger(0)
        override fun writePcm16(bytes: ByteArray, offset: Int, length: Int, sampleRate: Int) = Unit
        override fun writeFloatPcm(samples: FloatArray, sampleRate: Int) { sound.addAndGet(samples.size) }
        override suspend fun playEncodedAudio(bytes: ByteArray, extension: String) = Unit
    }

    /** Hangs like a faulty driver as long as [hangs] says so: nothing but [release] ends it. */
    private fun engine(patience: Long = 300, phonon: Boolean = true, hangs: (List<LiteRtProcessor>, Int) -> Boolean) = LocalTtsEngine(
        ApplicationProvider.getApplicationContext(), store, scope,
        processors = { listOf(LiteRtProcessor.TPU, LiteRtProcessor.CPU) },
        openVoice = { _, _, order ->
            opened += order
            val number = opened.size
            object : PhoneVoice {
                override fun say(text: String, voice: String, play: (FloatArray, Int) -> Boolean) {
                    if (hangs(order, number)) release.await(20, TimeUnit.SECONDS)
                    play(FloatArray(10), 24_000)
                }
                override fun stop() = Unit
                override fun close() { closed.incrementAndGet() }
            }
        },
        phononRuns = { phonon },
        openPhonon = { folder, speed ->
            folders += "$folder@$speed"
            object : PhoneVoice {
                override fun say(text: String, voice: String, play: (FloatArray, Int) -> Boolean) { folders += voice; play(FloatArray(10), 24_000) }
                override fun stop() = Unit
                override fun close() { closed.incrementAndGet() }
            }
        },
        tpuPatienceMs = patience, stuckMs = 300,
    )

    private val folders = java.util.Collections.synchronizedList(mutableListOf<String>())

    @Test fun phononStaysOpenAndKnowsItsVoices() = runBlocking {
        val sink = Sink()
        val engine = engine { _, _ -> false }
        val config = TextToSpeechConfig(id = "x", name = "x", type = SpeechEngineType.LOCAL, presetId = PHONON_ENGLISH.id, voice = "LMDIYE0Oa377Qh6Z")
        engine.speak(config, listOf("One."), sink, AtomicBoolean()) {}
        engine.speak(config.copy(voice = "gone"), listOf("Two."), sink, AtomicBoolean()) {}
        assertEquals(listOf("/nowhere@1.0", "LMDIYE0Oa377Qh6Z", PHONON_ENGLISH.defaultVoiceId), folders.toList())
        assertEquals(20, sink.sound.get())
        assertEquals(0, opened.size)
        try {
            engine(phonon = false) { _, _ -> false }.speak(config, listOf("One."), sink, AtomicBoolean()) {}
            fail()
        } catch (e: TtsException) {
            assertTrue(e.message!!.contains("processor"))
        }
    }

    @After fun end() { release.countDown(); scope.cancel() }

    @Test fun theVoiceIsToldThatTheTextIsComplete() {
        val stream = mockk<TtsStream>(relaxed = true)
        val chunk = mockk<AudioChunk> { every { samples } returns FloatArray(3); every { sampleRateHz } returns 24_000 }
        every { stream.readNext() } returnsMany listOf(chunk, chunk, null)
        val engine = mockk<TextToSpeech>(relaxed = true) { every { openStream(any(), any(), any()) } returns stream }
        var pieces = 0
        MediaPipeVoice(engine).say("Hello.", "af_heart") { _, _ -> pieces++; true }
        assertEquals(2, pieces)
        verify(exactly = 1) { engine.openStream("Hello.", any(), true) }
        verify(exactly = 1) { stream.close() }
    }

    @Test fun aFileForTheCpuDoesNotGoToTheTpu() = runBlocking {
        val sink = Sink()
        var first = 0
        engine { _, _ -> false }.speak(config(model(null, 'a')), listOf("One.", "Two."), sink, AtomicBoolean()) { first++ }
        assertEquals(listOf(listOf(LiteRtProcessor.CPU)), opened.toList())
        assertEquals(20, sink.sound.get())
        assertEquals(1, first)
    }

    @Test fun aSilentTpuIsLeftForTheCpuAndNotTriedAgain() = runBlocking {
        val sink = Sink()
        val engine = engine { order, _ -> LiteRtProcessor.TPU in order }
        val config = config(model("G5", 'b'))
        withTimeout(5_000) {
            engine.speak(config, listOf("One."), sink, AtomicBoolean()) {}
            engine.speak(config, listOf("Two."), sink, AtomicBoolean()) {}
        }
        assertEquals(listOf(listOf(LiteRtProcessor.TPU, LiteRtProcessor.CPU), listOf(LiteRtProcessor.CPU)), opened.toList())
        assertEquals(20, sink.sound.get())
        // What comes back late is not heard any more, and gives its memory back.
        release.countDown()
        withTimeout(5_000) { while (closed.get() < 1) delay(10) }
        assertEquals(20, sink.sound.get())
    }

    @Test fun aStuckVoiceCanBeStoppedAndDoesNotBlockTheNext() = runBlocking {
        val old = Sink()
        val engine = engine { _, number -> number == 1 }
        val aborted = AtomicBoolean()
        val stuck = launch(Dispatchers.Default) { engine.speak(config(model(null, 'c')), listOf("One."), old, aborted) {} }
        withTimeout(5_000) { while (opened.isEmpty()) delay(10) }
        aborted.set(true)
        withTimeout(2_000) { stuck.cancelAndJoin() }
        val sink = Sink()
        withTimeout(5_000) { engine.speak(config(model(null, 'd')), listOf("Two."), sink, AtomicBoolean()) {} }
        assertEquals(10, sink.sound.get())
        release.countDown()
        withTimeout(5_000) { while (closed.get() < 1) delay(10) }
        assertEquals("nothing of the old one is heard", 0, old.sound.get())
    }

    @Test fun itSaysSoWhenEverythingIsStuck() = runBlocking {
        val engine = engine { _, _ -> true }
        val config = config(model(null, 'e'))
        repeat(3) { round ->
            val job = launch(Dispatchers.Default) { engine.speak(config, listOf("One."), Sink(), AtomicBoolean()) {} }
            withTimeout(5_000) { while (opened.size <= round) delay(10) }
            job.cancelAndJoin()
        }
        try {
            withTimeout(5_000) { engine.speak(config, listOf("One."), Sink(), AtomicBoolean()) {} }
            fail("It must not wait for ever")
        } catch (error: TtsException) {
            assertTrue(error.message.orEmpty(), "stuck" in error.message.orEmpty())
        }
    }
}
