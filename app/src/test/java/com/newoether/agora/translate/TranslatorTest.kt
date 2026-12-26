package com.newoether.agora.translate

import com.newoether.agora.data.SpeechEngineType
import com.newoether.agora.data.SpeechOutputDevices
import com.newoether.agora.data.SpeechRecognitionConfig
import com.newoether.agora.data.SpeechRecognitionSettings
import com.newoether.agora.data.TextToSpeechConfig
import com.newoether.agora.data.TextToSpeechSettings
import com.newoether.agora.speech.SpeakerChoice
import com.newoether.agora.speech.callsOnSpeaker
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TranslatorTest {
    private val options = MutableStateFlow(TranslatorOptions(a = "en", b = ""))
    private val spoken = mutableListOf<Pair<String, String>>()
    private val heardIn = mutableListOf<String>()
    private val rules = mutableListOf<String>()
    private var microphone: ((FloatArray) -> Unit)? = null
    private var stopped = 0
    private var hushed = 0
    private var answers = ArrayDeque<String>()
    private var whileSpeaking: () -> Unit = {}
    private var denied = false

    private val work = object : TranslatorWork {
        override fun listen(onSound: (FloatArray) -> Unit, onLevel: (Float) -> Unit, onLost: () -> Unit): () -> Unit {
            if (denied) throw IOException("busy")
            microphone = onSound
            return { microphone = null; stopped++ }
        }
        /** Every loud piece is a sentence of its own, quiet ones wait. */
        override fun sentences(pauseMs: Int) = object : Sentences {
            var waiting: FloatArray? = null
            override val speaking = false
            override fun add(samples: FloatArray) = if (samples[0] > 0.5f) listOf(samples) else { waiting = samples; emptyList() }
            override fun rest() = listOfNotNull(waiting).also { waiting = null }
            override fun forget() { waiting = null }
        }
        override suspend fun hear(sound: FloatArray, language: String): String { heardIn += language; return "said ${sound.size}" }
        override suspend fun ask(rules: String, question: String): String { this@TranslatorTest.rules += rules; return answers.removeFirst() }
        override suspend fun say(text: String, language: String) { spoken += text to language; whileSpeaking() }
        override fun hush() { hushed++ }
    }
    private val translator = Translator(CoroutineScope(Dispatchers.Unconfined), options, work) { "no answer" }
    private fun loud(size: Int = 8_000) = FloatArray(size) { 0.9f }
    private fun answer(from: String, language: String, text: String) { answers += """{"from":"$from","language":"$language","text":"$text"}""" }

    @Test fun aTalkInTwoLanguages() {
        answer("B", "de", "Good morning")
        answer("A", "en", "Guten Tag")
        translator.start()
        microphone!!(loud())
        assertEquals("the other language was found out", "de", translator.talk.value.found)
        microphone!!(loud())
        assertEquals(listOf("Good morning" to "en", "Guten Tag" to "de"), spoken)
        assertTrue("find out which" in rules[0] && "Deutsch (de)" in rules[1])
        assertEquals(listOf(Side.B, Side.A), translator.talk.value.said.map { it.from })
        assertEquals(Doing.LISTENING, translator.talk.value.doing)
        translator.stop()
        assertEquals(1, stopped)
        assertEquals(Doing.NOTHING, translator.talk.value.doing)
    }

    @Test fun aHeldButtonSaysWhoSpeaks() {
        options.value = options.value.copy(b = "fr", aloud = false)
        // The model is wrong about the person, the button is not.
        answer("A", "en", "Hello")
        translator.hold(Side.B)
        microphone!!(FloatArray(4_000)); microphone!!(FloatArray(4_000))
        translator.release()
        assertEquals(listOf("fr"), heardIn)
        assertEquals(Side.B, translator.talk.value.said.single().from)
        assertEquals("said 8000", translator.talk.value.said.single().text)
        assertTrue(spoken.isEmpty())
        assertNull("the microphone is off again", microphone)
        translator.hold(Side.A); microphone!!(FloatArray(500)); translator.release()
        assertEquals("a tap is no sentence", 1, translator.talk.value.said.size)
    }

    @Test fun itDoesNotTranslateItself() {
        options.value = options.value.copy(b = "de")
        whileSpeaking = { microphone!!(loud()) }
        answer("A", "en", "Hallo")
        translator.start()
        microphone!!(loud())
        assertEquals(1, translator.talk.value.said.size)
        // With earphones it may go on listening.
        options.value = options.value.copy(listenOver = true)
        whileSpeaking = { if (spoken.size == 2) microphone!!(loud()) }
        answer("A", "en", "Zwei"); answer("A", "en", "Drei")
        microphone!!(loud())
        assertEquals(listOf("Hallo", "Zwei", "Drei"), translator.talk.value.said.map { it.translation })
    }

    @Test fun stoppingFinishesTheSentenceAndLeavingDoesNot() {
        options.value = options.value.copy(b = "de")
        answer("A", "en", "Rest")
        translator.start(); microphone!!(FloatArray(8_000)); translator.stop()
        assertEquals("Rest", translator.talk.value.said.single().translation)
        translator.start(); microphone!!(FloatArray(8_000)); translator.leave()
        assertEquals(1, translator.talk.value.said.size)
        assertFalse(translator.talk.value.open)
    }

    @Test fun problemsAreShownAndDoNotEndTheTalk() {
        options.value = options.value.copy(b = "de")
        answers += "I cannot do that"
        translator.start(); microphone!!(loud())
        assertEquals("no answer", translator.talk.value.problem)
        answer("A", "en", "Gut"); microphone!!(loud())
        assertNull(translator.talk.value.problem)
        translator.stop()
        denied = true
        translator.start()
        assertEquals("busy", translator.talk.value.problem)
        assertFalse(translator.talk.value.open)
        denied = false; options.value = options.value.copy(b = "en")
        translator.start()
        assertFalse("the same language twice", translator.talk.value.open)
    }

    @Test fun answersOfModels() {
        fun read(text: String, a: String = "en", b: String = "de", side: Side? = null) = Interpreter.read(text, a, b, side)
        assertEquals("Hi", read("<think>{\"text\":\"no\"}</think>```json\n{\"from\":\"B\",\"language\":\"DE-at\",\"text\":\"Hi\"}\n```")!!.text)
        assertEquals("the language counts more", Side.B, read("""{"from":"A","language":"de","text":"x"}""")!!.from)
        assertEquals(Side.A, read("""{"from":"B","language":"en","text":"x"}""")!!.from)
        assertEquals(Side.B, read("""{"from":"b","text":"x"}""")!!.from)
        assertEquals("de", read("""{"from":"B","text":"x"}""")!!.language)
        assertEquals(Side.A, read("""{"from":"B","language":"de","text":"x"}""", side = Side.A)!!.from)
        assertNull(read("Hello"))
        assertNull(read("""{"from":"A"}"""))
    }

    @Test fun choosesWhatHearsAndSpeaks() {
        val system = SpeechRecognitionConfig(id = "s", name = "s", type = SpeechEngineType.SYSTEM)
        val cloud = SpeechRecognitionConfig(id = "c", name = "c", type = SpeechEngineType.CLOUD)
        val local = SpeechRecognitionConfig(id = "l", name = "l", type = SpeechEngineType.LOCAL)
        val hearing = SpeechRecognitionSettings(configs = listOf(system, cloud, local), activeId = "s")
        assertEquals("c", hearing.earFor(TranslatorOptions())!!.id)
        assertEquals("l", hearing.earFor(TranslatorOptions(ear = "l"))!!.id)
        assertNull(SpeechRecognitionSettings(configs = listOf(system)).earFor(TranslatorOptions()))

        val english = TextToSpeechConfig(id = "e", name = "e", type = SpeechEngineType.SYSTEM, voice = "en-us-x", language = "en-US")
        val voices = TextToSpeechSettings(configs = listOf(english), activeId = "e")
        assertEquals("en-us-x", voices.voiceFor(TranslatorOptions(), "en").voice)
        voices.voiceFor(TranslatorOptions(), "de").let { assertEquals("de" to "", it.language to it.voice) }
        assertEquals("fr", TextToSpeechSettings().voiceFor(TranslatorOptions(), "fr").language)
    }

    @Test fun speakerAndMicrophoneAreApart() {
        val speaker = 2; val bluetooth = 8; val wired = 4
        assertEquals(1, SpeakerChoice.wanted(listOf(speaker, bluetooth), SpeechOutputDevices.HEADSET))
        assertEquals(0, SpeakerChoice.wanted(listOf(speaker, wired), SpeechOutputDevices.SPEAKER))
        assertNull(SpeakerChoice.wanted(listOf(speaker), SpeechOutputDevices.HEADSET))
        assertNull(SpeakerChoice.wanted(listOf(speaker, wired), SpeechOutputDevices.AUTO))
        assertFalse("earphones and the microphone of the phone", callsOnSpeaker("builtin", "headset"))
        assertTrue(callsOnSpeaker("headset", "speaker"))
        assertTrue("as before", callsOnSpeaker("builtin", "auto"))
        assertFalse(callsOnSpeaker("auto", "auto"))
    }
}
