package com.newoether.agora.update

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.automation.ConversationExecutionCoordinator
import com.newoether.agora.data.local.ChatDao
import com.newoether.agora.data.local.ChatDatabase
import com.newoether.agora.data.local.ChatEntity
import com.newoether.agora.data.local.MessageEntity
import com.newoether.agora.data.local.RunEntity
import com.newoether.agora.data.local.TaskEntity
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.model.MessageStatus
import com.newoether.agora.model.Participant
import com.newoether.agora.model.RunEndReason
import com.newoether.agora.model.RunStatus
import com.newoether.agora.viewmodel.AnswerGoesOn
import com.newoether.agora.viewmodel.ApiPathAssembler
import com.newoether.agora.viewmodel.ConversationGenerationState
import com.newoether.agora.viewmodel.StandardGenerationContinuationLaunch
import com.newoether.agora.viewmodel.StandardGenerationContinuationRequest
import com.newoether.agora.viewmodel.testGenerationAdmissionSnapshot
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class AfterUpdateTest {
    private val minute = 60_000L
    private val updated = 100_000 * minute
    private val now = updated + 2_000
    private lateinit var database: ChatDatabase
    private lateinit var dao: ChatDao
    private lateinit var repository: ConversationRepository
    private val went = mutableListOf<String>()

    @Before fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(), ChatDatabase::class.java,
        ).allowMainThreadQueries().build()
        dao = database.chatDao()
        repository = ConversationRepository(dao, database, scheduleMaintenance = {})
    }

    @After fun tearDown() = database.close()

    /** [ended]: null while it still counts as running. */
    private suspend fun chat(
        id: String, began: Long = updated - minute, alive: Long = updated - 1_000, ended: RunEndReason? = null, at: Long = now + 5,
        status: RunStatus = RunStatus.ACTIVE, conversation: ChatEntity = ChatEntity(id, id, modelId = "p:chat"),
    ) {
        dao.upsertConversation(conversation)
        dao.insertRun(RunEntity(id = "run-$id", conversationId = id, parentRunId = null,
            status = if (ended == null) status else RunStatus.STOPPED, activeSlot = if (ended == null) 1 else null, startedAt = began,
            lastCheckpointAt = if (ended == null) alive else at, stopRequestedAt = if (status == RunStatus.STOPPING) alive else null,
            endedAt = at.takeIf { ended != null }, endReason = ended))
        dao.upsertMessage(MessageEntity(id = "answer-$id", conversationId = id, text = "One two", participant = Participant.MODEL,
            status = if (ended == null) MessageStatus.SENDING else MessageStatus.STOPPED, timestamp = began, runId = "run-$id",
            runSequence = 0, modelName = "p:answer"))
    }

    private fun after(times: AfterUpdate.Times?, long: Set<String> = emptySet()) = AfterUpdate(dao, repository, times,
        chat = { went += "chat ${it.conversationId}"; true },
        longTask = { (it in long).also { yes -> if (yes) went += "long $it" } },
        task = { went += "task $it"; true })

    @Test fun onlyAnUpdateSinceTheLastStartCounts() {
        assertEquals(AfterUpdate.Times(50, 100, 120), AfterUpdate.follows(50, 10, 100, 120))
        assertEquals(AfterUpdate.Times(0, 100, 120), AfterUpdate.follows(0, 10, 100, 120))
        assertNull("started before, after the update", AfterUpdate.follows(110, 10, 100, 120))
        assertNull("just installed", AfterUpdate.follows(0, 100, 100, 120))
        assertNull("clock set back", AfterUpdate.follows(50, 10, 200, 120))
        assertNull("long ago", AfterUpdate.follows(50, 10, 100, 100 + 25 * 60 * minute))
    }

    @Test fun whatTheUpdateCutOffGoesOnOnce() = runTest {
        dao.upsertConversation(ChatEntity("parent", "parent"))
        dao.upsertTask(TaskEntity(id = "t", name = "t", prompt = "p", cronExpr = "", nextRunAt = 0))
        chat("running")
        chat("repaired", ended = RunEndReason.PROCESS_RECOVERED)
        chat("long")
        chat("child", conversation = ChatEntity("child", "child", parentConversationId = "parent"))
        chat("task", conversation = ChatEntity("task", "task", taskId = "t"))
        chat("stopped", ended = RunEndReason.USER_STOPPED)
        chat("stopping", status = RunStatus.STOPPING)
        chat("crashed before", ended = RunEndReason.PROCESS_RECOVERED, at = updated - 30_000)
        chat("older process", began = updated - 90 * minute)
        chat("new", began = now + 10, alive = now + 10)
        val after = after(AfterUpdate.Times(updated - 60 * minute, updated, now), long = setOf("long"))
        after.goOn()
        assertEquals(listOf("chat repaired", "chat running", "long long", "task task"), went.sorted())
        after.goOn()
        assertEquals(4, went.size)
        assertTrue(after.has("task"))
        assertTrue(after.take("task"))
        assertFalse(after.take("task"))
        assertFalse(after.has("task"))
    }

    @Test fun afterAnOrdinaryStartNothingGoesOn() = runTest {
        chat("running")
        val after = after(null)
        after.goOn()
        assertFalse(after.take("running"))
        assertTrue(went.isEmpty())
    }

    @Test fun withoutAKnownStartOnlyFreshWorkCounts() = runTest {
        chat("fresh")
        chat("quiet", alive = updated - 11 * minute)
        chat("days ago", began = updated - 3 * 24 * 60 * minute, ended = RunEndReason.PROCESS_RECOVERED)
        after(AfterUpdate.Times(0, updated, now)).goOn()
        assertEquals(listOf("chat fresh"), went)
    }

    @Test fun oneThatFailsDoesNotHoldUpTheOthers() = runTest {
        chat("a")
        chat("b", began = updated - 1_000)
        AfterUpdate(dao, repository, AfterUpdate.Times(1, updated, now),
            chat = { if (it.conversationId == "a") error("no key") else went.add(it.conversationId) },
            longTask = { false }, task = { false }).goOn()
        assertEquals(listOf("b"), went)
    }

    private fun answers(asked: MutableList<StandardGenerationContinuationRequest>) = AnswerGoesOn(
        repository, ConversationExecutionCoordinator(), { ConversationGenerationState(it, reclaimQueuedAttachments = {}) },
        { id, run, model -> testGenerationAdmissionSnapshot(id, run, model) },
        { request, _ -> asked += request; StandardGenerationContinuationLaunch(Job(), "new", CompletableDeferred(true), 1) },
    )

    @Test fun theAnswerIsClosedAndGoesOnBelowWithItsModel() = runTest {
        chat("chat")
        val asked = mutableListOf<StandardGenerationContinuationRequest>()
        assertTrue(answers(asked).goOn(checkNotNull(dao.getRun("run-chat"))))
        assertEquals(RunEndReason.PROCESS_RECOVERED, dao.getRun("run-chat")?.endReason)
        assertEquals(MessageStatus.STOPPED, dao.getMessage("answer-chat")?.status)
        val request = asked.single()
        assertEquals("answer-chat", request.parentMessageId)
        assertEquals("p:answer", request.snapshot.selectedModelId)
        assertEquals(AnswerGoesOn.NOTE, request.snapshot.config.initialUserPrompt)
        assertNull("the model of the chat stays", request.conversationModelId)
    }

    @Test fun laterRequestsKnowWhyTheAnswerHasTwoParts() {
        fun row(id: String, parent: String?, run: String, who: Participant, status: MessageStatus = MessageStatus.SUCCESS) =
            MessageEntity(id = id, conversationId = "c", parentId = parent, text = id, participant = who, status = status,
                timestamp = 1, runId = run, runSequence = 0)
        val path = listOf(row("q", null, "1", Participant.USER), row("part one", "q", "1", Participant.MODEL, MessageStatus.STOPPED),
            row("part two", "part one", "2", Participant.MODEL))
        assertEquals(listOf("q", "part one", AnswerGoesOn.NOTE, "part two"), ApiPathAssembler.assemble(path, path).map { it.text })
        val asked = path.dropLast(1) + row("next", "part one", "2", Participant.USER)
        assertEquals(listOf("q", "part one", "next"), ApiPathAssembler.assemble(asked, asked).map { it.text })
    }
}
