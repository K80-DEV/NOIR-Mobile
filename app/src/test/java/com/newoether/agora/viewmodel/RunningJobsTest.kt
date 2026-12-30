package com.newoether.agora.viewmodel

import com.newoether.agora.api.StreamEvent
import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.model.MessageSource
import com.newoether.agora.model.RunEffect
import com.newoether.agora.model.RunEffectIdentity
import com.newoether.agora.tool.ToolExecutionResult
import com.newoether.agora.tool.ToolProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RunningJobsTest {
    private val context = GenerationContext(conversationId = "c", shellEnabled = true)
    private var held = 0
    private var ended = 0
    private val told = mutableListOf<String>()

    private fun TestScope.jobs() = RunningJobs(backgroundScope, hold = { held++; { ended++ } })

    /** Commands that end at these times. */
    private class Shell(val clock: () -> Long, val ends: Map<String, Long>) : ToolProvider {
        var waits = 0
        override fun definitions(ctx: GenerationContext): List<ToolDefinition> = emptyList()
        override fun handles(name: String) = name.startsWith("shell_")
        override suspend fun execute(name: String, arguments: String, ctx: GenerationContext): String = error("not used")
        override suspend fun executeOneShotResult(name: String, arguments: String, ctx: GenerationContext): ToolExecutionResult {
            val id = ends.keys.first { it in arguments }
            if (name == "shell_exec") return ToolExecutionResult("text", structuredContent = """{"command":"build $id","server":"Local Sandbox","job_id":"$id","background":true,"state":"running"}""")
            waits++
            val left = ends.getValue(id) - clock()
            delay(left.coerceIn(0, 60_000))
            val state = if (clock() >= ends.getValue(id)) "succeeded" else "running"
            return ToolExecutionResult("text", structuredContent = """{"job_id":"$id","result":{"job_id":"$id","state":"$state"}}""")
        }
    }

    private suspend fun run(tools: GenerationToolExecutor, name: String, id: String) {
        val call = StreamEvent.ToolCallRequest(id = "x$id", name = name, arguments = """{"job_id":"$id"}""", streamKey = "x$id")
        val overlay = GenerationToolOverlay(tools, "provider").also { it.upsert(call.streamKey, call.id, call.name, call.arguments, null) }
        GenerationToolBatchEffectExecutor(tools).execute(
            AuthorizedToolBatchRequest(RunEffect.ExecuteToolBatch(RunEffectIdentity("c", 1L, "r", 0, "effect")), listOf(call), context, "c", setOf("shell_exec", "shell_job_wait")),
            overlay, ToolBatchProgressCallbacks(publish = {}, onPublishedAt = {}),
        )
    }

    @Test
    fun `a command that ends after the answer wakes the model, once, and the app stays awake until then`() = runTest {
        val shell = Shell({ currentTime }, mapOf("j1" to 600_000L))
        val tools = GenerationToolExecutor.forTest(listOf(shell), jobs = jobs())
        run(tools, "shell_exec", "j1")
        tools.turnEnds("c") { chat, text -> told += "$chat $text" }
        advanceTimeBy(599_000)
        assertTrue(told.isEmpty())
        assertEquals(1 to 0, held to ended)
        assertTrue("c" in RunningJobs.runs.value)
        advanceTimeBy(5_000)
        assertEquals(listOf("c build j1 (job j1)"), told)
        assertTrue("c" !in RunningJobs.runs.value)
        // The next answer begins while the app is still held.
        assertEquals(0, ended)
        tools.turnBegins("c")
        tools.turnEnds("c") { _, text -> told += text }
        advanceTimeBy(20_000)
        assertEquals(1, told.size)
        assertEquals(1 to 1, held to ended)
    }

    @Test
    fun `what the model has waited for itself, or the user has stopped, says nothing`() = runTest {
        val tools = GenerationToolExecutor.forTest(listOf(Shell({ currentTime }, mapOf("j1" to 5_000L, "j2" to 100_000L))), jobs = jobs())
        run(tools, "shell_exec", "j1")
        run(tools, "shell_job_wait", "j1")
        tools.turnEnds("c") { _, text -> told += text }
        assertEquals(0, held)
        tools.turnBegins("c")
        run(tools, "shell_exec", "j2")
        tools.turnEnds("c", tell = null)
        advanceTimeBy(200_000)
        assertTrue(told.isEmpty())
    }

    @Test
    fun `of several the first to end speaks, and the rest is waited for after the next answer`() = runTest {
        val tools = GenerationToolExecutor.forTest(listOf(Shell({ currentTime }, mapOf("j1" to 500_000L, "j2" to 90_000L))), jobs = jobs())
        run(tools, "shell_exec", "j1"); run(tools, "shell_exec", "j2")
        tools.turnEnds("c") { _, text -> told += text }
        advanceTimeBy(200_000)
        assertEquals(listOf("build j2 (job j2)"), told)
        tools.turnBegins("c")
        advanceTimeBy(400_000)
        assertEquals(1, told.size)
        tools.turnEnds("c") { _, text -> told += text }
        advanceTimeBy(5_000)
        assertEquals("build j1 (job j1)", told.last())
    }

    @Test
    fun `one that cannot be asked is tried again, and one that never ends is given up`() = runTest {
        val jobs = jobs()
        jobs.note("c", """{"job_id":"j","command":"serve","state":"running"}""", context)
        var asked = 0
        jobs.ends("c", "r", { told += it }) { asked++; if (asked < 3) error("offline") else { delay(60_000); """{"job_id":"j","state":"running"}""" } }
        advanceTimeBy(7_300_000)
        runCurrent()
        assertTrue(asked > 50)
        assertTrue(told.isEmpty())
        assertEquals(1, ended)
    }

    @Test
    fun `the model is told how to read it`() {
        val source = MessageSource(MessageSource.Kind.BACKGROUND)
        assertTrue("shell_job_get" in automaticMessageApiText(source, "gradle test (job 12-ab)"))
        assertTrue("read_more" in automaticMessageApiText(source, "Web page “x” (w12345)"))
    }
}
