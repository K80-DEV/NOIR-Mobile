package com.newoether.agora.viewmodel

import com.newoether.agora.api.StreamEvent
import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.model.RunEffect
import com.newoether.agora.model.RunEffectIdentity
import com.newoether.agora.model.ToolExecutionStates
import com.newoether.agora.tool.ReadMoreToolProvider
import com.newoether.agora.tool.ToolProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SlowToolsTest {
    /** Each takes as many seconds as its arguments say. */
    private class Seconds(val clock: () -> Long) : ToolProvider {
        val begun = mutableListOf<Pair<String, Long>>()
        val ended = mutableListOf<String>()
        var stopped = 0
        override fun definitions(ctx: GenerationContext): List<ToolDefinition> = emptyList()
        override fun handles(name: String) = name != "read_more"
        override fun onlyReads(name: String, arguments: String, ctx: GenerationContext) = name != "file_write"
        override fun startsEarly(name: String) = name != "web_fetch"
        override suspend fun execute(name: String, arguments: String, ctx: GenerationContext): String {
            begun += name to clock()
            try {
                delay(Regex("\\d+").find(arguments)!!.value.toLong() * 1_000)
            } catch (cancelled: CancellationException) {
                stopped++
                throw cancelled
            }
            ended += name
            return "$name found it"
        }
    }

    private val identity = RunEffectIdentity("c", 1L, "r", 0, "effect")
    private val context = GenerationContext(conversationId = "c", webSearchEnabled = true)
    private val offered = setOf("mail", "calendar", "files", "web_fetch", "file_write", "read_more")
    private val slow = SlowTools()

    private fun call(name: String, seconds: Int, key: String = name) =
        StreamEvent.ToolCallRequest(id = "id_$key", name = name, arguments = """{"seconds":$seconds}""", streamKey = key)

    private suspend fun batch(tools: GenerationToolExecutor, calls: List<StreamEvent.ToolCallRequest>, early: EarlyReads? = null): AuthorizedToolBatchOutcome {
        val overlay = GenerationToolOverlay(tools, "provider")
        calls.forEach { overlay.upsert(it.streamKey, it.id, it.name, it.arguments, null) }
        return GenerationToolBatchEffectExecutor(tools).execute(
            AuthorizedToolBatchRequest(RunEffect.ExecuteToolBatch(identity), calls, context, "c", offered, early = early),
            overlay, ToolBatchProgressCallbacks(publish = {}, onPublishedAt = {}),
        )
    }

    private fun TestScope.tools(provider: ToolProvider, asking: (String) -> Boolean = { false }) =
        GenerationToolExecutor.forTest(listOf(ReadMoreToolProvider(LongResults(), slow), provider), slow, asking)

    private fun idIn(text: String) = Regex("id=(w\\w+)").find(text)!!.groupValues[1]

    private fun more(id: String) = StreamEvent.ToolCallRequest(id = "more_$id", name = "read_more", arguments = """{"id":"$id"}""", streamKey = "more_$id")

    @Test
    fun `one that hangs does not hold up the others, and can be waited for`() = runTest {
        val provider = Seconds { currentTime }
        val tools = tools(provider)
        val outcome = batch(tools, listOf(call("mail", 60), call("calendar", 2), call("files", 3)))
        assertEquals(18_000, currentTime)
        assertEquals(listOf("calendar found it", "files found it"), outcome.calls.drop(1).map { it.result })
        assertTrue("Still running" in outcome.calls[0].result)
        assertEquals(ToolExecutionStates.BACKGROUND_RUNNING, outcome.segments[0].toolState)

        val later = batch(tools, listOf(more(idIn(outcome.calls[0].result))))
        assertEquals("mail found it", later.calls.single().result)
        assertEquals(60_000, currentTime)
        assertEquals(0, provider.stopped)
    }

    @Test
    fun `a single one gets longer, and its end is said with the next result`() = runTest {
        val tools = tools(Seconds { currentTime })
        val first = batch(tools, listOf(call("files", 50))).calls.single()
        assertEquals(45_000, currentTime)
        val next = batch(tools, listOf(call("calendar", 10))).calls.single()
        assertTrue(next.result, next.result.startsWith("calendar found it\n\n[NOIR: files “50” is done: read_more, id=${idIn(first.result)}."))
        assertEquals("calendar found it", next.resultText)
        // Said once.
        assertEquals("mail found it", batch(tools, listOf(call("mail", 1))).calls.single().result)
    }

    @Test
    fun `what comes after the answer comes to the chat once, and stopping ends it`() = runTest {
        val provider = Seconds { currentTime }
        val tools = tools(provider)
        val told = mutableListOf<String>()
        tools.turnBegins("c")
        val id = idIn(batch(tools, listOf(call("files", 100))).calls.single().result)
        tools.turnEnds("c") { chat, text -> told += "$chat $text" }
        assertTrue(told.isEmpty())
        advanceTimeBy(100_000)
        assertEquals(listOf("c files “100” ($id)"), told)
        tools.turnBegins("c")
        assertEquals("files found it", batch(tools, listOf(more(id))).calls.single().result)

        batch(tools, listOf(call("mail", 100)))
        tools.turnEnds("c", tell = null)
        advanceTimeBy(200_000)
        assertEquals(1, provider.stopped)
        assertEquals(1, told.size)
    }

    @Test
    fun `a model that stays waits for all of them, and what takes too long is not lost`() = runTest {
        val tools = GenerationToolExecutor.forTest(listOf(ReadMoreToolProvider(LongResults(), slow, { true }), Seconds { currentTime }), slow, stays = { true })
        assertEquals(listOf("mail found it", "calendar found it"), batch(tools, listOf(call("mail", 200), call("calendar", 2))).calls.map { it.result })
        assertEquals(200_000, currentTime)
        val long = (context.toolTimeoutMs / 1_000).toInt() + 20
        val first = batch(tools, listOf(call("files", long))).calls.single().result
        assertTrue(first, "Do not end your answer" in first)
        assertEquals("files found it", batch(tools, listOf(more(idIn(first)))).calls.single().result)
    }

    @Test
    fun `other chats cannot open it, and a change never goes on in the background`() = runTest {
        val provider = Seconds { currentTime }
        val tools = tools(provider)
        val id = idIn(batch(tools, listOf(call("files", 70))).calls.single().result)
        assertNotNull(slow.find("c", id))
        assertNull(slow.find("other", id))
        assertEquals("file_write found it", batch(tools, listOf(call("file_write", 55))).calls.single().result.substringBefore("\n"))
    }

    @Test
    fun `an open question to the user is not a reason to go on`() = runTest {
        val tools = tools(Seconds { currentTime }, asking = { currentTime < 80_000 })
        assertEquals("web_fetch found it", batch(tools, listOf(call("web_fetch", 70))).calls.single().result)
    }

    @Test
    fun `lookups begin while the model still writes, up to the first change`() = runTest {
        val provider = Seconds { currentTime }
        val tools = tools(provider)
        val early = EarlyReads({ currentTime }) { name, arguments -> tools.early(name, arguments, context, offered) }
        suspend fun writes(call: StreamEvent.ToolCallRequest) {
            for (end in 1..call.arguments.length) early.hear(StreamEvent.ToolCallUpdate(call.streamKey, call.id, call.name, call.arguments.take(end)))
            delay(5_000)
        }
        val calls = listOf(call("calendar", 6), call("mail", 6), call("file_write", 1), call("files", 1))
        calls.forEach { writes(it) }
        assertEquals(listOf("calendar" to 0L, "mail" to 5_000L), provider.begun)
        val outcome = batch(tools, calls, early)
        assertEquals(listOf("calendar", "mail", "file_write", "files"), provider.begun.map { it.first })
        assertEquals(calls.map { "${it.name} found it" }, outcome.calls.map { it.result })
        assertEquals(22_000, currentTime)
    }

    @Test
    fun `an early one ends if the request fails, and is not taken for another call`() = runTest {
        val provider = Seconds { currentTime }
        val tools = tools(provider)
        val early = EarlyReads({ currentTime }) { name, arguments -> tools.early(name, arguments, context, offered) }
        early.hear(StreamEvent.ToolCallUpdate("k", "id", "mail", """{"seconds":9}"""))
        delay(1_000)
        assertNull(early.take(call("mail", 8, "k")))
        assertNull(early.take(call("mail", 9, "other")))
        early.end()
        delay(1)
        assertEquals(1, provider.stopped)
        // Nothing that may ask, nothing that is not offered, and an empty object can still grow.
        early.hear(StreamEvent.ToolCallUpdate("a", "a", "web_fetch", """{"seconds":9}"""))
        early.end()
        early.hear(StreamEvent.ToolCallUpdate("b", "b", "secret", """{"seconds":9}"""))
        early.end()
        early.hear(StreamEvent.ToolCallUpdate("c", "c", "mail", "{}"))
        delay(1)
        assertEquals(1, provider.begun.size)
        assertFalse(slow.list("c").isNotEmpty())
    }

    @Test
    fun `stopping the answer stops a lookup that runs`() = runTest {
        val provider = Seconds { currentTime }
        val job = launch { batch(tools(provider), listOf(call("mail", 30), call("files", 30))) }
        advanceTimeBy(1_000)
        job.cancel()
        advanceTimeBy(1_000)
        assertEquals(2, provider.stopped)
    }

    @Test
    fun `a fast model goes on soon and a slow one waits longer`() = runTest {
        suspend fun waits(round: Long): Long {
            val tools = tools(Seconds { currentTime })
            val early = EarlyReads({ currentTime }) { _, _ -> null }
            early.requestBegins()
            delay(round)
            early.hear(StreamEvent.TextChunk("Let me look."))
            val before = currentTime
            assertTrue("Still running" in batch(tools, listOf(call("mail", 200), call("calendar", 1)), early).calls[0].result)
            return currentTime - before
        }
        assertEquals(6_000, waits(1_000))
        assertEquals(31_000, waits(30_000))
        assertEquals(46_000, waits(600_000))
    }

    @Test
    fun `a lookup that is done no longer holds its whole output`() = runTest {
        val slow = SlowTools()
        val attempt = ToolAttempt(coroutineContext) { delay(1_000); com.newoether.agora.tool.ToolExecutionResult("x".repeat(500_000)) }
        val one = checkNotNull(slow.put("c", "a lookup", attempt) { it.copy(text = it.text.take(10)) })
        assertNotNull(one.attempt)
        advanceTimeBy(2_000)
        assertNull(one.attempt)
        assertEquals(10, one.result.await().text.length)
        slow.stop("c")
    }
}
