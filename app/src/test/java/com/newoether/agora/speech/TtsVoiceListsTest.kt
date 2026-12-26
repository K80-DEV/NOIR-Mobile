package com.newoether.agora.speech

import com.newoether.agora.data.SpeechEngineType
import com.newoether.agora.data.TextToSpeechConfig
import com.newoether.agora.data.TtsProtocols
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import kotlin.concurrent.thread

class TtsVoiceListsTest {
    private fun config(url: String, protocol: String = TtsProtocols.OPENAI, model: String = "hexgrad/Kokoro-82M", key: String = "k") =
        TextToSpeechConfig(name = "", type = SpeechEngineType.CLOUD, protocol = protocol, baseUrl = url, model = model, apiKey = key)

    private fun asked(config: TextToSpeechConfig) = TtsVoiceLists.requests(config).map { it.url.toString() }

    @Test
    fun `every service is asked in its own way`() {
        assertEquals(
            listOf("https://api.featherless.ai/v1/audio/voices?model=hexgrad%2FKokoro-82M", "https://api.featherless.ai/v1/voices?model=hexgrad%2FKokoro-82M"),
            asked(config("https://api.featherless.ai/v1/")),
        )
        assertEquals(listOf("https://openrouter.ai/api/v1/models?output_modalities=speech"), asked(config("https://openrouter.ai/api/v1")))
        assertEquals(listOf("https://api.together.xyz/v1/voices?model=x"), asked(config("https://api.together.xyz/v1", model = "x")))
        assertTrue(asked(config("https://api.openai.com/v1")).isEmpty())
        assertTrue(asked(config("", key = "")).isEmpty())
        val eleven = TtsVoiceLists.requests(config("https://api.elevenlabs.io/v1", TtsProtocols.ELEVENLABS)).single()
        assertEquals("k", eleven.header("xi-api-key"))
        assertEquals(null, eleven.header("Authorization"))
    }

    @Test
    fun `answers of all shapes`() {
        fun ids(body: String, model: String = "m") = TtsVoiceLists.parse(body, model).map { it.id }
        assertEquals(listOf("af_heart", "am_adam"), ids("""{"voices":["af_heart","am_adam","af_heart"],"uploaded_voices":[]}"""))
        assertEquals(listOf("b"), ids("""{"data":[{"id":"x","supported_voices":["a"]},{"id":"M","supported_voices":["b"]},{"id":"z","supported_voices":null}]}"""))
        assertEquals(listOf("c"), ids("""{"data":[{"model":"m","voices":[{"name":"c"}]}]}"""))
        assertTrue(ids("""{"object":"list","data":[{"id":"gpt","object":"model"}]}""").isEmpty())
        assertTrue(ids("<html>").isEmpty())
        val roger = TtsVoiceLists.parse("""{"voices":[{"voice_id":"Cw","name":"Roger","labels":{"language":"en","gender":"male","accent":"american"}}]}""", "m").single()
        assertEquals(TtsVoicePreset("Cw", "Roger · en, american, male"), roger)
        assertEquals("Marie · fr en", TtsVoiceLists.parse("""{"items":[{"id":"1","name":"Marie","languages":["fr","en"]}]}""", "m").single().label)
    }

    @Test
    fun `the second question counts if the first has no answer`() = runBlocking {
        val answers = ArrayDeque(listOf("404 No" to "", "200 OK" to """["one","two"]""", "401 No" to "", "401 No" to ""))
        val keys = java.util.concurrent.ConcurrentLinkedQueue<String>()
        ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { server ->
            thread(isDaemon = true) {
                runCatching {
                    while (true) server.accept().use { socket ->
                        val lines = socket.getInputStream().bufferedReader()
                        generateSequence { lines.readLine()?.ifEmpty { null } }.filter { it.startsWith("Authorization") }.forEach(keys::add)
                        val (status, body) = answers.removeFirst()
                        socket.getOutputStream().write("HTTP/1.1 $status\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
                    }
                }
            }
            val asked = config("http://127.0.0.1:${server.localPort}/v1")
            assertEquals(listOf("one", "two"), TtsVoiceLists.load(asked).map { it.id })
            assertEquals("Authorization: Bearer k", keys.first())
            val problem = assertThrows(TtsException::class.java) { runBlocking { TtsVoiceLists.load(asked) } }
            assertEquals("HTTP 401", problem.message)
        }
    }

    @Test
    fun `search needs every word`() {
        val voices = listOf(TtsVoicePreset("Cw", "Roger · en, american, male"), TtsVoicePreset("af_heart"))
        assertEquals(listOf("Cw"), voices.matching("male rog").map { it.id })
        assertEquals(2, voices.matching(" ").size)
        assertTrue(voices.matching("nobody").isEmpty())
    }
}
