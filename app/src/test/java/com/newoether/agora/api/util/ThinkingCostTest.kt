package com.newoether.agora.api.util

import com.newoether.agora.api.StreamEvent
import java.lang.management.ManagementFactory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Once, 100 KB of thinking made 1 GB of copies, because each word copied everything before it. */
class ThinkingCostTest {
    private fun through(vararg events: StreamEvent): List<StreamEvent> = runBlocking {
        val out = mutableListOf<StreamEvent>()
        ProviderStreamNormalizer(null).apply { events.forEach { emit(it, out::add) }; finish(out::add) }
        out
    }
    private fun List<StreamEvent>.thought() = filterIsInstance<StreamEvent.ThoughtChunk>().joinToString("") { it.thought }

    private fun cost(event: StreamEvent, first: StreamEvent? = null): Pair<Long, Int> = runBlocking {
        val bean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val normalizer = ProviderStreamNormalizer(null)
        var length = 0
        val before = bean.getThreadAllocatedBytes(Thread.currentThread().id)
        first?.let { normalizer.emit(it) { } }
        repeat(20_000) { normalizer.emit(event) { length += (it as? StreamEvent.ThoughtChunk)?.thought?.length ?: 0 } }
        (bean.getThreadAllocatedBytes(Thread.currentThread().id) - before) / 1_000_000 to length
    }

    @Test fun `long thinking is not copied for every word`() {
        val (native, length) = cost(StreamEvent.ThoughtChunk("word "))
        assertEquals(100_000, length)
        assertTrue("$native MB", native < 100)
        val (inline, _) = cost(StreamEvent.TextChunk("word "), StreamEvent.TextChunk("<think>"))
        assertTrue("$inline MB", inline < 100)
    }

    @Test fun `thinking that comes in both ways is still shown once`() {
        assertEquals("one two three", through(
            StreamEvent.ThoughtChunk("one "), StreamEvent.ThoughtChunk("two "),
            StreamEvent.TextChunk("<think>one two three</think>answer"),
        ).thought())
        assertEquals("one two three", through(
            StreamEvent.TextChunk("<think>one two </think>"), StreamEvent.ThoughtChunk("one two "), StreamEvent.ThoughtChunk("three"),
        ).thought())
        assertEquals("different and other", through(
            StreamEvent.ThoughtChunk("different and "), StreamEvent.TextChunk("<think>other</think>x"),
        ).thought())
    }
}
