package com.newoether.agora.api.util

import com.newoether.agora.api.OpenAiContentPart
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.Participant
import com.newoether.agora.model.ModelConstants as Constants

/** What the model wrote before a tool call, kept with the call. */
const val SAID_SEGMENT = "said"

/**
 * An answer with tool calls is stored as its rounds of tools and one row with everything the model
 * thought and said in all of them. Sent like that, the same thinking and words arrive twice and in
 * another order than the model wrote them, and its server has to read the chat again from there on.
 *
 * This puts the words before a call back to the call, and leaves in the last row only what came
 * after the last tool.
 */
internal class SentRounds(messages: List<ChatMessage>) {
    private val rounds = messages.filter { it.id.startsWith(Constants.TOOL_MSG_PREFIX) }
        .groupBy({ it.runId }, { it.segments.orEmpty() }).mapValues { (_, segments) -> segments.flatten() }

    fun said(round: ChatMessage): List<OpenAiContentPart>? =
        round.segments.orEmpty().filter { it.type == SAID_SEGMENT }.joinToString("") { it.content }
            .takeIf { it.isNotBlank() }?.let { listOf(OpenAiContentPart(type = "text", text = it)) }

    fun rest(message: ChatMessage): ChatMessage {
        if (message.participant == Participant.USER || message.id.startsWith(Constants.TOOL_MSG_PREFIX) ||
            message.id.startsWith(Constants.RESULT_MSG_PREFIX)
        ) return message
        val sent = rounds[message.runId].orEmpty()
        val thoughts = sent.filter { it.type == "thought" }.map { it.content }
        val own = message.segments.orEmpty().filter { it.type == "thought" }.map { it.content }
        // Only an exact beginning counts: anything else was not sent before.
        val repeated = thoughts.isNotEmpty() && own.size >= thoughts.size && own.subList(0, thoughts.size) == thoughts
        var skip = if (repeated) thoughts.size else 0
        var text = message.text
        for (piece in sent.filter { it.type == SAID_SEGMENT }) {
            val words = piece.content.trim()
            val left = text.trimStart()
            if (!left.startsWith(words)) break
            text = left.removePrefix(words).trimStart()
        }
        // An answer that ended with a tool has nothing left to say. An empty message would confuse the model.
        if (text.isBlank()) text = message.text
        if (skip == 0 && text == message.text) return message
        return message.copy(
            text = text,
            segments = message.segments?.filter { it.type != "thought" || skip-- <= 0 },
        )
    }
}
