package com.newoether.agora.viewmodel

import com.newoether.agora.tool.ReadMoreToolProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolResultTextTest {
    private val long = (1..5_000).joinToString("\n") { "line $it of the build" }

    @Test
    fun `a long result keeps its beginning and end and the rest can be read`() = runTest {
        val results = LongResults()
        val short = fitResult(long) { results.keep("chat", it) }
        assertTrue(short.length in 20_000..LONG_RESULT)
        assertTrue(short.startsWith("line 1 of") && short.endsWith("line 5000 of the build"))
        val id = Regex("id=(\\w+)").find(short)!!.groupValues[1]
        val offset = Regex("offset=(\\d+)").find(short)!!.groupValues[1].toInt()
        val provider = ReadMoreToolProvider(results)
        val ctx = GenerationContext(conversationId = "chat", shellEnabled = true)
        assertEquals(listOf("read_more"), provider.definitions(ctx).map { it.function.name })
        // Page after page gives the whole text again.
        val whole = StringBuilder(long.substring(0, offset))
        var next: Int? = offset
        while (next != null) {
            val page = provider.execute("read_more", """{"id":"$id","offset":$next}""", ctx)
            next = Regex("offset=(\\d+)]$").find(page)?.groupValues?.get(1)?.toInt()
            whole.append(page.substringBeforeLast("\n\n["))
        }
        assertEquals(long, whole.toString())
        assertTrue(provider.execute("read_more", """{"id":"$id","find":"LINE 2500 "}""", ctx).contains("line 2500 of"))
        assertTrue(provider.execute("read_more", """{"id":"$id"}""", ctx.copy(conversationId = "other")).startsWith("Error"))
        assertTrue(provider.definitions(GenerationContext(shellEnabled = true)).isEmpty())
        assertTrue(provider.definitions(GenerationContext(conversationId = "chat", webSearchEnabled = false, accessPastConversations = false)).isEmpty())
    }

    @Test
    fun `short results stay as they are and one long line is cut too`() {
        assertEquals("a\nb", fitResult("a\nb") { error("not kept") })
        val line = fitResult("😀".repeat(20_000)) { null }
        assertTrue(line.length < LONG_RESULT && "smaller part" in line)
        assertFalse(line.contains("read_more"))
        assertEquals(line, String(line.toByteArray()))
    }

    @Test
    fun `only the newest results are kept`() {
        val results = LongResults(most = 2)
        val ids = (1..3).map { results.keep("c", "text $it") }
        assertNull(results.open("c", ids[0]))
        assertEquals("text 3", results.open("c", ids[2]))
        val large = LongResults(characters = 10)
        val first = large.keep("c", "0123456789")
        val second = large.keep("c", "0123456789ab")
        assertNull(large.open("c", first))
        assertEquals(12, large.open("c", second)!!.length)
    }

    @Test
    fun `terminal output loses colors progress and repeated lines`() {
        assertEquals("ok\ndone", tidyTerminal("\u001B[32mok\u001B[0m\r\n10%\r50%\rdone"))
        assertEquals("a\nwait\n[the same line 4 more times]\nb", tidyTerminal("a\n" + "wait\n".repeat(5) + "b"))
        assertEquals("x\nx\nx\n\n\n\n\n\ny", tidyTerminal("x\nx\nx\n\n\n\n\n\ny"))
        assertEquals("title", tidyTerminal("\u001B]0;window\u0007title"))
    }

    @Test
    fun `similar names are suggested`() {
        val offered = listOf("web_search", "web_fetch", "shell_exec", "file_read", "memory_read")
        assertEquals("web_search", similarTools("websearch", offered).first())
        assertEquals("shell_exec", similarTools("shell_execute", offered).first())
        assertTrue("file_read" in similarTools("read_file", offered))
        assertTrue(similarTools("zzz", offered).isEmpty())
        assertTrue(similarTools("", offered).isEmpty())
    }
}
