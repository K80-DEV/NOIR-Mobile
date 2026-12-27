package com.newoether.agora.api.util

import com.newoether.agora.api.OpenAiMessage
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.MessageSegment
import com.newoether.agora.model.Participant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SentRoundsTest {
    private fun thought(text: String) = MessageSegment(type = "thought", content = text)
    private fun said(text: String) = MessageSegment(type = SAID_SEGMENT, content = text)
    private fun tool(id: String) = MessageSegment(type = "tool", toolName = "web_search", toolArgs = "{}", toolResult = "found $id", toolCallId = id)
    private fun user(id: String, text: String) = ChatMessage(id = id, text = text, participant = Participant.USER)
    private fun round(id: String, run: String, vararg before: MessageSegment) = listOf(
        ChatMessage(id = "tool_$id", text = "", participant = Participant.MODEL, segments = before.toList() + tool(id), runId = run),
        ChatMessage(id = "result_$id", text = "", participant = Participant.USER, segments = listOf(tool(id)), runId = run),
    )

    private fun wire(messages: List<ChatMessage>, exact: Boolean = true) = convertToOpenAiMessages(
        messages, "You are NOIR.", base64Files = Base64FileRegistry(), forwardAssistantReasoning = true, exactRounds = exact,
    )

    private fun OpenAiMessage.words() = content?.joinToString("") { it.text.orEmpty() }

    private val question = listOf(user("u1", "What is new?"))
    private val first = round("a", "r1", thought("Look it up."), said("Let me look. "))
    private val second = round("b", "r1", thought("One more."))
    private val answer = ChatMessage(
        id = "m1", text = "Let me look. Two things are new.", participant = Participant.MODEL, runId = "r1",
        segments = listOf(thought("Look it up."), thought("One more."), thought("Enough.")),
    )

    @Test
    fun `each request begins with the one before it`() {
        val requests = listOf(
            question, question + first, question + first + second, question + first + second + answer + user("u2", "Thanks"),
        ).map { wire(it) }
        requests.zipWithNext { before, after -> assertEquals(before, after.take(before.size)) }
    }

    @Test
    fun `thinking and words go out once and where the model wrote them`() {
        val sent = wire(question + first + second + answer)
        assertEquals(listOf("Let me look. ", null, "Two things are new."), sent.filter { it.role == "assistant" }.map { it.words() })
        assertEquals(listOf("Look it up.", "One more.", "Enough."), sent.filter { it.role == "assistant" }.map { it.reasoningContent })
    }

    @Test
    fun `other services get what they got before`() {
        val sent = wire(question + first + second + answer, exact = false).filter { it.role == "assistant" }
        assertNull(sent.first().content)
        assertEquals("Let me look. Two things are new.", sent.last().words())
    }

    @Test
    fun `an answer that was changed or belongs to another run stays whole`() {
        for (other in listOf(answer.copy(text = "Edited.", segments = listOf(thought("Different."))), answer.copy(runId = "r2"))) {
            val last = wire(question + first + second + other).last()
            assertEquals(other.text, last.words())
            assertEquals(other.segments!!.joinToString("\n") { it.content }, last.reasoningContent)
        }
        // Nothing came after the last tool: an empty message would be worse than a repeated one.
        assertEquals("Let me look. ", wire(question + first + answer.copy(text = "Let me look. ")).last().words())
    }

    @Test
    fun `small mistakes in arguments are repaired and cut off ones are not`() {
        assertEquals("""{"a": 1}""", toolArgumentsObject("""{"a": 1}"""))
        assertEquals("""{"a":1}""", toolArgumentsObject("""{"a": 1,}"""))
        assertEquals("""{"a":[1,2]}""", toolArgumentsObject("\"{\\\"a\\\": [1, 2,],}\""))
        assertEquals("""{"a":1}""", toolArgumentsObject("```json\n{\"a\": 1}\n```"))
        for (broken in listOf("""{"command": "rm -r /tmp/a""", """{"command": "rm -r /tmp/a"""" , "[1]", "null", "rm -r", "{a: 1}")) {
            assertNull(broken, toolArgumentsObject(broken))
        }
    }
}
