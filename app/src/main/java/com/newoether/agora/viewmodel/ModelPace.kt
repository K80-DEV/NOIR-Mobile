package com.newoether.agora.viewmodel

import com.newoether.agora.api.StreamEvent
import com.newoether.agora.model.TokenUsage

/**
 * How fast the model reads and writes right now, measured with every request of an answer. From that follows what one more
 * round costs, and so how long waiting for a slow lookup is the better choice. A server that is busy now may be free in a
 * minute, so nothing of this is stored and the newest request counts most.
 */
internal class ModelPace(private val now: () -> Long) {
    private var asked = now()
    private var first = 0L
    private var last = 0L
    private var characters = 0
    private var usage: TokenUsage? = null
    /** Milliseconds for one token. */
    private var reading = 0.0
    private var writing = 0.0
    private var measured = false

    fun requestBegins() {
        asked = now()
        first = 0L
        last = 0L
        characters = 0
        usage = null
    }

    fun hear(event: StreamEvent) {
        when (event) {
            is StreamEvent.TextChunk -> wrote(event.text.length)
            is StreamEvent.ThoughtChunk -> wrote(event.thought.length)
            is StreamEvent.ToolCallUpdate, is StreamEvent.ToolCallRequest, is StreamEvent.ToolCallsRequest -> wrote(0)
            is StreamEvent.UsageUpdate -> usage = event.usage
            is StreamEvent.Retrying -> requestBegins()
            else -> Unit
        }
    }

    private fun wrote(length: Int) {
        last = now()
        if (first == 0L) first = last
        characters += length
    }

    /** What one more round would take, with [added] characters of new results. */
    fun roundMs(added: Int = 0): Long {
        if (first == 0L) return USUAL_MS
        val wait = (first - asked).coerceAtLeast(1)
        val input = usage?.inputTokenCount?.takeIf { it > 0 }
        val cached = usage?.cachedInputTokenCount ?: 0
        val read = if (input == null) 0 else (input - cached).coerceAtLeast(1)
        // Tokens the model wrote. Without a figure, about four characters are one.
        val wrote = usage?.outputTokenCount?.takeIf { it > 0 } ?: (characters / 4)
        val pace = if (wrote > 1 && last > first) (last - first).toDouble() / wrote else 0.0
        // The time until the first word is reading, the way there and the queue, so little text says little about reading.
        val rate = if (read >= MEANS_SOMETHING) wait.toDouble() / read else 0.0
        writing = mixed(writing, pace)
        reading = mixed(reading, rate)
        measured = true
        val new = FEW_TOKENS + added / 4
        // Without a cache it reads everything again.
        val again = if (input == null || cached > 0) new else input + new
        val beginning = if (reading > 0) reading * again else wait.toDouble()
        return (beginning + writing * wrote.coerceIn(CALL_TOKENS, MOST_THOUGHT)).toLong()
    }

    private fun mixed(before: Double, newest: Double) = when {
        newest <= 0 -> before
        before <= 0 || !measured -> newest
        else -> (before + 2 * newest) / 3
    }

    private companion object {
        const val USUAL_MS = 15_000L
        const val MEANS_SOMETHING = 200
        const val FEW_TOKENS = 200
        const val CALL_TOKENS = 60
        const val MOST_THOUGHT = 800
    }
}
