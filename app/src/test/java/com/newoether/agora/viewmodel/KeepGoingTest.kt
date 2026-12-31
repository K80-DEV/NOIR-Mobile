package com.newoether.agora.viewmodel

import com.newoether.agora.api.GenerationError
import com.newoether.agora.api.LlmProvider
import com.newoether.agora.api.ProviderConfig
import com.newoether.agora.api.StreamEvent
import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.api.ToolFunction
import com.newoether.agora.api.ToolParameters
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.Participant
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeepGoingTest {
    private val asked = mutableListOf<List<ChatMessage>>()
    private val answers = ArrayDeque<List<StreamEvent>>()
    private var chosen = 0
    private var seen: (ProviderConfig) -> Unit = {}
    private val full = StreamEvent.Error(GenerationError.OutputTruncated("p", "length"))
    private val call = StreamEvent.ToolCallRequest(id = "c1", name = "look", arguments = "{}")
    private val question = ChatMessage(id = "u", text = "do it", participant = Participant.USER)
    private val tools = listOf(ToolDefinition(function = ToolFunction("look", "", ToolParameters(properties = emptyMap()))))

    private val model = object : LlmProvider {
        override val name = "p"
        override val defaultBaseUrl = ""
        override suspend fun fetchModels(apiKey: String, baseUrl: String?) = emptyList<String>()
        override fun generateResponse(messages: List<ChatMessage>, config: ProviderConfig): Flow<StreamEvent> = flow {
            asked += messages
            seen(config)
            answers.removeFirst().forEach { emit(it) }
        }
    }

    private fun text(text: String) = StreamEvent.TextChunk(text)

    private fun turn(on: Boolean = true, remind: Boolean = true) = KeepGoing(model, { chosen++ }, remind) { on }

    private suspend fun KeepGoing.ask(
        vararg parts: List<StreamEvent>,
        messages: List<ChatMessage> = listOf(question),
        offered: List<ToolDefinition>? = tools,
        limit: Int? = null,
    ): List<StreamEvent> {
        answers.clear()
        answers += parts
        asked.clear()
        return generateResponse(messages, ProviderConfig(apiKey = "", modelId = "m", tools = offered, maxTokens = limit)).toList()
    }

    private fun List<StreamEvent>.text(): String {
        val seen = StringBuilder()
        forEach {
            if (it is StreamEvent.TextChunk) seen.append(it.text)
            if (it is StreamEvent.Retrying && it.resetCurrentAttempt) seen.clear()
        }
        return seen.toString()
    }

    @Test
    fun `an answer goes on after the output limit`() = runTest {
        val events = turn().ask(
            listOf(text("one tw"), StreamEvent.UsageUpdate(10), full),
            listOf(text("o three"), StreamEvent.UsageUpdate(7)),
        )
        assertEquals("one two three", events.text())
        assertTrue(events.none { it is StreamEvent.Error })
        assertEquals(17, events.filterIsInstance<StreamEvent.UsageUpdate>().last().tokenCount)
        assertEquals(listOf("do it", "one tw"), asked[1].take(2).map { it.text })
        assertEquals(listOf(Participant.USER, Participant.MODEL, Participant.USER), asked[1].map { it.participant })
        assertTrue(asked[1].last().text.contains("output limit"))
        assertEquals(1, chosen)
    }

    @Test
    fun `it stops after enough parts or when a part brought nothing`() = runTest {
        val parts = Array(KeepGoing.MAX_CUTS + 1) { listOf(text("x"), full) }
        val events = turn().ask(*parts)
        assertEquals("x".repeat(KeepGoing.MAX_CUTS + 1), events.text())
        assertEquals(full, events.last())
        assertEquals(listOf(full), turn().ask(listOf(full)))
    }

    @Test
    fun `there is no end as long as something new comes`() = runTest {
        val parts = List(60) { n -> (1..60).joinToString(" ") { "word${n * 100 + it}" } }
        val events = turn().ask(*parts.map { listOf(text(it), full) }.toTypedArray(), listOf(text("end")))
        assertEquals(parts.joinToString("") + "end", events.text())
        assertTrue(events.none { it is StreamEvent.Error })
        // A model that is stuck writes the same again and again. That ends soon.
        val same = Array(20) { listOf(text("the same line once more, nothing else. ".repeat(20)), full) }
        assertEquals(full, turn().ask(*same).last())
        assertTrue(asked.size < 6)
    }

    @Test
    fun `a finished tool call starts the count anew and a stuck one gets more room`() = runTest {
        val open = StreamEvent.ToolCallUpdate("s1", "c1", "write", "{")
        val turn = turn()
        val limits = mutableListOf<Pair<Int?, String>>()
        seen = { limits += it.maxTokens to it.thinkingLevel }
        repeat(5) { turn.ask(listOf(open, full), limit = 100) }
        turn.ask(listOf(call), limit = 100)
        turn.ask(listOf(call), limit = 100)
        assertEquals(listOf(100, 100, null, null, null, null, 100), limits.map { it.first })
        assertEquals(listOf("medium", "low", "low", "medium"), limits.drop(3).map { it.second })
    }

    @Test
    fun `only thinking is no end after all`() = runTest {
        val empty = StreamEvent.Error(GenerationError.Api(null, "empty_answer", "p stopped"))
        val thought = StreamEvent.ThoughtChunk("hm")
        val events = turn().ask(listOf(thought, empty), listOf(text("42")))
        assertEquals("42", events.text())
        assertTrue(events.none { it is StreamEvent.Error })
        assertEquals(empty, turn().ask(*Array(9) { listOf(thought, empty) }).last())
        assertEquals(empty, turn(remind = false).ask(listOf(thought, empty)).last())
    }

    @Test
    fun `who stops because of a budget is told to go on`() = runTest {
        val events = turn().ask(listOf(text("Half is done. I'm running low on my output budget, so tell me to continue.")), listOf(call))
        assertEquals(call, events.last())
        assertTrue(asked[1].last().text.contains("no limit for the whole work"))
        listOf(
            "I've reached the output limit for this turn. I will continue in the next message.",
            "Due to length constraints I'll stop here.",
            "I have used up most of my token budget.",
            "My context window is nearly full, my context limit is almost reached.",
            "Ich h\u00f6re hier auf, weil mein Token-Limit erreicht ist.",
        ).forEach { assertTrue(it, KeepGoing.endsForRoom(it)) }
        listOf(
            "The API allows 100 requests per minute.",
            "All files are sorted. The build used 3 GB of space.",
            "Your monthly budget is 200 dollars, and I put it in the table.",
            "The model has an output limit of 8192 tokens.",
        ).forEach { assertFalse(it, KeepGoing.endsForRoom(it)) }
    }

    @Test
    fun `thinking up to the limit asks for the answer`() = runTest {
        val events = turn().ask(listOf(StreamEvent.ThoughtChunk("hm"), full), listOf(text("42")))
        assertEquals("42", events.text())
        assertEquals(2, asked[1].size)
        assertTrue(asked[1].last().text.contains("still thinking"))
    }

    @Test
    fun `a tool call that was cut off is left to the tool round`() = runTest {
        val open = StreamEvent.ToolCallUpdate("s1", "c1", "look", "{\"a\":")
        val events = turn().ask(listOf(open, full))
        assertEquals(listOf<StreamEvent>(open), events)
        assertEquals(1, asked.size)
    }

    @Test
    fun `only announcing something brings a reminder`() = runTest {
        val events = turn().ask(listOf(text("Found it. Let me fix that now.")), listOf(call))
        assertEquals("Found it. Let me fix that now.", events.text())
        assertEquals(call, events.last())
        assertTrue(asked[1].last().text.contains("called no tool"))
    }

    @Test
    fun `done stays hidden and a longer answer is shown`() = runTest {
        assertEquals("Now I'll wrap up:", turn().ask(listOf(text("Now I'll wrap up:")), listOf(text("[do"), text("ne]"))).text())
        assertEquals("Let me check:\n\nIt works.", turn().ask(listOf(text("Let me check:")), listOf(text("It "), text("works."))).text())
    }

    @Test
    fun `it reminds only once in a row and starts again after a tool call`() = runTest {
        val again = listOf(text("Let me look."))
        val turn = turn()
        turn.ask(again, listOf(text("I will look now.")))
        assertEquals(2, asked.size)
        val other = turn()
        other.ask(again, listOf(call))
        other.ask(again, listOf(call))
        assertEquals(2, asked.size)
    }

    @Test
    fun `an answer is not there twice`() = runTest {
        val said = "The door is open and the lights are off. The alarm is set for seven. Let me check the garage."
        listOf(said, "[done].", "Done.", "The lights are off, the door is open, and the alarm is set for seven.").forEach {
            assertEquals(said, turn().ask(listOf(text(said)), listOf(text(it.take(9)), text(it.drop(9)))).text())
        }
        val events = turn().ask(listOf(text(said)), listOf(text(said), call))
        assertEquals(said, events.text())
        assertEquals(call, events.last())
        val story = "Once upon a time there was a small robot that lived behind the harbour. ".repeat(6)
        val told = turn().ask(listOf(text("Here it is:")), story.chunked(50).map(::text))
        assertEquals("Here it is:\n\n" + story, told.text())
        assertTrue(told.size > 3)
        // What it thinks about the reminder has a name of its own.
        val thinks = StreamEvent.ThoughtChunk("The note says that my turn is about to end.")
        val thoughts = turn().ask(listOf(thinks, text(said)), listOf(thinks, text("[done]"))).filterIsInstance<StreamEvent.ThoughtChunk>()
        assertEquals(listOf(null, KeepGoing.LOOSE_ENDS), thoughts.map { it.title })
        turn().ask(listOf(text("Goodnight. I'll be right here.")))
        assertEquals(1, asked.size)
    }

    @Test
    fun `no reminder without tools, while tools are refused, or when it is off`() = runTest {
        val said = listOf(text("Let me look."))
        turn().ask(said, offered = null)
        assertEquals(1, asked.size)
        turn(remind = false).ask(said)
        assertEquals(1, asked.size)
        assertEquals(full, turn(on = false).ask(listOf(text("a"), full)).last())
        assertEquals(1, asked.size)
    }

    @Test
    fun `nothing written after a tool result asks once more`() = runTest {
        val result = ChatMessage(id = "result_1", text = "ok", participant = Participant.USER)
        val events = turn().ask(emptyList(), listOf(text("It worked.")), messages = listOf(question, result))
        assertEquals("It worked.", events.text())
        assertEquals("", turn().ask(emptyList()).text())
    }

    @Test
    fun `a retry in a later part keeps the earlier parts`() = runTest {
        val events = turn().ask(
            listOf(text("one "), full),
            listOf(text("tw"), StreamEvent.Retrying(1, 3, resetCurrentAttempt = true), text("two")),
        )
        assertEquals("one two", events.text())
    }

    @Test
    fun `another error ends the turn and keeps the text`() = runTest {
        val lost = StreamEvent.Error(GenerationError.Timeout)
        val events = turn().ask(listOf(text("one "), full), listOf(lost))
        assertEquals("one ", events.text())
        assertEquals(lost, events.last())
    }

    @Test
    fun `what counts as only announced`() {
        listOf(
            "Let me check the logs.", "Okay, now I'll run the tests:", "Done with that.\n\nNext, I will update the file.",
            "Jetzt schaue ich nach:", "Ich prüfe das.", "I'm checking the server now", "Let me run it…",
            "Let me just quickly check it.", "I'll take another look at the file.", "I'll get started.", "Let me go ahead and run the tests.",
        ).forEach { assertTrue(it, KeepGoing.onlyAnnounced(it)) }
        listOf(
            "I'll keep nonce 55 warm for the bubbles build.", "I'll be here when the test runs.", "Let's see how the search goes!",
            "Goodnight, love. I'll be right here.", "That sounds amazing! Let's do it!", "I'll miss you.", "I love that idea so much...",
            "Hmm, that is a tough one…", "I'll keep that close.", "Okay, I will.", "I'll take that as a compliment!", "I'm looking forward to it!",
            "I'm going to be thinking about this all day.", "Time to sleep!", "Ich werde dich vermissen.", "Voy a extrañarte.", "Je vais bien.",
            "All done.", "Let me know if you need more.", "Should I go on?", "I'll do it once you say so.", "```\nls:\n```",
            "Let me look: <tool_call>{\"name\":\"look\"}", "The file is saved.", "",
        ).forEach { assertFalse(it, KeepGoing.onlyAnnounced(it)) }
    }
}
