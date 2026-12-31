package com.newoether.agora.viewmodel

import com.newoether.agora.automation.ConversationExecutionCoordinator
import com.newoether.agora.data.local.MessageEntity
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.model.MessageStatus
import com.newoether.agora.model.Participant
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CompactInWorkTest {
    private val conversations = mockk<ConversationRepository>()
    private val controller = mockk<ConversationCompactController>()
    private val launcher = mockk<StandardGenerationContinuationLauncher>()
    private val state = ConversationGenerationState("chat", reclaimQueuedAttachments = {})
    private val snapshot = testGenerationAdmissionSnapshot(conversationId = "chat", runId = "run")
    private val plan = snapshot.automaticCompact.copy(enabled = true, thresholdPercent = 80)

    /** What each try brings. Null: it does not start. */
    private val tries = ArrayDeque<MessageStatus?>()
    private val replaced = mutableListOf<String?>()
    private val drains = mutableListOf<Boolean>()
    private val held = mutableListOf<Boolean>()
    private var status = MessageStatus.SENDING

    init {
        coEvery { conversations.getMessage(any()) } answers {
            MessageEntity(id = firstArg(), conversationId = "chat", text = "", participant = Participant.MODEL, timestamp = 0, runId = "run", status = status)
        }
        coEvery { controller.startAutomaticStandard(any(), any(), any(), any(), any(), any(), any(), any()) } coAnswers {
            held += arg<Boolean>(4); drains += arg<Boolean>(6); replaced += arg<String?>(7)
            tries.removeFirst()?.let { status = it; StandardCompactLaunch("compact", Job().apply { complete() }, 1L) }
        }
    }

    private fun compact(vararg outcomes: MessageStatus?) = runBlocking {
        tries.clear(); tries += outcomes; replaced.clear(); drains.clear()
        controller.compactForWork("chat", 1000, plan, state, conversations, true, true, listOf(1, 1)) { it.job.join() }
    }

    @Test fun aFailureIsTriedAgainInTheSamePlace() {
        val result = compact(MessageStatus.ERROR, MessageStatus.ERROR, MessageStatus.SUCCESS)
        assertEquals("compact", result.messageId)
        assertFalse(result.stopped)
        assertEquals(plan, result.next(plan))
        assertEquals(listOf(null, "compact", "compact"), replaced)
        // Only the last try lets a message go that waits.
        assertEquals(listOf(false, false, true), drains)
    }

    @Test fun theWorkGoesOnWithoutASummaryIfAllTriesFail() {
        val result = compact(MessageStatus.ERROR, MessageStatus.ERROR, MessageStatus.ERROR)
        assertFalse(result.stopped)
        val later = result.next(plan)
        assertEquals(true to 100, later.enabled to later.thresholdPercent)
        assertFalse(result.next(later).enabled)
    }

    @Test fun nothingToCompactIsNoFailureAndAStopIsRespected() {
        val nothing = compact(null)
        assertNull(nothing.messageId)
        assertEquals(plan, nothing.next(plan))
        assertTrue(compact(MessageStatus.STOPPED).stopped)
        assertEquals(1, replaced.size)
    }

    @Test fun aStepLastsUntilTheWorkAfterCompactingIsDone() = runBlocking {
        val work = Job()
        val asked = mutableListOf<StandardGenerationContinuationRequest>()
        every { launcher.launch(any(), any()) } answers {
            asked += firstArg<StandardGenerationContinuationRequest>()
            StandardGenerationContinuationLaunch(work, "rest", CompletableDeferred(true), 2L)
        }
        val inWork = CompactInWork(conversations, ConversationExecutionCoordinator(), { controller }, { launcher })
        val request = AutomaticCompactContinuationRequest(
            BoundRunGenerationRequest("chat", "first", 0L, snapshot, 1L, 1L, "run", 0, "loop"), "tool", plan,
        )
        tries += MessageStatus.SUCCESS
        val step = async {
            inWork.inStep("chat") { step ->
                inWork.goOn(request, state)
                step.awaitRest()
                step.lastMessageId
            }
        }
        assertNull(withTimeoutOrNull(300) { step.await(); true }.takeIf { step.isCompleted })
        work.complete()
        assertEquals("rest", withTimeout(5_000) { step.await() })
        assertEquals(listOf(true), held)
        assertTrue(asked.single().alreadyHoldsConversationLock)
        assertEquals("compact", asked.single().parentMessageId)

        // In a chat without a step nothing holds the lock.
        tries += MessageStatus.SUCCESS
        inWork.goOn(request, state)
        withTimeout(5_000) { while (asked.size < 2) kotlinx.coroutines.delay(5) }
        assertFalse(asked.last().alreadyHoldsConversationLock)
    }
}
