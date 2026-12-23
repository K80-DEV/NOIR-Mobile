package com.newoether.agora.api.local

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.api.HardwareAcceleration
import com.newoether.agora.api.LocalModelIdentity
import com.newoether.agora.api.LocalModelRuntime
import com.newoether.agora.api.LocalProcessor
import com.newoether.agora.api.LocalSpeed
import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.api.ToolFunction
import com.newoether.agora.api.ToolParameters
import com.newoether.agora.api.ToolProperty
import com.newoether.agora.data.LocalChatModelConfig
import com.newoether.agora.data.readsImages
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.MessageSegment
import com.newoether.agora.model.Participant
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LiteRtChatTest {
    @get:Rule val temp = TemporaryFolder()

    private fun user(text: String) = ChatMessage(id = text, text = text, participant = Participant.USER)
    private fun model(text: String) = ChatMessage(id = text, text = text, participant = Participant.MODEL)

    @Test
    fun `parallel calls belong to the text before them and their results form one turn`() {
        fun segment(city: String) = MessageSegment(
            type = "tool", toolName = "weather", toolArgs = """{"city":"$city","days":2}""",
            toolResult = "sunny in $city", toolCallId = city,
        )
        val segments = listOf(segment("Oslo"), segment("Rome"))
        val turns = liteRtTurns(listOf(
            user("Weather?"),
            model("I will look."),
            ChatMessage(id = "tool_1", text = "", participant = Participant.MODEL, segments = segments),
            ChatMessage(id = "result_1", text = "", participant = Participant.USER, segments = segments),
        ))
        assertEquals(listOf("user", "assistant", "tool"), turns.map { it.role })
        assertEquals("I will look.", turns[1].text)
        assertEquals(
            listOf(mapOf("city" to "Oslo", "days" to 2L), mapOf("city" to "Rome", "days" to 2L)),
            turns[1].calls.map { it.arguments },
        )
        assertEquals(listOf("weather" to "sunny in Oslo", "weather" to "sunny in Rome"), turns[2].results)
    }

    @Test
    fun `an unfinished answer is continued and empty turns are left out`() {
        assertEquals(
            listOf("user" to "Hi", "assistant" to "Once", "user" to "Continue."),
            liteRtTurns(listOf(user("Hi"), model(""), model("Once"))).map { it.role to it.text },
        )
    }

    @Test
    fun `arguments survive both ways`() {
        assertEquals(emptyMap<String, Any?>(), liteRtArguments("not json"))
        assertEquals(emptyMap<String, Any?>(), liteRtArguments("[1]"))
        val json = """{"a":[1,"1",true,null],"b":{"c":2.5}}"""
        assertEquals(Json.parseToJsonElement(json), Json.parseToJsonElement(liteRtArguments(liteRtArguments(json))))
        // Models may write a whole number as 3.0.
        assertEquals("""{"days":3,"part":0.5}""", liteRtArguments(mapOf("days" to 3.0, "part" to 0.5)))
    }

    @Test
    fun `a tool keeps its description and parameters`() {
        val tool = ToolDefinition(function = ToolFunction("weather", "Gets \"it\"", ToolParameters(
            properties = mapOf("city" to ToolProperty("string", "Name")), required = listOf("city"),
        )))
        val json = Json.parseToJsonElement(tool.liteRtDescription()).toString()
        assertTrue(json, json.startsWith("""{"name":"weather","description":"Gets \"it\"","parameters":{"type":"object""""))
        assertTrue(json, "\"city\"" in json && "\"required\":[\"city\"]" in json)
    }

    @Test
    fun `only models with a vision part see images`() {
        fun file(name: String, parts: String, magic: String = "LITERTLM") = temp.newFile(name).apply {
            val start = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN).put(magic.toByteArray())
            start.putLong(24, 32L + parts.length)
            writeBytes(start.array() + parts.toByteArray() + "tf_lite_vision_encoder".toByteArray())
        }
        fun sees(file: File, projector: String = "") =
            LocalChatModelConfig(modelId = "m", alias = "m", localFilePath = file.path, mmprojPath = projector).readsImages()
        assertTrue(sees(file("a.litertlm", "tf_lite_vision_encoder model_type")))
        assertFalse("only the list of parts counts", sees(file("b.litertlm", "tf_lite_prefill_decode")))
        assertFalse(sees(file("c.litertlm", "tf_lite_vision_encoder", magic = "NOTAMODL")))
        assertFalse(sees(temp.newFile("empty.litertlm")))
        assertFalse(sees(File("missing.litertlm"), projector = "p.gguf"))
        assertTrue(sees(File("m.gguf"), projector = "p.gguf"))
        assertFalse(sees(File("m.gguf")))
    }

    @Test
    fun `recognizes the image formats LiteRT can read`() {
        assertTrue(isJpegOrPng(byteArrayOf(-1, 0xD8.toByte(), -1, 0)))
        assertTrue(isJpegOrPng(byteArrayOf(0x89.toByte()) + "PNG".toByteArray()))
        assertFalse(isJpegOrPng("RIFF".toByteArray()))
        assertFalse(isJpegOrPng(byteArrayOf()))
    }

    @Test
    fun `reads the token counts of a prompt that does not fit`() {
        assertEquals(1522 to 700, liteRtOverflow(
            "Status Code: 8. Message: Input token ids are too long. Exceeding the maximum number of tokens allowed: 1522 >= 700",
        ))
        assertNull(liteRtOverflow("Something else"))
        assertNull(liteRtOverflow(null))
    }

    @Test
    fun `next to the TPU the CPU looks at the images`() {
        assertEquals(LiteRtProcessor.CPU, liteRtVisionOrder(LiteRtProcessor.TPU).first())
        assertEquals(listOf(LiteRtProcessor.GPU, LiteRtProcessor.CPU), liteRtVisionOrder(LiteRtProcessor.GPU))
        assertEquals(listOf(0, 4, 4, 8), listOf(0, 1, 4, 5).map(::liteRtImageSlots))
    }

    @Test
    fun `a model stays loaded between messages but not after an error`() = runBlocking {
        val events = mutableListOf<String>()
        class Model(val name: String) : AutoCloseable { override fun close() { events += "close $name" } }
        suspend fun run(name: String, images: Int = 0, window: Int = 4096, block: suspend (Model) -> Unit = {}) =
            LocalModelRuntime.runLiteRt("/m.litertlm", window, images, listOf("CPU"),
                open = { events += "open $name"; Model(name) }) { block(it) }
        run("a")
        run("unused")
        run("b", images = 4)
        run("unused")
        assertEquals(listOf("open a", "close a", "open b"), events)
        run("c", window = 2048)
        assertTrue(runCatching { run("unused", window = 2048) { error("broken") } }.isFailure)
        assertEquals(listOf("close b", "open c", "close c"), events.drop(3))
        run("d")
        run("unused", window = 1) { }
        assertTrue(LocalModelIdentity.LiteRt("p", 1, 4, emptyList()).serves(LocalModelIdentity.LiteRt("p", 1, 0, emptyList())))
        assertFalse(LocalModelIdentity.LiteRt("p", 1, 0, emptyList()).serves(LocalModelIdentity.LiteRt("p", 1, 4, emptyList())))
    }

    @Test
    fun `the speed test finds the best processor for a litertlm model`() {
        assertEquals(listOf(LiteRtProcessor.TPU, LiteRtProcessor.CPU, LiteRtProcessor.GPU), liteRtTestProcessors(true, emptySet()))
        assertEquals(listOf(LiteRtProcessor.CPU), liteRtTestProcessors(false, setOf(LocalProcessor.OPENCL)))

        HardwareAcceleration.initialize(ApplicationProvider.getApplicationContext())
        val cpu = LocalSpeed(LiteRtProcessor.CPU, 9.0, 0.3, "One, two, three")
        val gpu = LocalSpeed(LiteRtProcessor.GPU, 30.0, 0.3, "One, two, three")
        fun best(vararg results: LocalSpeed<LiteRtProcessor>): LiteRtProcessor? {
            reportLiteRtSpeeds("model", results.toList())
            return HardwareAcceleration.rememberedLiteRt("model")
        }
        assertEquals(LiteRtProcessor.GPU, best(cpu, gpu))
        assertEquals(LiteRtProcessor.CPU, best(cpu, gpu.copy(reply = "ouslyously")))
        assertEquals(LiteRtProcessor.TPU, best(gpu.copy(processor = LiteRtProcessor.TPU)))
        assertEquals("a failed test changes nothing", LiteRtProcessor.TPU, best(cpu.copy(tokensPerSecond = null)))
    }
}
