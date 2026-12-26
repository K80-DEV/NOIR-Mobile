package com.newoether.agora.meeting

import com.newoether.agora.data.SpeechEngineType
import com.newoether.agora.data.SpeechProtocols
import com.newoether.agora.data.SpeechRecognitionConfig
import com.newoether.agora.speech.LocalSpeechModelKind
import com.newoether.agora.speech.SpeechCloudPresets
import com.newoether.agora.speech.SpeechHardware
import com.newoether.agora.speech.SpeechProcessor
import com.newoether.agora.speech.SpeechRecognitionException
import com.newoether.agora.speech.SpeechSpeed
import com.newoether.agora.speech.bestSpeechProcessor
import com.newoether.agora.speech.sameSpeech
import java.io.File
import java.util.Base64
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MeetingServicesTest {
    @get:Rule val folder = TemporaryFolder()
    private val sound by lazy { File(folder.root, "a.m4a").apply { writeText("SOUND") } }

    private fun config(service: String, model: String? = null) = MeetingChoices.cloud.first { it.preset.id == service }.let { it.config(model ?: it.recommended, "secret-key") }.copy(vocabulary = "Kubernetes, Dana", language = "de-DE")
    private fun request(config: SpeechRecognitionConfig, expected: Int? = null) = MeetingCloud.request(config, sound, expected) { Base64.getEncoder().encodeToString(it) }
    private fun Request.text() = Buffer().also { body!!.writeTo(it) }.readUtf8()
    private fun part(body: String, name: String) = Regex("name=\"${Regex.escape(name)}\"\r\n(?:[^\r\n]+\r\n)*\r\n([^\r]*)").findAll(body).map { it.groupValues[1] }.toList()

    @Test fun everyServiceHasARecommendedModelThatExists() {
        assertEquals(12, MeetingChoices.cloud.size)
        for (choice in MeetingChoices.cloud) { assertTrue(choice.preset.id, choice.recommended in choice.models && choice.preset.baseUrl.startsWith("https://")); assertEquals(choice.models.distinct(), choice.models) }
        assertEquals(setOf("elevenlabs", "deepgram", "mistral", "gemini"), MeetingChoices.cloud.filter { it.tellsVoicesApart(it.recommended) }.map { it.preset.id }.toSet())
    }

    @Test fun deepgram() {
        val request = request(config("deepgram"))
        assertEquals("latest", request.url.queryParameter("diarize_model"))
        assertEquals("true", request.url.queryParameter("utterances"))
        assertEquals(listOf("Kubernetes", "Dana"), request.url.queryParameterValues("keyterm"))
        assertEquals("Token secret-key", request.header("Authorization"))
        assertEquals("SOUND", request.text())
        assertFalse("secret-key" in request.url.toString())
        val heard = MeetingCloud.parse(SpeechProtocols.DEEPGRAM, """{"results":{"utterances":[{"start":0.5,"end":1.25,"transcript":"Hi.","speaker":0},{"start":2,"end":3,"transcript":" ","speaker":1},{"start":3.0,"end":4,"transcript":"Yes","speaker":1}]}}""")
        assertEquals(listOf(Heard(500, 1250, "Hi.", "0"), Heard(3000, 4000, "Yes", "1")), heard)
    }

    @Test fun elevenLabs() {
        val request = request(config("elevenlabs"), expected = 3)
        val body = request.text()
        assertEquals(listOf("true"), part(body, "diarize"))
        assertEquals(listOf("3"), part(body, "num_speakers"))
        assertEquals(listOf("de"), part(body, "language_code"))
        assertEquals(listOf("Kubernetes", "Dana"), part(body, "keyterms"))
        assertEquals("secret-key", request.header("xi-api-key"))
        val heard = MeetingCloud.parse(SpeechProtocols.ELEVENLABS, """{"words":[{"text":"Hi","start":0,"end":0.3,"type":"word","speaker_id":"a"},{"text":" ","start":0.3,"end":0.4,"type":"spacing","speaker_id":"a"},
            {"text":"all.","start":0.4,"end":0.8,"type":"word","speaker_id":"a"},{"text":" ","start":0.8,"end":0.9,"type":"spacing"},{"text":"Yes","start":0.9,"end":1.2,"type":"word","speaker_id":"b"},{"text":"(cough)","start":1.2,"end":1.3,"type":"audio_event","speaker_id":"b"}]}""")
        assertEquals(listOf(Heard(0, 800, "Hi all.", "a"), Heard(900, 1200, "Yes", "b")), heard)
    }

    @Test fun gemini() {
        val request = request(config("gemini"))
        val body = request.text()
        assertTrue(""""diarization_mode":"speaker"""" in body && Base64.getEncoder().encodeToString("SOUND".toByteArray()) in body && """"custom_vocabulary":["Kubernetes","Dana"]""" in body)
        assertEquals("secret-key", request.header("x-goog-api-key"))
        fun word(text: String, from: String, to: String, who: String) = """{"type":"word_info","text":"$text","start_offset":"$from","end_offset":"$to","speaker":"$who"}"""
        val heard = MeetingCloud.parse(SpeechProtocols.GEMINI, """{"steps":[{"content":[{"annotations":[${word("Hi", "0.1s", "0.4s", "1")},${word("there.", "0.5s", "0.9s", "1")},${word("你", "1s", "1.2s", "2")},${word("好", "1.2s", "1.4s", "2")}]}]}]}""")
        assertEquals(listOf(Heard(100, 900, "Hi there.", "1"), Heard(1000, 1400, "你好", "2")), heard)
        assertNull("no times", MeetingCloud.parse(SpeechProtocols.GEMINI, """{"steps":[{"content":[{"text":"Hi"}]}]}"""))
    }

    @Test fun servicesLikeOpenAi() {
        val mistral = request(config("mistral")).text()
        assertEquals(listOf("true"), part(mistral, "diarize"))
        assertEquals(listOf("segment"), part(mistral, "timestamp_granularities"))
        val diarize = request(config("openai", "gpt-4o-transcribe-diarize")).text()
        assertEquals(listOf("diarized_json"), part(diarize, "response_format"))
        assertEquals(listOf("auto"), part(diarize, "chunking_strategy"))
        val groq = request(config("groq")).text()
        assertEquals(listOf("verbose_json"), part(groq, "response_format"))
        assertEquals(listOf("Kubernetes, Dana"), part(groq, "prompt"))
        assertEquals(listOf(Heard(0, 1000, "Hi", "speaker_1")), MeetingCloud.parse(SpeechProtocols.OPENAI, """{"segments":[{"start":0,"end":1,"text":" Hi","speaker_id":"speaker_1"}]}"""))
        assertEquals(listOf(Heard(0, 1000, "Hi", "A")), MeetingCloud.parse(SpeechProtocols.OPENAI, """{"segments":[{"start":0,"end":1,"text":" Hi","speaker":"A"}]}"""))
        assertNull(MeetingCloud.parse(SpeechProtocols.OPENAI, """{"text":"Hi"}"""))
        try { MeetingCloud.parse(SpeechProtocols.OPENAI, "<html>"); fail() } catch (_: SpeechRecognitionException) { }
        assertNull("no key, no header", request(MeetingChoices.ownServer("https://home.test/v1", "", "")).header("Authorization"))
    }

    /** Answers one after the other, without a network. */
    private class Service(vararg answers: Pair<Int, String>) {
        val left = ArrayDeque(answers.toList())
        var asked = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            asked++
            val (code, body) = left.removeFirst()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("m").body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
    }

    private fun ear(service: Service, waits: MutableList<Long> = mutableListOf()) = CloudEar(MeetingChoices.ownServer("https://home.test/v1", "", ""), service.client) { waits += it }

    @Test fun triesAgainWhenTheNetworkIsAway() = runBlocking {
        val waits = mutableListOf<Long>()
        assertEquals("Hi", ear(Service(503 to "", 429 to "", 200 to """{"segments":[{"start":0,"end":1,"text":"Hi"}]}"""), waits).timed(sound, null)!!.single().text)
        assertEquals(listOf(2_000L, 6_000L), waits)
        assertEquals("Hi", ear(Service(200 to """{"text":"Hi"}""")).text(FloatArray(16_000)))
    }

    @Test fun aRefusalIsFinal() = runBlocking {
        val key = Service(401 to """{"error":{"message":"Wrong key"}}""")
        try { ear(key).timed(sound, null); fail() } catch (e: RefusedException) { assertTrue(e.message!!, "Wrong key" in e.message!!) }
        assertEquals(1, key.asked)
        // It does not know requests with times, which is no reason to stop.
        assertNull(ear(Service(400 to "")).timed(sound, null))
        val down = Service(500 to "", 500 to "", 500 to "", 500 to "", 200 to "{}")
        try { ear(down).timed(sound, null); fail() } catch (_: SpeechRecognitionException) { }
        assertEquals(4, down.asked)
    }

    @Test fun whatRunsFastest() {
        fun best(vararg all: SpeechSpeed) = bestSpeechProcessor(all.toList())
        val cpu = SpeechSpeed(SpeechProcessor.CPU, 1_000, true)
        assertEquals(SpeechProcessor.NNAPI, best(cpu, SpeechSpeed(SpeechProcessor.XNNPACK, 700, true), SpeechSpeed(SpeechProcessor.NNAPI, 300, true)))
        assertEquals("fast but wrong", SpeechProcessor.XNNPACK, best(cpu, SpeechSpeed(SpeechProcessor.XNNPACK, 700, true), SpeechSpeed(SpeechProcessor.NNAPI, 100, false)))
        assertEquals("not worth it", SpeechProcessor.CPU, best(cpu, SpeechSpeed(SpeechProcessor.GPU, 900, true)))
        assertEquals("did not run", SpeechProcessor.CPU, best(cpu, SpeechSpeed(SpeechProcessor.GPU, null, false)))
        assertEquals(listOf(SpeechProcessor.CPU, SpeechProcessor.XNNPACK, SpeechProcessor.NNAPI), SpeechHardware.candidates("m", null, false, false))
        assertEquals(listOf(SpeechProcessor.CPU, SpeechProcessor.GPU), SpeechHardware.candidates("m", LocalSpeechModelKind.LITERT, false, true))
        assertEquals(listOf(SpeechProcessor.TPU), SpeechHardware.candidates("m", LocalSpeechModelKind.LITERT, true, true))
        assertTrue(sameSpeech("Hello there, everyone.", "hello there everyone"))
        assertFalse(sameSpeech("Hello there", "")); assertFalse(sameSpeech("Hello there", "Goodbye all"))
    }

    @Test fun localModelsForALanguage() {
        assertTrue(MeetingChoices.local("de", null).first().let { it.liteRt == null || it.liteRt!!.tensor == null })
        assertTrue(MeetingChoices.local("en", null).first().id.contains("parakeet", true))
        assertTrue(MeetingChoices.local("zh", null).first().id.startsWith("sense-voice"))
        assertTrue(MeetingChoices.local("ar", null).first().id.startsWith("qwen3"))
        assertTrue("no files for a Pixel elsewhere", MeetingChoices.local("en", null).none { it.liteRt?.tensor != null })
        val own = MeetingChoices.ownServer(" http://192.168.1.4:8000/v1 ", " ", " k ")
        assertEquals(listOf("192.168.1.4:8000", "whisper-1", "k", SpeechCloudPresets.CUSTOM_ID), listOf(own.name, own.model, own.apiKey, own.presetId))
        assertEquals(SpeechEngineType.CLOUD, own.type)
    }
}
