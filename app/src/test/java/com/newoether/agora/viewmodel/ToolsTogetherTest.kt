package com.newoether.agora.viewmodel

import com.newoether.agora.api.StreamEvent
import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.model.RunEffect
import com.newoether.agora.model.RunEffectIdentity
import com.newoether.agora.tool.ToolExecutionResult
import com.newoether.agora.tool.ToolProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ToolsTogetherTest {
    private class Slow(private val most: (Int) -> Unit = {}) : ToolProvider {
        val order = mutableListOf<String>()
        private var running = 0
        override fun definitions(ctx: GenerationContext): List<ToolDefinition> = emptyList()
        override fun handles(name: String) = true
        override fun onlyReads(name: String, arguments: String, ctx: GenerationContext) = name.startsWith("web_") || "find" in arguments
        override suspend fun execute(name: String, arguments: String, ctx: GenerationContext) = error("not used")
        override suspend fun executeOneShotResult(name: String, arguments: String, ctx: GenerationContext): ToolExecutionResult {
            order += "$name begins"
            most(++running)
            // The first one takes longest.
            delay(if ("\"1\"" in arguments) 1_000 else 500)
            running--
            order += "$name ends"
            if ("\"2\"" in arguments) error("no network")
            return ToolExecutionResult("$name $arguments")
        }
    }

    private val identity = RunEffectIdentity("c", 1L, "r", 0, "effect")

    private suspend fun run(provider: ToolProvider, names: List<String>): AuthorizedToolBatchOutcome {
        val tools = GenerationToolExecutor.forTest(listOf(provider))
        val overlay = GenerationToolOverlay(tools, "provider")
        val calls = names.mapIndexed { index, name ->
            val arguments = """{"q":"${index + 1}"}"""
            overlay.upsert("s$index", "id$index", name, arguments, null)
            StreamEvent.ToolCallRequest(id = "id$index", name = name, arguments = arguments, streamKey = "s$index")
        }
        return GenerationToolBatchEffectExecutor(tools).execute(
            AuthorizedToolBatchRequest(RunEffect.ExecuteToolBatch(identity), calls, GenerationContext(), "c", names.toSet()),
            overlay, ToolBatchProgressCallbacks(publish = {}, onPublishedAt = {}),
        )
    }

    @Test
    fun `pages and searches run together and keep their order`() = runTest {
        val outcome = run(Slow(), listOf("web_search", "web_fetch", "web_search"))
        assertEquals(1_000, currentTime)
        assertEquals(listOf("id0", "id1", "id2"), outcome.calls.map { it.toolCallId })
        assertEquals("web_search {\"q\":\"1\"}", outcome.calls[0].result)
        assertTrue(outcome.calls[1].result.contains("no network"))
        assertEquals(outcome.calls.map { it.result }, outcome.segments.map { it.toolResult })
    }

    @Test
    fun `tools that change something wait for each other`() = runTest {
        val provider = Slow()
        run(provider, listOf("web_search", "shell_exec", "file_write", "web_fetch"))
        assertEquals(
            listOf("web_search", "shell_exec", "file_write", "web_fetch").flatMap { listOf("$it begins", "$it ends") }, provider.order,
        )
        assertEquals(2_500, currentTime)
    }

    @Test
    fun `not more than six at once`() = runTest {
        var most = 0
        run(Slow { most = maxOf(most, it) }, List(9) { "web_fetch" })
        assertEquals(6, most)
    }

    @Test
    fun `a long result of a terminal is cut for the model and whole for the user`() = runTest {
        val text = (1..5_000).joinToString("\n") { "line $it of the build" }
        val provider = object : ToolProvider {
            override fun definitions(ctx: GenerationContext): List<ToolDefinition> = emptyList()
            override fun handles(name: String) = true
            override suspend fun execute(name: String, arguments: String, ctx: GenerationContext) = text
        }
        suspend fun result(name: String, offered: Set<String>, chat: String? = "c") = GenerationToolExecutor.forTest(listOf(provider)).execute(
            AuthorizedToolCall(identity, "id", name, "{}", GenerationContext(conversationId = chat), offered + name),
        ) {}.result
        val shell = result("shell_exec", setOf("read_more"))
        assertTrue(shell.text.length <= LONG_RESULT && "read_more" in shell.text && shell.text.endsWith("line 5000 of the build"))
        assertEquals(text, shell.displayText)
        assertTrue("read_more" !in result("mcp_call_tool", emptySet()).text)
        assertTrue("read_more" !in result("mcp_call_tool", setOf("read_more"), chat = null).text)
        // These come in parts by themselves.
        assertEquals(text, result("file_read", setOf("read_more")).text)
        val unknown = GenerationToolExecutor.forTest(listOf(provider)).execute(
            AuthorizedToolCall(identity, "id", "websearch", "{}", GenerationContext(), setOf("web_search")),
        ) {}.result
        assertTrue(unknown.isError && "Did you mean web_search?" in unknown.text)
    }
}
