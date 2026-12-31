package com.newoether.agora.viewmodel

import com.newoether.agora.automation.ConversationExecutionCoordinator
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.model.MessageStatus
import com.newoether.agora.util.Constants
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

/** Compacting is no turn of its own: a command that runs in the background goes on, and so does the wait for it. */
internal fun isOwnTurn(config: GenerationConfig, modelMessageId: String) =
    !config.rejectToolCalls && !modelMessageId.startsWith(Constants.COMPACT_MSG_PREFIX)

/** How compacting in the middle of work ended. Only [stopped], by the user, ends the work, too. */
internal class CompactedForWork(
    /** The summary, or the last try that failed. Null if there is no new message. */
    val messageId: String?,
    val ownerToken: Long?,
    val stopped: Boolean = false,
    private val failed: Boolean = false,
) {
    /** After a failure the work goes on with the full chat, first up to the very end of the window and then without trying again. */
    fun next(config: AutomaticCompactConfig): AutomaticCompactConfig = when {
        !failed -> config
        config.thresholdPercent < 100 -> config.copy(thresholdPercent = 100)
        else -> config.copy(enabled = false)
    }
}

/** Compacts while work goes on. What fails is tried again in the same place of the chat. [settle] waits until a try has ended. */
internal suspend fun ConversationCompactController.compactForWork(
    conversationId: String,
    contextLimit: Int,
    config: AutomaticCompactConfig,
    state: ConversationGenerationState,
    conversations: ConversationRepository,
    alreadyHoldsConversationLock: Boolean,
    continuesAfterSuccess: Boolean,
    pausesMs: List<Long> = COMPACT_AGAIN_MS,
    settle: suspend (StandardCompactLaunch) -> Unit,
): CompactedForWork {
    var failed: StandardCompactLaunch? = null
    var trouble = false
    for (attempt in 0..pausesMs.size) {
        if (attempt > 0) {
            delay(pausesMs[attempt - 1])
            // The user has written in the meantime, and that is answered now.
            if (state.generating.value) break
        }
        val launch = try {
            startAutomaticStandard(
                conversationId = conversationId,
                contextLimit = contextLimit,
                config = config,
                state = state,
                alreadyHoldsConversationLock = alreadyHoldsConversationLock,
                continuesAfterSuccess = continuesAfterSuccess,
                // After the last try, a message that waits goes out in any case.
                inBackground = attempt > 0 && attempt == pausesMs.size,
                replaceMessageId = failed?.messageId,
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            DebugLog.e("NoirVM", "Compacting did not start errorType=${error.javaClass.simpleName}")
            trouble = true
            continue
        } ?: break
        failed?.let { state.finishRunHandoff(it.uiToken) }
        try {
            settle(launch)
        } catch (error: Exception) {
            state.finishRunHandoff(launch.uiToken)
            throw error
        }
        val status = conversations.getMessage(launch.messageId)?.status
        if (automaticCompactAllowsHandoff(status)) return CompactedForWork(launch.messageId, launch.uiToken)
        if (status == MessageStatus.STOPPED) return CompactedForWork(launch.messageId, launch.uiToken, stopped = true)
        failed = launch
        trouble = true
    }
    return CompactedForWork(failed?.messageId, failed?.uiToken, failed = trouble)
}

/** Short enough for the time that the app stays awake in the background between two answers. */
internal val COMPACT_AGAIN_MS = listOf(2_000L, 8_000L)

/** Compacts between two parts of one answer in a chat, and then lets the AI go on. */
internal class CompactInWork(
    private val conversations: ConversationRepository,
    private val executionCoordinator: ConversationExecutionCoordinator,
    private val compact: () -> ConversationCompactController,
    private val launcher: () -> StandardGenerationContinuationLauncher,
) {
    /**
     * A step of a loop or a long task in this chat. Its caller holds the chat, and Android's permission to work in the
     * background, until everything that belongs to the step is done.
     */
    class Step {
        internal val following = ConcurrentLinkedQueue<Job>()

        /** The last message of the step, if more than one answer was needed. */
        @Volatile var lastMessageId: String? = null
            internal set

        suspend fun awaitRest() {
            while (true) {
                val next = following.poll() ?: return
                try {
                    next.join()
                } catch (cancelled: CancellationException) {
                    next.cancel(cancelled)
                    throw cancelled
                }
            }
        }
    }

    private val steps = ConcurrentHashMap<String, Step>()

    suspend fun <T> inStep(conversationId: String, block: suspend (Step) -> T): T {
        val step = Step()
        steps[conversationId] = step
        return try {
            block(step)
        } finally {
            steps.remove(conversationId, step)
        }
    }

    /** Called before the first part of the answer has ended. */
    fun goOn(request: AutomaticCompactContinuationRequest, state: ConversationGenerationState) {
        val step = steps[state.conversationId]
        val guidanceClaimRevision = state.guidanceClaimRevision()
        val originOwnerToken = request.generationRequest.uiToken
        val snapshot = request.generationRequest.snapshot
        state.retainRunHandoff(originOwnerToken)
        // The current answer must release first. Suppress exactly that release's ordinary queue
        // drain so the already decided Compact generation owns the next standard slot.
        state.deferNextQueueDrain()
        val job = state.scope.launch(start = CoroutineStart.UNDISPATCHED) {
            var running: Job? = null
            try {
                executionCoordinator.withGenerationAdmission(state.conversationId) admission@{
                    state.awaitSendAvailable()
                    val compacted = compact().compactForWork(
                        conversationId = request.generationRequest.conversationId,
                        contextLimit = snapshot.config.maxContextWindow,
                        config = request.config,
                        state = state,
                        conversations = conversations,
                        alreadyHoldsConversationLock = step != null,
                        continuesAfterSuccess = true,
                    ) { launch ->
                        running = launch.job
                        launch.job.join()
                        state.awaitSendAvailable()
                    }
                    if (compacted.stopped) {
                        state.finishRunHandoff(compacted.ownerToken)
                        step?.lastMessageId = compacted.messageId
                        return@admission
                    }
                    try {
                        // Guidance inspection and continuation admission share the ordinary queue boundary.
                        val continuation = launchStandardContinuationAfterGuidance(
                            state = state,
                            guidanceClaimRevision = guidanceClaimRevision,
                            handoffOwnerToken = compacted.ownerToken ?: originOwnerToken,
                        ) {
                            launcher().launch(
                                request = StandardGenerationContinuationRequest(
                                    conversationId = request.generationRequest.conversationId,
                                    parentMessageId = compacted.messageId ?: request.parentMessageId,
                                    snapshot = snapshot.copy(automaticCompact = compacted.next(snapshot.automaticCompact)),
                                    touchConversationOnAdmission = false,
                                    alreadyHoldsConversationLock = step != null,
                                ),
                                state = state,
                            )
                        } ?: return@admission
                        running = continuation.job
                        if (continuation.started.await()) step?.lastMessageId = continuation.modelMessageId
                        continuation.job.join()
                    } catch (error: Exception) {
                        state.finishRunHandoff(compacted.ownerToken)
                        throw error
                    }
                }
            } catch (cancelled: CancellationException) {
                // The step owns this work. It must not go on after the step let go of the chat.
                if (step != null) running?.cancel(cancelled)
                throw cancelled
            } finally {
                state.finishRunHandoff(originOwnerToken)
            }
        }
        step?.following?.add(job)
    }
}
