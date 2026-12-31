package com.newoether.agora.viewmodel

import com.newoether.agora.data.ShellDeviceConfig
import com.newoether.agora.tool.ShellToolDefinitions
import com.newoether.agora.tool.ToolExecutionResult
import com.newoether.agora.tool.ToolProvider
import com.newoether.agora.tool.shellServerNames
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallServersTest {
    private val context = GenerationContext(
        conversationId = "chat", shellEnabled = true, sandboxEnabled = true,
        shellDevices = listOf(ShellDeviceConfig(name = "Host01_Main"), ShellDeviceConfig(name = "Host02_Main")),
    )

    /** Stands in for the terminal: refuses a call without a known server, as the real one does. */
    private val ran = mutableListOf<String>()
    private val shell = object : ToolProvider {
        override fun definitions(ctx: GenerationContext) = ShellToolDefinitions.build(ctx)
        override fun handles(name: String) = name.startsWith("shell_") || name.startsWith("file_")
        override fun onlyReads(name: String, arguments: String, ctx: GenerationContext) = name == "file_read"
        override suspend fun execute(name: String, arguments: String, ctx: GenerationContext): String {
            val server = Json.parseToJsonElement(arguments).jsonObject["server"].toString().trim('"')
            if (server !in shellServerNames(ctx)) return """{"error":"Multiple servers available."}"""
            ran += "$name $arguments"
            return """{"ok":true}"""
        }
    }
    private val executor = GenerationToolExecutor.forTest(listOf(shell))

    private fun call(name: String, arguments: String, chat: String? = "chat"): ToolExecutionResult = runBlocking {
        executor.execute(
            AuthorizedToolCall(IDENTITY, "id", name, arguments, context.copy(conversationId = chat), setOf(name)), onEvent = {},
        ).result
    }

    private fun asked(result: ToolExecutionResult): String {
        assertEquals(CallServers.ASKS_SERVER, result.structuredContent)
        assertEquals(false, result.isError)
        assertEquals(com.newoether.agora.model.ToolExecutionStates.EMPTY, finalToolState(result, "file_write"))
        return result.text
    }

    @Test fun aForgottenServerIsAskedForAndCostsOnlyItsName() {
        val question = asked(call("file_write", """{"path":"/a","content":"long text"}"""))
        assertTrue(question, question.startsWith("Which server is this for? Nothing has run yet. Servers: Local Sandbox, Host01_Main, Host02_Main."))
        assertTrue(question, "again with only: server." in question)
        assertTrue(ran.isEmpty())
        call("file_write", """{"server":"Host01_Main"}""")
        val sent = Json.parseToJsonElement(ran.single().removePrefix("file_write ")).jsonObject
        assertEquals(Json.parseToJsonElement("""{"path":"/a","content":"long text","server":"Host01_Main"}"""), sent)
        // It is used up: nothing is written a second time.
        val again = call("file_write", """{"server":"Host02_Main"}""")
        assertTrue(ran.last(), "content" !in ran.last())
        assertTrue(again.text, ran.size == 2)
    }

    @Test fun keptCallsAreNeverMixedUp() {
        call("file_write", """{"path":"/a","content":"A"}""")
        assertTrue("only: server, path." in asked(call("file_write", """{"path":"/b","content":"B"}""")))
        fun written() = ran.filter { "content" in it }
        call("file_write", """{"server":"Host01_Main"}""")
        call("file_write", """{"server":"Host01_Main","path":"/c"}""")
        assertTrue(ran.toString(), written().isEmpty())
        call("file_write", """{"server":"Host01_Main","path":"/b"}""")
        assertTrue(written().single(), "\"content\":\"B\"" in written().single() && "\"/b\"" in written().single())
        call("file_write", """{"server":"Host01_Main","path":"/a"}""")
        assertTrue("\"content\":\"A\"" in written().last())
        // Another chat knows nothing of it.
        call("file_write", """{"path":"/d","content":"D"}""")
        call("file_write", """{"server":"Host01_Main"}""", chat = "other")
        assertEquals(2, written().size)
    }

    @Test fun noServerIsEverChosenForTheModel() {
        call("file_read", """{"path":"/a","server":"Host01_Main"}""")
        call("shell_exec", """{"server":"Host01_Main","description":"d","command":"ls","timeout_ms":1000}""")
        val before = ran.size
        // Not even the only one that was used so far, and not for the same file.
        asked(call("file_read", """{"path":"/a"}"""))
        asked(call("file_write", """{"path":"/a","content":"new"}"""))
        asked(call("shell_exec", """{"description":"d","command":"reboot","timeout_ms":1000}"""))
        val half = asked(call("shell_exec", """{"server":"Host01","description":"d","command":"reboot","timeout_ms":1000}"""))
        assertTrue(half, half.startsWith("No server is called \"Host01\". Which one is meant?"))
        assertEquals(before, ran.size)
        assertNull(runBlocking { executor.early("file_read", """{"path":"/a"}""", context, setOf("file_read")) })
    }

    @Test fun onlyCapitalsAndSignsMayDiffer() {
        val names = shellServerNames(context)
        assertEquals("Host01_Main", serverNamed("host01 main", names))
        assertEquals("Local Sandbox", serverNamed("local_sandbox", names))
        for (unclear in listOf("host01", "main", "sandbox", "Host03_Main", "", "_")) assertNull(unclear, serverNamed(unclear, names))
        assertNull(serverNamed("a b", listOf("a-b", "a_b")))
        call("file_read", """{"path":"/a","server":"host02 main"}""")
        assertTrue(ran.single(), "Host02_Main" in ran.single())
    }

    @Test fun theServerIsAskedForFirst() {
        val tools = ShellToolDefinitions.build(context) + ShellToolDefinitions.buildMinimal(context)
        val asking = tools.filter { "server" in it.function.parameters.required }
        assertTrue(asking.any { it.function.name == "file_write" })
        for (tool in asking) {
            assertEquals("server", tool.function.parameters.properties.keys.first())
            assertEquals("server", tool.function.parameters.required.first())
            assertEquals(tool.function.parameters.required.distinct(), tool.function.parameters.required)
        }
    }

    private companion object {
        val IDENTITY = com.newoether.agora.model.RunEffectIdentity("chat", 1L, "run", 0, "tools")
    }
}
