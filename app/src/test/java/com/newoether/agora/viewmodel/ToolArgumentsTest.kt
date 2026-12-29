package com.newoether.agora.viewmodel

import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.api.ToolFunction
import com.newoether.agora.api.ToolParameters
import com.newoether.agora.api.ToolProperty
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolArgumentsTest {
    private fun json(text: String) = Json.parseToJsonElement(text) as JsonObject

    private val tool = ToolDefinition(function = ToolFunction("file_read", "", ToolParameters(
        properties = mapOf(
            "path" to ToolProperty("string", ""), "maxChars" to ToolProperty("integer", ""), "all" to ToolProperty("boolean", ""),
            "names" to ToolProperty("array", "", items = ToolProperty("string", "")),
        ),
        required = listOf("path"),
    )))

    @Test
    fun `nearly right JSON is read`() {
        assertEquals(json("""{"a":[1,2]}"""), readArguments("""{"a":[1,2,],}"""))
        assertEquals(json("""{"a":"x,}"}"""), readArguments("""{"a":"x,}",}"""))
        assertEquals(json("""{"a":1}"""), readArguments("```json\n{\"a\":1}\n```"))
        assertEquals(json("""{"a":1}"""), readArguments(""""{\"a\":1}""""))
        assertEquals(json("""{"a":"one\ntwo\tthree"}"""), readArguments("{\n\"a\":\"one\ntwo\tthree\"}"))
        assertEquals(json("{}"), readArguments("  "))
    }

    @Test
    fun `half a call is not guessed`() {
        listOf("""{"a":"rm -rf /ho""", """{"a":1""", "[1]", "hello", "3").forEach { assertNull(it, readArguments(it)) }
    }

    @Test
    fun `names and types are put right`() {
        assertEquals(json("""{"path":"a.txt","maxChars":50,"all":true,"names":["x"]}"""),
            fitArguments(json("""{"file_path":"a.txt","max_chars":"50","all":"True","names":"x"}"""), tool))
        assertEquals(json("""{"path":"12","names":["x","y"]}"""), fitArguments(json("""{"path":12,"names":"[\"x\",\"y\"]"}"""), tool))
        val right = json("""{"path":"a","other":1}""")
        assertSame(right, fitArguments(right, tool))
        // Two that could be meant: nothing is chosen.
        val unclear = json("""{"file":"a","filename":"b"}""")
        assertSame(unclear, fitArguments(unclear, tool))
        assertEquals(json("""{"path":"a","maxChars":"many"}"""), fitArguments(json("""{"path":"a","maxChars":"many"}"""), tool))
    }

    @Test
    fun `what is missing is named`() {
        assertNull(missingArguments(json("""{"path":"a"}"""), tool))
        assertEquals("Missing: path. file_read takes: path (string), maxChars (integer, optional), all (boolean, optional), names (array, optional).",
            missingArguments(json("""{"all":true}"""), tool))
        val outside = ToolDefinition(function = ToolFunction("x", "", ToolParameters(properties = emptyMap(),
            schema = json("""{"type":"object","properties":{"id":{"type":"integer"}},"required":["id"]}"""))))
        assertEquals(json("""{"id":4}"""), fitArguments(json("""{"ID":"4"}"""), outside))
        assertTrue("Missing: id" in missingArguments(json("{}"), outside)!!)
    }

    @Test
    fun `running in a circle is noticed, waiting is not`() {
        val calls = RepeatedCalls()
        assertNull(calls.note("file_read", "{}", "no"))
        assertNull(calls.note("file_read", "{}", "no"))
        assertTrue("3 times" in calls.note("file_read", "{}", "no")!!)
        assertNull(calls.note("file_read", "{}", "yes"))
        repeat(5) { assertNull(calls.note("shell_job_get", "{}", "running")) }
    }
}
