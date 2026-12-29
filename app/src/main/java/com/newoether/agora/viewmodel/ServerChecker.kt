package com.newoether.agora.viewmodel

import com.newoether.agora.api.EngineFields
import com.newoether.agora.api.LlmProvider
import com.newoether.agora.api.ProviderConfig
import com.newoether.agora.api.StreamEvent
import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.api.ToolFunction
import com.newoether.agora.api.ToolParameters
import com.newoether.agora.api.ToolProperty
import com.newoether.agora.data.ServerCheck
import com.newoether.agora.data.ServerEngine
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.MessageSegment
import com.newoether.agora.model.Participant
import com.newoether.agora.model.TokenUsage
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeout
import kotlin.random.Random

/** Finds out how a server handles a chat that gets longer: it sends invented text and measures the time to the first word. */
internal class ServerChecker(
    private val provider: LlmProvider,
    private val config: ProviderConfig,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val now: () -> Long = System::currentTimeMillis,
    private val random: Random = Random.Default,
    private val engine: ServerEngine? = null,
) {
    enum class Step { WAKE, READ, AGAIN, REASON, OTHER, TOGETHER }

    private class Reply(val firstMs: Long, val text: String, val thought: String, val usage: TokenUsage?, val writeMs: Long, val chunks: Int)
    private class Pair(val first: Reply, val next: Reply, val nextRequest: List<ChatMessage>, val keeps: Boolean)

    suspend fun check(onStep: (Step) -> Unit = {}): ServerCheck {
        onStep(Step.WAKE)
        ask(listOf(user("Say hello.")), 8)      // a server may have to load the model first
        onStep(Step.READ)
        var lines = LINES
        var normal = pair(lines, onStep)
        if (normal.first.firstMs < TOO_QUICK_MS && normal.next.cached == null) {
            lines *= 4
            normal = pair(lines, onStep)
        }
        var withThinking: Pair? = null
        var withoutTools: Pair? = null
        if (!normal.keeps) {
            onStep(Step.REASON)
            if (normal.first.thought.isNotBlank()) withThinking = pair(lines, thinking = true)
            if (withThinking?.keeps != true) withoutTools = pair(lines, tools = false)
        }
        // With two slots, for example one on each card, a chat may land on the one that does not know it.
        val sometimes = !normal.keeps && withThinking?.keeps != true && withoutTools?.keeps != true && (1..3).any {
            quick(ask(normal.nextRequest, 8), normal.first)
        }
        val good = normal.takeIf { it.keeps } ?: withThinking?.takeIf { it.keeps }
        val afterOther = good?.let {
            onStep(Step.OTHER)
            ask(listOf(user("Name one colour. ${random.nextInt(100_000)}")), 8, tools = false)
            val again = ask(it.nextRequest, 8, thinking = it === withThinking)
            quick(again, it.first)
        }
        onStep(Step.TOGETHER)
        val together = together()
        return ServerCheck(
            at = now(), model = config.modelId,
            tokens = normal.first.usage?.inputTokenCount ?: (book(lines).length / 4),
            firstMs = normal.first.firstMs, nextMs = normal.next.firstMs,
            keeps = normal.keeps, keepsWithThinking = withThinking?.keeps == true, keepsWithoutTools = withoutTools?.keeps == true,
            keepsSometimes = sometimes, keepsAfterOther = afterOther ?: false, together = together, engine = engine,
            writesPerSecond = normal.first.run {
                val words = usage?.outputTokenCount ?: chunks
                if (words >= 8 && writeMs > 0) (words - 1) * 1000f / writeMs else null
            },
        )
    }

    /** A long text and a question, then the answer and one more question, as in a real chat. */
    private suspend fun pair(lines: Int, onStep: (Step) -> Unit = {}, thinking: Boolean = false, tools: Boolean = true): Pair {
        val start = listOf(user(book(lines) + "\n\nIn one sentence: what is this list about?"))
        val first = ask(start, ANSWER_TOKENS, thinking, tools)
        onStep(Step.AGAIN)
        val answer = ChatMessage(
            id = "model_${random.nextInt()}", text = first.text.ifBlank { "It is a list of things and their prices." }, participant = Participant.MODEL,
            thoughts = first.thought.takeIf { thinking && it.isNotBlank() },
            segments = if (!thinking || first.thought.isBlank()) null else listOf(
                MessageSegment(type = "thought", content = first.thought), MessageSegment(type = "answer", content = first.text),
            ),
        )
        val request = start + answer + user("Thank you. Which thing comes first?")
        val next = ask(request, 8, thinking, tools)
        return Pair(first, next, request, quick(next, first))
    }

    private fun quick(next: Reply, first: Reply): Boolean {
        val told = next.usage?.inputTokenCount?.takeIf { it > 0 }
        val cached = next.cached
        // Some servers report 0 although they do reuse it, so the clock may say yes as well.
        return cached != null && told != null && cached * 2 >= told || next.firstMs * 2 < first.firstMs
    }

    private val Reply.cached get() = usage?.cachedInputTokenCount

    /** True if a short question is answered while a long answer is still being written. */
    private suspend fun together(): Boolean = coroutineScope {
        val started = CompletableDeferred<Unit>()
        // The pieces are counted, not the time: a busy phone notices the end of an answer late, and the next one seems to be earlier.
        val pieces = AtomicInteger()
        val long = async {
            try {
                ask(listOf(user("Count from 1 to 200, with a comma between the numbers.")), 160, tools = false) { pieces.incrementAndGet(); started.complete(Unit) }
            } finally {
                started.complete(Unit)
            }
        }
        started.await()
        var before = Int.MAX_VALUE
        ask(listOf(user("Say yes.")), 4, tools = false) { if (before == Int.MAX_VALUE) before = pieces.get() }
        long.await()
        // The last few may still be on their way when the server has already turned to the next question.
        pieces.get() - before.toLong() > pieces.get() / 20
    }

    private suspend fun ask(
        messages: List<ChatMessage>, tokens: Int, thinking: Boolean = false, tools: Boolean = true, onPiece: () -> Unit = {},
    ): Reply = withTimeout(MOST_MS) {
        val using = config.copy(
            systemPrompt = "You are a helpful assistant.", maxTokens = tokens, tools = if (tools) TOOLS else null,
            engine = EngineFields(keepThinking = true).takeIf { thinking && engine != null },
            includeAssistantReasoning = thinking, replayReasoningInHistory = thinking, requestResolver = null, userPrepend = null, userPostpend = null,
        )
        val start = clock()
        var first = 0L
        var last = start
        var chunks = 0
        var usage: TokenUsage? = null
        val text = StringBuilder()
        val thought = StringBuilder()
        fun heard() {
            last = clock()
            if (chunks++ == 0) first = last
            onPiece()
        }
        provider.generateResponse(messages, using).collect { event ->
            when (event) {
                is StreamEvent.TextChunk -> if (event.text.isNotEmpty()) { heard(); text.append(event.text) }
                is StreamEvent.ThoughtChunk -> if (event.thought.isNotEmpty()) { heard(); thought.append(event.thought) }
                is StreamEvent.ToolCallUpdate, is StreamEvent.ToolCallRequest, is StreamEvent.ToolCallsRequest -> heard()
                is StreamEvent.UsageUpdate -> usage = event.usage
                // The limit is meant to be reached here.
                is StreamEvent.Error -> if (event.error !is com.newoether.agora.api.GenerationError.OutputTruncated) throw ServerCheckException(event.message)
                else -> Unit
            }
        }
        if (chunks == 0) first = clock()
        Reply((first - start).coerceAtLeast(1), text.toString(), thought.toString(), usage, last - first, chunks)
    }

    /** Different from the first line on, so that nothing of an earlier test helps. */
    private fun book(lines: Int): String = buildString {
        repeat(lines) { append("${random.nextInt(10_000)}. The ${COLOURS.random(random)} ${THINGS.random(random)} costs ${random.nextInt(900)} coins and stands in room ${random.nextInt(99)}.\n") }
    }

    private fun user(text: String) = ChatMessage(id = "user_${random.nextInt()}", text = text, participant = Participant.USER)

    private companion object {
        const val LINES = 150
        const val ANSWER_TOKENS = 120
        const val TOO_QUICK_MS = 800L
        const val MOST_MS = 10 * 60_000L
        val COLOURS = listOf("blue", "green", "red", "yellow", "white", "black", "brown", "grey")
        val THINGS = listOf("lamp", "table", "clock", "chair", "mirror", "carpet", "shelf", "vase", "piano", "bench")
        val TOOLS = listOf(
            ToolDefinition(function = ToolFunction(
                "read_note", "Reads one of the user's notes. Not needed for lists in the chat.",
                ToolParameters(properties = mapOf("name" to ToolProperty("string", "Name of the note")), required = listOf("name")),
            )),
        )
    }
}

internal class ServerCheckException(message: String) : Exception(message)
