package com.newoether.agora.automation

import com.newoether.agora.data.local.ChatEntity
import com.newoether.agora.data.local.LoopEntity
import com.newoether.agora.data.local.MessageEntity
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.data.repository.TaskRepository
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.MessageStatus
import com.newoether.agora.model.Participant
import com.newoether.agora.tool.LongTaskToolProvider
import com.newoether.agora.viewmodel.GenerationContext
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class LongTasksTest {
    @get:Rule val folder = TemporaryFolder()

    private val hour = 3_600_000L
    private var now = 1_000_000L
    private val stored = MutableStateFlow<LoopEntity?>(null)
    private val taskRepository = mockk<TaskRepository>()
    private val conversations = mockk<ConversationRepository>()
    private val engine = mockk<TaskExecutionEngine>()
    private val told = mutableListOf<Pair<LongTask, Boolean>>()
    private val sent = mutableListOf<String>()

    /** What the AI does in the next step. */
    private var step: suspend () -> TaskExecutionEngine.Result = { answer() }
    private var toolRows = true

    private lateinit var tasks: LongTasks
    private lateinit var loops: LoopManager
    private lateinit var tool: LongTaskToolProvider
    private val chat = GenerationContext(conversationId = "chat", automationToolsEnabled = true)

    @Before
    fun setUp() {
        every { taskRepository.getLoop(any()) } returns stored
        coEvery { taskRepository.upsertLoop(any()) } coAnswers { stored.value = firstArg() }
        coEvery { conversations.recoverConversationRuntime(any(), any()) } returns 0
        coEvery { conversations.getConversation(any()) } answers { ChatEntity(id = firstArg(), title = "Chat", modelId = "m") }
        coEvery { conversations.getMessage(any()) } answers { message(firstArg()) }
        coEvery { conversations.getMessagesForRuns(any()) } answers { listOfNotNull(message("answer"), message("tool_1").takeIf { toolRows }) }
        coEvery { engine.runOnceWithAutomationGuardsHeld(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            sent += secondArg<String>()
            step()
        }
        open()
    }

    private fun open() {
        tasks = LongTasks(folder.root.resolve("long.json"), { now }) { task, done -> told += task to done }
        loops = LoopManager(taskRepository, conversations, engine, clock = { now }, longTasks = tasks)
        tool = LongTaskToolProvider(tasks, loops)
    }

    private fun answer() = TaskExecutionEngine.Result.Success("answer", "ok")

    private fun message(id: String) = MessageEntity(
        id = id, conversationId = "chat", text = "", participant = Participant.MODEL, timestamp = 0, runId = "run",
        status = if (id == "stopped") MessageStatus.STOPPED else MessageStatus.SUCCESS,
    )

    private suspend fun run(): LoopEntity {
        now = maxOf(now, checkNotNull(stored.value).nextFireAt)
        loops.executeByConversationId("chat")
        return checkNotNull(stored.value)
    }

    /** Runs a step and returns the pause after it. */
    private suspend fun pause(): Long = run().nextFireAt - now

    private suspend fun say(json: String, context: GenerationContext = chat) = tool.execute("long_task", json, context)

    @Test
    fun `it goes on step after step until the AI says that it is done`() = runTest {
        assertEquals(LoopManager.LongStart.STARTED, loops.startLong("chat", " Sort the photos ", 50, 24))
        assertTrue(tasks.holdsUpdates)
        step = { say("""{"status":"working","notes":"half is sorted"}"""); answer() }
        val first = run()
        assertTrue(first.active)
        assertEquals(now + LongTasks.GAP_MS, first.nextFireAt)
        assertEquals("[Long task \u00b7 step 1]\n\nSort the photos", sent.last())
        step = { say("""{"status":"done","notes":"All 200 photos are sorted."}"""); answer() }
        val last = run()
        assertTrue(sent.last().endsWith("step 2]\n\nGo on."))
        assertFalse(last.active)
        assertNull(tasks.of("chat"))
        assertFalse(tasks.holdsUpdates)
        assertEquals("All 200 photos are sorted." to true, told.single().let { it.first.why to it.second })
    }

    @Test
    fun `every step brings the goal and the notes, but the chat does not keep them`() = runTest {
        loops.startLong("chat", "Sort the photos", 50, 24, notes = "start with 2019")
        fun path(text: String) = listOf(ChatMessage(id = "u", text = text, participant = Participant.USER))
        var seen = ""
        var other = ""
        step = {
            say("""{"status":"working","notes":"changed"}""")
            seen = tasks.addTo("chat", path(sent.last())).single().text
            other = tasks.addTo("other", path(sent.last())).single().text
            answer()
        }
        run()
        assertTrue(seen.startsWith(sent.last()))
        assertTrue(seen, "step 1 of at most 50" in seen && "24 hours left" in seen && "Sort the photos" in seen)
        // The same text for the whole step, so the provider can use its cache.
        assertTrue("start with 2019" in seen && "changed" !in seen)
        assertEquals(sent.last(), other)
        assertEquals("Hi", tasks.addTo("chat", path("Hi")).single().text)
        step = { seen = tasks.addTo("chat", path(sent.last())).single().text; answer() }
        run()
        assertTrue("changed" in seen)
    }

    @Test
    fun `it waits for the user when blocked and goes on with the same notes`() = runTest {
        loops.startLong("chat", "Pay the bill", 5, 2)
        step = { say("""{"status":"blocked","notes":"I need the PIN."}"""); answer() }
        assertFalse(run().active)
        val waiting = checkNotNull(tasks.of("chat"))
        assertEquals(LongTaskWait.BLOCKED to "I need the PIN.", waiting.waits to waiting.why)
        assertEquals(false, told.single().second)
        assertEquals(LoopManager.LongStart.STARTED, loops.continueLong("chat"))
        assertNull(tasks.of("chat")?.waits)
        step = { answer() }
        val next = run()
        assertEquals(2 to 6, next.cycleCount to next.maxCycles)
        assertTrue(next.active)
    }

    @Test
    fun `it stops asking when nothing happens, or steps or time are used up`() = runTest {
        toolRows = false
        loops.startLong("chat", "x", 50, 24)
        repeat(LongTasks.IDLE_STEPS) { run() }
        assertEquals(LongTaskWait.IDLE, tasks.of("chat")?.waits)
        toolRows = true
        loops.startLong("chat", "x", 2, 24)
        run(); run()
        assertEquals(LongTaskWait.STEPS, tasks.of("chat")?.waits)
        assertFalse(stored.value!!.active)
        loops.startLong("chat", "x", 50, 1)
        now += hour
        run()
        assertEquals(LongTaskWait.HOURS, tasks.of("chat")?.waits)
    }

    @Test
    fun `without limits it goes on until it is done`() = runTest {
        assertEquals("Started.", say("""{"status":"start","goal":"Sort everything"}""").substringBefore(" "))
        var seen = ""
        step = { seen = tasks.addTo("chat", listOf(ChatMessage(id = "u", text = sent.last(), participant = Participant.USER))).single().text; answer() }
        repeat(1_200) { run(); now += hour }
        assertNull(tasks.of("chat")?.waits)
        assertEquals(1_200, stored.value!!.cycleCount)
        assertTrue(seen, "step 1200 of a long task. You" in seen)
        step = { say("""{"status":"blocked","notes":"?"}"""); answer() }
        run()
        assertEquals(LoopManager.LongStart.STARTED, loops.continueLong("chat"))
        assertEquals(LoopPolicy.STORED_MAX_CYCLES, stored.value!!.maxCycles)
        step = { say("""{"status":"done","notes":"Sorted."}"""); answer() }
        assertFalse(run().active)
    }

    @Test
    fun `a step that worked before it failed is no silent model`() = runTest {
        loops.startLong("chat", "x", 0, 0)
        step = { TaskExecutionEngine.Result.Failure("cut off", "answer") }
        repeat(20) { run() }
        assertNull(tasks.of("chat")?.waits)
        toolRows = false
        repeat(LongTasks.RETRY_MINUTES.size + 1) { run() }
        assertEquals(LongTaskWait.MODEL, tasks.of("chat")?.waits)
    }

    @Test
    fun `it asks a silent model again with growing pauses`() = runTest {
        toolRows = false
        loops.startLong("chat", "x", 50, 100)
        step = { TaskExecutionEngine.Result.Failure("no credit", "answer") }
        for (minutes in LongTasks.RETRY_MINUTES) assertEquals(minutes * 60_000L, pause())
        assertFalse(run().active)
        assertEquals(LongTaskWait.MODEL to "no credit", tasks.of("chat")?.let { it.waits to it.why })
    }

    @Test
    fun `the Stop button pauses it without a notification`() = runTest {
        loops.startLong("chat", "x", 50, 24)
        step = { TaskExecutionEngine.Result.Failure("stopped", "stopped") }
        assertFalse(run().active)
        assertEquals(LongTaskWait.STOPPED, tasks.of("chat")?.waits)
        assertTrue(told.isEmpty())
    }

    @Test
    fun `stopping it during a step forgets it`() = runTest {
        loops.startLong("chat", "x", 50, 24)
        step = { loops.stopLoop("chat"); answer() }
        assertFalse(run().active)
        assertNull(tasks.of("chat"))
        assertTrue(told.isEmpty())
    }

    @Test
    fun `a chat that is busy costs no step`() = runTest {
        loops.startLong("chat", "x", 50, 24)
        step = { TaskExecutionEngine.Result.Busy() }
        assertEquals(LongTasks.BUSY_MS, pause())
        assertEquals(0, stored.value!!.cycleCount)
    }

    @Test
    fun `it can wait for something`() = runTest {
        toolRows = false
        loops.startLong("chat", "x", 50, 24)
        step = { say("""{"status":"working","wait_minutes":90}"""); answer() }
        repeat(LongTasks.IDLE_STEPS + 1) { assertEquals(90 * 60_000L, pause()) }
    }

    @Test
    fun `it survives a restart, and an ended step is not waited for long`() = runTest {
        loops.startLong("chat", "x", 50, 24)
        var reserved = 0L
        step = { reserved = stored.value!!.nextFireAt; say("""{"status":"working","notes":"kept"}"""); answer() }
        val before = now
        run()
        assertEquals(before + LongTasks.RESERVE_MS, reserved)
        open()
        assertEquals("kept", tasks.working("chat")?.notes)
        folder.root.resolve("long.json").writeText("broken")
        open()
        assertNull(tasks.of("chat"))
    }

    @Test
    fun `an update that cuts off a step does not cost its waiting time`() = runTest {
        assertEquals(false, loops.hurryLong("chat"))
        loops.startLong("chat", "x", 50, 24)
        stored.value = stored.value!!.copy(nextFireAt = now + LongTasks.RESERVE_MS)
        assertEquals(true, loops.hurryLong("chat"))
        assertEquals(now, stored.value!!.nextFireAt)
    }

    @Test
    fun `a task without its timer waits for the user`() = runTest {
        loops.startLong("chat", "x", 50, 24)
        loops.repairLong()
        assertNull(tasks.of("chat")?.waits)
        stored.value = stored.value!!.copy(active = false)
        loops.repairLong()
        assertEquals(LongTaskWait.MODEL, tasks.of("chat")?.waits)
        assertEquals(LoopManager.LongStart.STARTED, loops.continueLong("chat"))
        // The app ended during the last step.
        stored.value = stored.value!!.copy(cycleCount = stored.value!!.maxCycles!!)
        run()
        assertEquals(LongTaskWait.STEPS, tasks.of("chat")?.waits)
        assertEquals(LoopManager.LongStart.STARTED, loops.continueLong("chat"))
        stored.value = null
        coEvery { conversations.getConversation("chat") } returns null
        loops.repairLong()
        assertNull(tasks.of("chat"))
    }

    @Test
    fun `an old task leaves a gap for an update that waits`() = runTest {
        loops.startLong("chat", "x", 50, 100)
        tasks.updateWaitsSince = now
        assertEquals(LongTasks.GAP_MS, pause())
        now += 25 * hour
        assertFalse(tasks.holdsUpdates)
        tasks.updateWaitsSince = now
        assertTrue(pause() >= 5 * 60_000L)
        now += hour
        assertEquals(LongTasks.GAP_MS, pause())
    }

    @Test
    fun `the tool checks what it gets`() = runTest {
        assertTrue(say("""{"status":"start"}""").contains("goal"))
        assertTrue(say("""{"status":"start","goal":"x","max_steps":1001}""").contains("max_steps"))
        assertTrue(say("""{"status":"start","goal":"x","hours":0}""").contains("hours"))
        assertTrue(say("""{"status":"done"}""").startsWith("Error"))
        assertTrue(say("""{"status":"start","goal":"x"}""", chat.copy(automationToolsEnabled = false)).contains("disabled"))
        assertTrue(say("not json").startsWith("Error"))
        assertTrue(say("""{"status":"start","goal":"x"}""").startsWith("Started"))
        assertTrue(say("""{"status":"start","goal":"y"}""").contains("already"))
        assertTrue(say("""{"status":"working","notes":"${"x".repeat(LongTasks.NOTES_CHARS + 1)}"}""").contains("too long"))
        // Between two steps "done" counts at once.
        assertTrue(say("""{"status":"done","notes":"ready"}""").startsWith("Noted"))
        assertNull(tasks.of("chat"))
        assertFalse(stored.value!!.active)
    }

    @Test
    fun `a running task has its tool even where the AI may start none`() = runTest {
        val scheduled = chat.copy(automationToolsEnabled = false)
        assertTrue(tool.definitions(scheduled).isEmpty())
        assertTrue(tool.definitions(chat.copy(disabledToolGroups = setOf("automation"))).isEmpty())
        assertEquals(1, tool.definitions(chat).size)
        loops.startLong("chat", "x", 50, 24)
        assertEquals(1, tool.definitions(scheduled).size)
        assertTrue(tool.definitions(scheduled.copy(conversationId = "other")).isEmpty())
        loops.pauseLoop("chat")
        assertEquals(LongTaskWait.MODEL, tasks.of("chat")?.waits)
        assertFalse(stored.value!!.active)
    }

    @Test
    fun `only a few long tasks run at the same time`() = runTest {
        repeat(LongTasks.AT_ONCE) {
            stored.value = null
            assertEquals(LoopManager.LongStart.STARTED, loops.startLong("c$it", "x", 50, 24))
            every { taskRepository.getLoop("c$it") } returns MutableStateFlow(stored.value)
        }
        stored.value = null
        assertEquals(LoopManager.LongStart.TOO_MANY, loops.startLong("chat", "x", 50, 24))
        assertNull(tasks.of("chat"))
    }
}
