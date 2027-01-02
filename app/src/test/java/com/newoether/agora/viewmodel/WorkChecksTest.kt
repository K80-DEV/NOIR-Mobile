package com.newoether.agora.viewmodel

import com.newoether.agora.api.GenerationError
import com.newoether.agora.api.LlmProvider
import com.newoether.agora.api.ProviderConfig
import com.newoether.agora.api.StreamEvent
import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.api.ToolFunction
import com.newoether.agora.api.ToolParameters
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.Participant
import com.newoether.agora.tool.ToolExecutionResult
import com.newoether.agora.util.Constants
import com.newoether.agora.viewmodel.work.SecondLook
import com.newoether.agora.viewmodel.work.WorkCall
import com.newoether.agora.viewmodel.work.WorkChecks
import com.newoether.agora.viewmodel.work.WorkOptions
import com.newoether.agora.viewmodel.work.WorkRule
import com.newoether.agora.viewmodel.work.WorkRules
import com.newoether.agora.viewmodel.work.WorkWatch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The checks on the work of an AI, and that they never make an answer appear twice. */
class WorkChecksTest {
    // the rules. The same file is in the NOIR server.

    private val vectors = Json.parseToJsonElement(checkNotNull(javaClass.getResource("/work_checks.json")).readText()).jsonObject
    private fun cases(name: String) = vectors.getValue(name).jsonArray
    private fun JsonElement?.text() = (this as? JsonPrimitive)?.contentOrNull
    private fun JsonElement.texts() = jsonArray.map { it.jsonPrimitive.content }
    private fun JsonElement.yes() = jsonPrimitive.booleanOrNull == true

    @Test
    fun `the same rules as on the server`() {
        for (case in cases("source")) assertEquals(case.toString(), case.jsonArray[1].text(), WorkRules.source(case.jsonArray[0].text()!!))
        for (case in cases("ran")) {
            val (command, code, text, want) = case.jsonArray
            val said = WorkRules.ran(command.text()!!, code.jsonPrimitive.intOrNull, text.text()!!)
                .map { JsonArray(listOf(JsonPrimitive(it.what), it.passed?.let(::JsonPrimitive) ?: JsonNull)) }
            assertEquals(case.toString(), want, JsonArray(said))
        }
        for (case in cases("written")) assertEquals(case.toString(), case.jsonArray[1].texts(), WorkRules.written(case.jsonArray[0].text()!!))
        for (case in cases("cut_off")) assertEquals(case.toString(), case.jsonArray[2].text(), WorkRules.cutOff(case.jsonArray[0].text()!!, case.jsonArray[1].text()!!))
        for (case in cases("errors")) assertEquals(case.jsonArray[1].texts(), WorkRules.errors(case.jsonArray[0].text()!!))
        for (case in cases("like")) assertEquals(case.toString(), case.jsonArray[2].yes(), WorkRules.like(case.jsonArray[0].text()!!, case.jsonArray[1].text()!!))
        for (case in cases("file_like")) assertEquals(case.toString(), case.jsonArray[2].yes(), WorkRules.fileLike(case.jsonArray[0].text()!!, case.jsonArray[1].text()!!))
        for (case in cases("strong")) assertEquals(case.toString(), case.jsonArray[1].yes(), WorkRules.strong(case.jsonArray[0].text()!!))
        for (case in cases("rules_ok")) assertEquals(case.toString(), case.jsonArray[1].yes(), WorkOptions.rules(case.jsonArray[0].toString()) != null)
        for (case in cases("only_new")) {
            val (before, text, want) = case.texts()
            assertEquals(case.toString(), want, WorkRules.onlyNew(text) { KeepGoing.saysAgain(before, it) })
        }
    }

    @Test
    fun `turns as on the server`() {
        for (case in cases("turns").map { it.jsonObject }) {
            val options = case["options"]?.let { Json.decodeFromJsonElement<WorkOptions>(it) } ?: WorkOptions()
            val checks = WorkChecks(options, case["model"].text() ?: "small", case["can_run"]?.yes() ?: true)
            fun call(step: JsonObject) = WorkCall(
                step["kind"].text()!!, step["path"].text().orEmpty(), step["old"].text().orEmpty(), step["new"].text().orEmpty(),
                step["command"].text().orEmpty(), step["place"].text().orEmpty(),
            )
            case.getValue("steps").jsonArray.map { it.jsonObject }.forEachIndexed { at, step ->
                val where = "${case["name"]}, step $at"
                val finish = step["finish"]
                val before = step["before"]
                if (finish != null) {
                    val note = checks.finish()
                    val rules = checks.takeEvents().map { it.first }
                    assertEquals(where, finish.texts(), rules)
                    assertEquals(where, rules.isNotEmpty() && !options.quiet, note != null)
                } else if (before != null) {
                    val said = checks.before(call(before.jsonObject))
                    assertEquals(where, listOfNotNull(step["refused"].text()), checks.takeEvents().map { it.first })
                    assertEquals(where, step["refused"].text() != null && !options.quiet, said != null)
                } else {
                    checks.round(listOf(step["kind"].text()!!))
                    val told = checks.after(call(step), step["ok"]?.yes() ?: true, step["code"]?.jsonPrimitive?.intOrNull, step["text"].text().orEmpty())
                    val want = step["tell"]?.texts().orEmpty()
                    assertEquals(where, want, checks.takeEvents().map { it.first })
                    assertEquals(where, want.size, told.size)
                }
            }
        }
    }

    // answers that were held

    private val asked = mutableListOf<List<ChatMessage>>()
    private val configs = mutableListOf<ProviderConfig>()
    private val answers = ArrayDeque<List<StreamEvent>>()
    private val offered = setOf("file_edit", "file_write", "file_read", "file_grep", "shell_exec", "shell_job_wait")
    private val tools = offered.map { ToolDefinition(function = ToolFunction(it, "", ToolParameters(properties = emptyMap()))) }
    private val broken = StreamEvent.Error(GenerationError.Api(code = "401", type = "auth", message = "no"))
    private val full = StreamEvent.Error(GenerationError.OutputTruncated("p", "length"))

    private val model = object : LlmProvider {
        override val name = "p"
        override val defaultBaseUrl = ""
        override suspend fun fetchModels(apiKey: String, baseUrl: String?) = emptyList<String>()
        override fun generateResponse(messages: List<ChatMessage>, config: ProviderConfig): Flow<StreamEvent> = flow {
            asked += messages
            configs += config
            (answers.removeFirstOrNull() ?: listOf(StreamEvent.TextChunk("Nothing planned"))).forEach { emit(it) }
        }
    }

    private fun says(text: String) = text.chunked(7).map { StreamEvent.TextChunk(it) } + StreamEvent.UsageUpdate(5)
    private fun calls(name: String, vararg arguments: Pair<String, String>) = listOf(
        StreamEvent.ToolCallRequest(id = "c${number++}", name = name, arguments = buildJsonObject { arguments.forEach { (key, value) -> put(key, value) } }.toString()),
    )
    private var number = 0
    private fun change(lines: Int = 1) = calls("file_write", "path" to "/srv/app/parser.py", "content" to (1..lines).joinToString("\n") { "a$it = ${number}" })
    private fun test() = calls("shell_exec", "command" to "pytest -q")
    private fun code(code: Int, output: String) = ToolExecutionResult(output, structuredContent = """{"type":"shell_exec","exit_code":$code,"output":"$output"}""")

    private class Turn(val text: String, val events: List<StreamEvent>)

    /** One whole turn: requests until no tool is called any more, as GenerationManager does it. */
    private suspend fun turn(
        vararg plan: List<StreamEvent>,
        options: WorkOptions = WorkOptions(review = SecondLook.OFF),
        goesOn: Boolean = true,
        unseen: Boolean = false,
        result: (StreamEvent.ToolCallRequest) -> ToolExecutionResult = { if (it.name == "shell_exec") code(0, "1 passed") else ToolExecutionResult("ok") },
    ): Turn {
        answers.clear(); answers += plan; asked.clear(); configs.clear()
        val work = WorkWatch(options, "small", offered, own = true) { unseen }
        val going = KeepGoing(model, {}, true, work) { goesOn }
        var path = listOf(ChatMessage(id = "u", text = "do it", participant = Participant.USER))
        val seen = StringBuilder()
        val all = mutableListOf<StreamEvent>()
        while (true) {
            val events = going.generateResponse(path, ProviderConfig(apiKey = "", modelId = "m", tools = tools)).toList()
            all += events
            events.forEach { if (it is StreamEvent.TextChunk) seen.append(it.text) }
            val calls = events.filterIsInstance<StreamEvent.ToolCallRequest>()
            if (calls.isEmpty()) return Turn(seen.toString(), all)
            work.round(calls)
            for (call in calls) {
                val refused = work.before(call)
                val said = refused?.let { ToolExecutionResult(it, isError = true) } ?: result(call)
                val notes = work.after(call, said)
                path = path + ChatMessage(id = Constants.RESULT_MSG_PREFIX + call.id, text = said.text + notes.joinToString(""), participant = Participant.USER)
            }
        }
    }

    private val answer = "I fixed the parser so that it keeps empty lines.\n\nThe cause was a strip() in read_lines, which also took the last line away. I removed it there."

    @Test
    fun `an answer is there once after a check`() = runTest {
        val reworded = answer.replace("I fixed the parser so", "I have fixed the parser, so").replace("I removed it there", "I have removed it there")
        for (again in listOf(answer, reworded, "[done]", "Done.", "", "Here is the summary:\n\n$answer", answer.substringAfter("\n\n"))) {
            val turn = turn(change(), says(answer), test(), says(again))
            assertEquals(again, answer, turn.text)
            assertTrue(turn.events.none { it is StreamEvent.Error })
            assertTrue(asked[2].last().text.contains("Nothing has checked your last change"))
            assertEquals(4, asked.size)
        }
    }

    @Test
    fun `an answer is there once without any further step, and also if going on is turned off`() = runTest {
        for (on in listOf(true, false)) for (again in listOf(answer, "[done]", "")) {
            assertEquals(answer, turn(change(), says(answer), says(again), goesOn = on).text)
            assertEquals(3, asked.size)
        }
    }

    @Test
    fun `what is new after a check is kept`() = runTest {
        val new = "There is no test for this project, so I only compiled the file."
        for (again in listOf(new, "$answer\n\n$new", "$new\n\n$answer")) assertEquals("$answer\n\n$new", turn(change(), says(answer), test(), says(again)).text)
    }

    @Test
    fun `several rounds of checks say it once`() = runTest {
        assertEquals(answer, turn(change(), says(answer), says(answer) + test(), says(answer) + change(), says(answer), test(), says(answer)).text)
        val never = List(40) { if (it % 2 == 0) change() else says(answer) }
        assertEquals(answer, turn(*never.toTypedArray()).text)
        assertTrue(asked.size <= 8)
    }

    @Test
    fun `a check that fails takes nothing away`() = runTest {
        for (plan in listOf(listOf(change(), says(answer), listOf(broken)), listOf(change(), says(answer), test(), listOf(broken)))) {
            val turn = turn(*plan.toTypedArray())
            assertEquals(answer, turn.text)
            assertTrue(turn.events.none { it is StreamEvent.Error })
        }
        // Without an answer, a failure is a failure.
        assertEquals(broken, turn(change(), listOf(broken)).events.last())
    }

    @Test
    fun `an answer that reaches the limit while it is held`() = runTest {
        assertEquals(answer, turn(change(), says(answer), test(), says(answer.take(70)) + full, says(answer.drop(70))).text)
    }

    @Test
    fun `a request that is tried again shows the answer once`() = runTest {
        val again = StreamEvent.Retrying(1, 3, resetCurrentAttempt = true)
        val events = turn(change(), says(answer), says("The") + again + says("[done]")).events
        val seen = StringBuilder()
        events.forEach { if (it is StreamEvent.TextChunk) seen.append(it.text) else if (it is StreamEvent.Retrying) seen.clear() }
        assertEquals(answer, seen.toString())
    }

    @Test
    fun `without a reason nothing is different`() = runTest {
        assertEquals("Hi!", turn(says("Hi!")).text)
        assertEquals(1, asked.size)
        assertEquals(answer, turn(change(), test(), says(answer)).text)
        assertEquals(3, asked.size)
        assertEquals(answer, turn(change(), says(answer), options = WorkOptions(quiet = true)).text)
        assertEquals(2, asked.size)
    }

    // the second look

    private val fault = """{"verdict": "needs-fix", "findings": [{"severity": "blocking", "file": "parser.py", "line": 1, "problem": "The name a1 is wrong."}, {"severity": "minor", "problem": "I would do it differently."}]}"""

    @Test
    fun `the second look`() = runTest {
        val look = WorkOptions(review = SecondLook.OWN)
        val turn = turn(change(9), test(), says(answer), says("```json\n$fault\n```"), change(9), test(), says(answer), says("""{"verdict": "pass", "findings": []}"""), options = look)
        assertEquals(answer, turn.text)
        assertNull(configs[3].tools)
        assertTrue(asked[3].single().text.let { "do it" in it && "+a1 = " in it && answer in it })
        val note = asked[4].last().text
        assertTrue(note, "1. parser.py:1: The name a1 is wrong." in note && "differently" !in note)
        assertEquals(8, asked.size)
        // After the fix it goes back to who found it, with what was found.
        assertTrue("# What you found the last time" !in asked[3].single().text)
        assertTrue(asked[7].single().text.let { "# What you found the last time" in it && "The name a1 is wrong." in it })
        // What it cost is counted.
        assertTrue(turn.events.filterIsInstance<StreamEvent.UsageUpdate>().any { it.tokenCount == 10 })
    }

    @Test
    fun `no second look in a chat where it is off`() = runTest {
        assertEquals(answer, turn(change(9), test(), says(answer), options = WorkOptions(), unseen = true).text)
        assertEquals(3, asked.size)
        // The switch is only there where a second look would come.
        assertTrue(WorkOptions().looksAt("http://192.168.1.2/v1") && !WorkOptions().looksAt("https://api.example.com/v1"))
        assertTrue(WorkOptions(review = SecondLook.ALWAYS).looksAt(null) && !WorkOptions(review = SecondLook.OFF).looksAt("http://localhost"))
    }

    @Test
    fun `the second look ends even if it is never content`() = runTest {
        val rounds = (1..4).flatMap { listOf(change(9), test(), says(answer), says(fault)) }
        assertEquals(answer, turn(*rounds.toTypedArray(), options = WorkOptions()).text)
        assertEquals(3, configs.count { it.systemPrompt == WorkWatch.PROMPT })
        assertTrue(asked.any { "Nobody looks at it again" in it.last().text })
    }

    @Test
    fun `a second look that fails or says nothing takes nothing away`() = runTest {
        for (said in listOf(listOf(broken), says("Looks good to me"), says("""{"verdict": "pass"}"""), says(""))) {
            val turn = turn(change(9), test(), says(answer), said, options = WorkOptions())
            assertEquals(answer, turn.text)
            assertTrue(turn.events.none { it is StreamEvent.Error })
            assertEquals(4, asked.size)
        }
    }

    // the tools of the app

    @Test
    fun `a command in the background counts when its end is seen`() {
        val work = WorkWatch(WorkOptions(), "small", offered, own = false)
        val running = ToolExecutionResult("", structuredContent = """{"job_id":"j1","state":"running","background":true}""")
        val done = ToolExecutionResult("", structuredContent = """{"job_id":"j1","result":{"state":"exited","exit_code":0,"output":"2 passed"}}""")
        work.after(change().single(), ToolExecutionResult("ok"))
        work.after(test().single(), running)
        work.after(calls("shell_job_wait", "job_id" to "j1").single(), done)
        assertNull(work.finish())
        // What was changed while it ran was not checked by it.
        work.after(test().single(), running)
        work.after(change().single(), ToolExecutionResult("ok"))
        work.after(calls("shell_job_wait", "job_id" to "j1").single(), done)
        assertTrue(work.finish()!!.contains("Nothing has checked"))
    }

    @Test
    fun `what did not run changed nothing`() {
        val rules = WorkOptions(rules = listOf(WorkRule(command = "sed *", refuse = "No.")))
        val work = WorkWatch(rules, "small", offered, own = false)
        val call = calls("shell_exec", "command" to "sed -i s/a/b/ x.py").single()
        assertTrue(work.before(call)!!.contains("A rule of the user"))
        assertEquals(emptyList<String>(), work.after(call, ToolExecutionResult("no", isError = true)))
        work.after(change().single(), ToolExecutionResult("""{"error":"not found"}""", isError = true))
        assertNull(work.finish())
    }

    @Test
    fun `it is there only for turns that can change files`() {
        val config = ProviderConfig(apiKey = "", modelId = "m", baseUrl = "http://192.168.1.2:8080/v1")
        assertNull(WorkWatch.start(config, "m", setOf("web_search", "memory_read"), "c"))
        assertFalse(WorkWatch.start(config, "m", setOf("file_edit"), "c") == null)
    }

    @Test
    fun `an error in the middle of a long output stays visible`() {
        val text = "x".repeat(20_000) + "\nsrc/a.c:3: error: no such thing\n" + "y".repeat(20_000)
        assertTrue("error: no such thing" in fitResult(text, errors = true) { "r1" })
        assertFalse("error: no such thing" in fitResult(text) { "r1" })
    }

    @Test
    fun `parts of the harness are on and can be turned off one by one`() {
        val before = WorkWatch.options
        try {
            WorkWatch.options = WorkOptions()
            assertTrue(com.newoether.agora.viewmodel.work.HarnessPart.entries.all { it.isOn })
            fun third() = RepeatedCalls().run { repeat(2) { note("web_search", "{}", "same") }; note("web_search", "{}", "same") }
            assertNotNull(third())
            WorkWatch.options = WorkOptions(off = setOf("repeated")).inUse(developer = false)
            assertNotNull(third())
            WorkWatch.options = WorkOptions(off = setOf("repeated")).inUse(developer = true)
            assertEquals(true to false, WorkOptions(off = setOf("speak")).inUse(true).let { it.on to !it.quiet })
            assertEquals(false, WorkOptions(off = setOf("checks")).inUse(true).on)
            assertEquals(WorkOptions(), WorkOptions(on = false, quiet = true, off = setOf("checks", "speak")).inUse(false))
            assertNull(third())
            assertEquals(listOf("repeated"), com.newoether.agora.viewmodel.work.HarnessPart.entries.filter { !it.isOn }.map { it.id })
        } finally {
            WorkWatch.options = before
        }
    }
}
