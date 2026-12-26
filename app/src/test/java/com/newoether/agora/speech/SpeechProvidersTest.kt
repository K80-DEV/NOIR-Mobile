package com.newoether.agora.speech

import com.newoether.agora.data.SpeechEngineType
import com.newoether.agora.data.SpeechProtocols
import com.newoether.agora.data.SpeechRecognitionConfig
import com.newoether.agora.data.TextToSpeechConfig
import com.newoether.agora.data.TtsProtocols
import com.newoether.agora.meeting.Heard
import com.newoether.agora.meeting.MeetingCloud
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechProvidersTest {
    private fun ask(id: String, text: String = "Hello."): Pair<String, String> {
        val preset = TtsCloudPresets.byId(id)
        val request = CloudTtsProtocol.buildRequest(
            TextToSpeechConfig("t", "t", SpeechEngineType.CLOUD, preset.protocol, id, preset.baseUrl, preset.defaultModel, "key", preset.defaultVoice), text,
        )
        assertEquals("Bearer key", request.header("Authorization"))
        return request.url.toString() to Buffer().also { request.body!!.writeTo(it) }.readUtf8()
    }

    @Test
    fun everyProviderIsAskedItsOwnWay() {
        ask("featherless").let { (url, body) ->
            assertEquals("https://api.featherless.ai/v1/audio/speech", url)
            assertTrue(body, "\"voice\":\"af_heart\"" in body && "\"hexgrad/Kokoro-82M\"" in body && "\"pcm\"" in body)
        }
        assertTrue("\"wav\"" in ask("together").second)
        assertTrue("\"voice_id\":\"gb_jane_neutral\"" in ask("mistral").second)
        ask("chutes").let { (url, body) -> assertTrue(url.endsWith("/speak") && "\"text\":\"Hello.\"" in body && "model" !in body) }
        ask("groq").let { (_, body) -> assertTrue(body, "\"wav\"" in body && "\"hannah\"" in body) }
    }

    @Test
    fun everyPresetCanBeSavedAndHasAVoice() {
        TtsCloudPresets.all.forEach { preset ->
            assertTrue(preset.id, preset.protocol in TtsProtocols.all)
            if (!preset.custom) preset.models.forEach { assertTrue("${preset.id} $it", preset.voicesFor(it).isNotEmpty()) }
        }
        assertEquals("Kore", TtsCloudPresets.byId("openrouter").voicesFor("google/gemini-3.8-flash-tts").first().id)
        assertEquals("abdullah", TtsCloudPresets.byId("groq").voicesFor("canopylabs/orpheus-arabic-saudi").first().id)
        SpeechCloudPresets.all.forEach { assertTrue(it.id, it.protocol in SpeechProtocols.all) }
        assertEquals(TtsCloudPresets.all.size, TtsCloudPresets.all.distinctBy { it.id }.size)
    }

    @Test
    fun longTextInPiecesForGroq() {
        val text = "This is a sentence of some length. ".repeat(20).trim()
        val groq = TextToSpeechConfig("t", "t", SpeechEngineType.CLOUD, TtsProtocols.GROQ)
        val pieces = CloudTtsProtocol.pieces(groq, listOf(text, "Short."))
        assertTrue(pieces.all { it.length <= 200 })
        assertEquals("$text Short.", pieces.joinToString(" "))
        assertEquals(listOf(200, 50), CloudTtsProtocol.pieces(groq, listOf("x".repeat(250))).map { it.length })
        assertEquals(listOf(text), CloudTtsProtocol.pieces(groq.copy(protocol = TtsProtocols.OPENAI), listOf(text)))
    }

    @Test
    fun answers() {
        assertEquals("QUJD", CloudTtsProtocol.soundInJson("""{"audio_data":"QUJD"}"""))
        assertNull(CloudTtsProtocol.soundInJson("""{"error":"no"}"""))
        assertNull(CloudTtsProtocol.soundInJson("nothing"))
        val config = SpeechRecognitionConfig(name = "c", type = SpeechEngineType.CLOUD, protocol = SpeechProtocols.CHUTES, baseUrl = "https://c", model = "m", apiKey = "key", language = "de-DE")
        val request = CloudSpeechProtocol.buildRequest(config, ByteArray(3)) { "QUJD" }
        assertEquals("https://c/stt/whisper", request.url.toString())
        assertEquals("""{"audio_b64":"QUJD","return_timestamps":false,"language":"de"}""", Buffer().also { request.body!!.writeTo(it) }.readUtf8())
        assertEquals("Hi", CloudSpeechProtocol.parseTranscript(SpeechProtocols.CHUTES, """{"text":" Hi "}"""))
        assertEquals(
            listOf(Heard(500, 1500, "Hi", null)),
            MeetingCloud.parse(SpeechProtocols.CHUTES, """{"chunks":[{"timestamp":[0.5,1.5],"text":" Hi"},{"timestamp":[null,1],"text":"x"},{"text":"y"}]}"""),
        )
        assertNull(MeetingCloud.parse(SpeechProtocols.CHUTES, """{"text":"Hi"}"""))
    }
}
