package com.newoether.agora.viewmodel

import com.newoether.agora.api.StreamEvent
import com.newoether.agora.model.TokenUsage
import org.junit.Assert.assertEquals
import org.junit.Test

class ModelPaceTest {
    private var clock = 0L
    private val pace = ModelPace { clock }

    private fun request(waitMs: Long, writeMs: Long, input: Int?, cached: Int?, output: Int) {
        pace.requestBegins()
        clock += waitMs
        pace.hear(StreamEvent.TextChunk("a"))
        clock += writeMs
        pace.hear(StreamEvent.TextChunk("b"))
        pace.hear(StreamEvent.UsageUpdate(TokenUsage(input.let { it ?: 0 } + output, inputTokenCount = input, cachedInputTokenCount = cached, outputTokenCount = output)))
    }

    @Test
    fun `reading and writing count separately`() {
        // 1,000 tokens a second to read, 50 to write. A long answer does not make the next round long.
        request(waitMs = 20_000, writeMs = 100_000, input = 20_000, cached = 0, output = 5_000)
        assertEquals(20_200 + 16_000L, pace.roundMs())
        // The same server, but it remembers the chat: only what is new has to be read.
        request(waitMs = 1_000, writeMs = 2_000, input = 21_000, cached = 20_000, output = 100)
        assertEquals(200 + 2_000L, pace.roundMs())
        assertEquals(1_200 + 2_000L, ModelPaceTest().run {
            request(1_000, 2_000, 21_000, 20_000, 100)
            pace.roundMs(added = 4_000)
        })
    }

    @Test
    fun `it follows a server that gets slower or faster`() {
        request(1_000, 1_000, 1_000, 500, 100)
        val fast = pace.roundMs()
        repeat(4) { request(10_000, 10_000, 1_000, 500, 100); pace.roundMs() }
        val slow = pace.roundMs()
        assertEquals(10.0, slow.toDouble() / fast, 0.4)
        repeat(4) { request(1_000, 1_000, 1_000, 500, 100); pace.roundMs() }
        assertEquals(1.0, pace.roundMs().toDouble() / fast, 0.2)
    }

    @Test
    fun `without figures the wait itself is what is known`() {
        assertEquals(15_000L, pace.roundMs())
        request(3_000, 0, null, null, 0)
        assertEquals(3_000L, pace.roundMs())
    }
}
