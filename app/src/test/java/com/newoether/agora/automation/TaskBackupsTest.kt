package com.newoether.agora.automation

import com.newoether.agora.data.local.ChatDao
import com.newoether.agora.data.local.ChatEntity
import com.newoether.agora.data.local.MessageContextTopology
import com.newoether.agora.data.local.ProviderContextTopologySnapshot
import com.newoether.agora.data.local.TaskEntity
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.data.repository.TaskRepository
import com.newoether.agora.model.MessageStatus
import com.newoether.agora.model.Participant
import com.newoether.agora.util.Constants
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class TaskBackupsTest {
    private val minute = System.currentTimeMillis() / 60_000 * 60_000
    private var stored = TaskEntity(id = "task", name = "Task", prompt = "Do it", cronExpr = "* * * * *", nextRunAt = minute)
    private val repository = mockk<TaskRepository>()
    private val conversations = mockk<ConversationRepository>(relaxed = true)
    private val engine = mockk<TaskExecutionEngine>()
    private val server = mockk<TaskServer>(relaxed = true)

    /** What each model does: a reply, an error, or an error after it had used a tool. */
    private val plan = mutableMapOf<String?, TaskExecutionEngine.Result>()
    private val usesTool = mutableSetOf<String?>()
    private var ending = MessageStatus.ERROR
    private val asked = mutableListOf<Pair<String?, String>>()
    private val cutOff = mutableSetOf<String>()
    private val cut = object : CutOffRuns {
        override suspend fun has(conversationId: String) = conversationId in cutOff
        override suspend fun take(conversationId: String) = cutOff.remove(conversationId)
    }
    private var now = 1_000_000L
    private val open = OpenRuns(androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        .getSharedPreferences("open", 0)) { now }
    private val messages = mutableListOf<MessageContextTopology>()

    private fun message(id: String, status: MessageStatus) = MessageContextTopology(
        id = id, conversationId = "run", parentId = null, status = status, participant = Participant.MODEL, timestamp = 1L,
        modelName = null, runId = "r", runSequence = 0L, consumedAtPass = null)

    private fun TestScope.manager(vararg models: String?): TaskManager {
        coEvery { repository.getTask("task") } coAnswers { stored }
        coEvery { repository.upsertTask(any()) } coAnswers { stored = firstArg() }
        coEvery { conversations.recoverConversationRuntime(any(), any()) } returns 0
        coEvery { conversations.getConversation(any()) } returns null
        coEvery { conversations.deleteConversation(any()) } coAnswers { messages.clear() }
        val reader = mockk<ChatDao>()
        coEvery { reader.getProviderContextTopologySnapshot(any()) } coAnswers { ProviderContextTopologySnapshot(null, messages.toList()) }
        coEvery { conversations.withReadSnapshot<Any?>(any()) } coAnswers { firstArg<suspend (ChatDao) -> Any?>().invoke(reader) }
        coEvery { engine.runOnceWithAutomationGuardsHeld(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            val model = arg<String?>(2)
            asked += model to arg<String>(1)
            if (model in usesTool) messages += message(Constants.TOOL_MSG_PREFIX + model, MessageStatus.SUCCESS)
            messages += message("answer-$model", ending)
            plan.getValue(model)
        }
        return TaskManager(repository, conversations, engine, backgroundScope, server = server,
            modelOrder = { models.toList() }, continuation = { "go on: $it" }, cutOff = cut, openRuns = open)
    }

    private val failed = TaskExecutionEngine.Result.Failure("over the limit")
    private val done = TaskExecutionEngine.Result.Success("m", "Done")

    @Test fun theNextModelStartsAgainWhenNothingHappenedYet() = runTest {
        plan += mapOf("a" to failed, "b" to TaskExecutionEngine.Result.Success("m", " "), "c" to done)
        val result = manager("a", "b", "c").executeById("task", "run", minute)
        assertEquals("c", (result as TaskManager.ExecutionResult.Success).model)
        assertEquals(listOf<Pair<String?, String>>("a" to "Do it", "b" to "Do it", "c" to "Do it"), asked)
        coVerify(exactly = 2) { conversations.deleteConversation("run") }
        coVerify { conversations.upsertConversation(match<ChatEntity> { it.modelId == "c" }) }
    }

    @Test fun theNextModelGoesOnAfterAToolRan() = runTest {
        plan += mapOf("a" to failed, "b" to done)
        usesTool += "a"
        val result = manager("a", "b").executeById("task", "run", minute)
        assertEquals("b", (result as TaskManager.ExecutionResult.Success).model)
        assertEquals("b" to "go on: over the limit", asked.last())
        coVerify(exactly = 0) { conversations.deleteConversation(any()) }
    }

    @Test fun theLastModelGoesOnWithWorkThatHasBegun() = runTest {
        plan["a"] = failed
        usesTool += "a"
        assertTrue(manager("a").executeById("task", "run", minute) is TaskManager.ExecutionResult.Failure)
        assertEquals(listOf("Do it") + List(3) { "go on: over the limit" }, asked.map { it.second })
        coVerify(exactly = 0) { conversations.deleteConversation(any()) }
    }

    @Test fun aRunThatAnUpdateCutOffGoesOnInItsChat() = runTest {
        plan["a"] = done
        val manager = manager("a")
        // It ran for so long that a new start would come too late.
        stored = stored.copy(nextRunAt = minute - 40 * 60_000)
        coEvery { conversations.getConversation("run") } returns ChatEntity("run", "Task", taskId = "task")
        messages += message(Constants.TOOL_MSG_PREFIX + "before", MessageStatus.SUCCESS)
        messages += message("half", MessageStatus.STOPPED)
        assertTrue(manager.executeById("task", "run", stored.nextRunAt) is TaskManager.ExecutionResult.Skipped)
        cutOff += "run"
        assertTrue(manager.executeById("task", "run", stored.nextRunAt) is TaskManager.ExecutionResult.Success)
        assertEquals(listOf<Pair<String?, String>>("a" to com.newoether.agora.viewmodel.AnswerGoesOn.NOTE), asked)
        coVerify(exactly = 0) { conversations.deleteConversation(any()) }
    }

    @Test fun aRunThatAndroidStoppedGoesOnInItsChat() = runTest {
        val manager = manager("a")
        val working = kotlinx.coroutines.CompletableDeferred<Unit>()
        coEvery { engine.runOnceWithAutomationGuardsHeld(any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            asked += arg<String?>(2) to arg<String>(1)
            coEvery { conversations.getConversation("run") } returns ChatEntity("run", "Task", taskId = "task")
            messages += message(Constants.TOOL_MSG_PREFIX + asked.size, MessageStatus.SUCCESS)
            working.complete(Unit)
            try { if (asked.size == 1) kotlinx.coroutines.awaitCancellation() } catch (stopped: kotlinx.coroutines.CancellationException) {
                messages += message("half", MessageStatus.STOPPED); throw stopped
            }
            // The first try after that fails: what Android stopped must not count as stopped by the user.
            if (asked.size == 2) failed else done
        }
        val worker = backgroundScope.launch { manager.executeById("task", "run", minute) }
        working.await()
        // Saved while it runs, with another time, and nobody waits for the run to end.
        manager.saveTask(stored.copy(cronExpr = "0 9 * * *", prompt = "New"))
        assertEquals("New", stored.prompt)
        assertTrue(worker.isActive)
        worker.cancelAndJoin()
        now += 3 * 3600_000
        assertTrue(manager.executeById("task", "run", minute) is TaskManager.ExecutionResult.Success)
        assertEquals(listOf("Do it", OpenRuns.NOTE, "go on: over the limit"), asked.map { it.second })
        coVerify(exactly = 0) { conversations.deleteConversation(any()) }
        assertEquals("finished, so it is over", false, open.has("run"))
    }

    @Test fun aRunThatAlwaysEndsTheAppAtOnceIsGivenUp() {
        repeat(6) { open.begin("x"); now += 1_000 }
        assertEquals(false, open.has("x"))
        now += 10 * 60_000
        assertTrue("it worked for a while", open.has("x"))
        now += 15L * 24 * 3600_000
        open.begin("y")
        assertEquals(false, open.has("x"))
    }

    @Test fun aRunByHandGoesOnButAScheduledOneIsLeftToItsWorker() = runTest {
        plan["a"] = done
        val manager = manager("a")
        val byHand = java.util.UUID.randomUUID().toString()
        val scheduled = java.util.UUID.nameUUIDFromBytes("x".toByteArray()).toString()
        coEvery { conversations.getConversation(any()) } coAnswers { ChatEntity(firstArg(), "Task", taskId = "task") }
        cutOff += listOf(byHand, scheduled)
        assertEquals(false, manager.goOn(scheduled))
        assertTrue(manager.goOn(byHand))
        runCurrent()
        assertEquals(1, asked.size)
    }

    @Test fun nobodyTakesOverWhenTheUserStoppedTheTask() = runTest {
        plan += mapOf("a" to failed, "b" to done)
        ending = MessageStatus.STOPPED
        assertTrue(manager("a", "b").executeById("task", "run", minute) is TaskManager.ExecutionResult.Failure)
        assertEquals(1, asked.size)
    }

    private fun share() {
        stored = stored.copy(runsOn = TaskPlace.SERVER_PHONE,
            serverJson = TaskLink("account", "UTC", ServerTask(waitMinutes = 15, updatedAt = 1.0)).encode())
    }

    @Test fun aSharedRunIsClaimedAndReportedOnce() = runTest {
        share()
        plan["a"] = done
        coEvery { server.claim(any(), any()) } returns TaskTurn.OURS
        val manager = manager("a")
        manager.executeById("task", "run", minute)
        manager.finishScheduledRun("task", minute)
        manager.finishScheduledRun("task", minute)
        val due = minute / 1000 - 15 * 60
        coVerify(exactly = 1) { server.claim(any(), due) }
        coVerify(exactly = 1) { server.finish(any(), due, TaskReport(true, "a", false, "ok")) }
        assertTrue(stored.nextRunAt > minute)
    }

    @Test fun thePhoneRunsItOnlyWhenTheServerDidNot() = runTest {
        share()
        plan["a"] = done
        val manager = manager("a")
        for ((turn, runs) in listOf(TaskTurn.TAKEN to 0, TaskTurn.SIGNED_OUT to 0, TaskTurn.UNREACHABLE to 1)) {
            coEvery { server.claim(any(), any()) } returns turn
            val result = manager.executeById("task", "run", minute)
            assertEquals("$turn", runs, asked.size)
            if (runs == 0) assertTrue((result as TaskManager.ExecutionResult.Skipped).advancesSchedule)
        }
    }

    @Test fun aServerTaskIsStoredOnlyAfterTheServerTookIt() = runTest {
        val manager = manager("a")
        val before = stored
        val moved = stored.copy(runsOn = TaskPlace.SERVER)
        coEvery { server.save(any(), any()) } throws TaskServerException("no", cloudQuestion = true)
        val problem = runCatching { manager.saveTask(moved) }.exceptionOrNull()
        assertTrue((problem as TaskServerException).cloudQuestion)
        assertEquals(before, stored)
        coEvery { server.save(any(), any()) } returns TaskLink("account", "UTC", ServerTask(updatedAt = 5.0))
        manager.saveTask(moved, cloudAllowed = true)
        assertEquals(TaskPlace.SERVER, stored.runsOn)

        // A list that is older than the last change does not undo it.
        manager.storeShared(moved.copy(name = "Old", serverJson = TaskLink("account", "UTC", ServerTask(updatedAt = 4.0)).encode()))
        assertEquals("Task", stored.name)
        manager.storeShared(moved.copy(name = "New", serverJson = TaskLink("account", "UTC", ServerTask(updatedAt = 6.0)).encode()))
        assertEquals("New", stored.name)

        // Run Now starts it there, not here.
        manager.runNow(stored)
        runCurrent()
        coVerify(exactly = 1) { server.run(any()) }
        assertTrue(asked.isEmpty())
        assertTrue(manager.runningTaskIds.value.isEmpty())
    }
}
