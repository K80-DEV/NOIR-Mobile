package com.newoether.agora.automation

import android.content.Context
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.MessageStatus
import com.newoether.agora.model.RunEffect
import com.newoether.agora.viewmodel.AutomaticCompactContinuationRequest
import com.newoether.agora.viewmodel.BoundRunGenerationLauncher
import com.newoether.agora.viewmodel.ContextCompactor
import com.newoether.agora.viewmodel.ConversationCompactController
import com.newoether.agora.viewmodel.GenerationManager
import com.newoether.agora.viewmodel.GenerationFinalizer
import com.newoether.agora.viewmodel.GenerationTerminalSettlementController
import com.newoether.agora.viewmodel.ConversationGenerationState
import com.newoether.agora.viewmodel.StandardGenerationContinuationLauncher
import com.newoether.agora.viewmodel.StandardGenerationContinuationRequest
import com.newoether.agora.viewmodel.compactForWork
import com.newoether.agora.viewmodel.launchStandardContinuationAfterGuidance
import com.newoether.agora.viewmodel.toUiChatMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

internal suspend fun GenerationFinalizer.settleTaskStopEffect(
    state: ConversationGenerationState,
    effect: RunEffect.FinalizeStop,
    messages: List<ChatMessage>,
) = withContext(NonCancellable) {
    launchStopFinalization(
        scope = state.scope,
        identity = effect.identity,
        messages = messages,
    ) { completion ->
        val result = state.finishStopFinalization(completion)
        if (result.accepted && completion.success) state.clearStoppedOverlay()
    }.join()
}

internal data class StandardCompactContinuationResult(
    val modelMessageId: String?,
    val aborted: Boolean = false,
)

/**
 * Runs every post-tool boundary as ordinary generations: terminal Assistant -> Compact Run ->
 * fresh Assistant Run. No provider stream, Assistant row, or Run identity is resumed.
 */
internal suspend fun ConversationCompactController.continueTaskGenerations(
    initialRequest: AutomaticCompactContinuationRequest,
    state: ConversationGenerationState,
    convRepo: ConversationRepository,
    executionCoordinator: ConversationExecutionCoordinator,
    terminalSettlement: GenerationTerminalSettlementController,
    generationManager: GenerationManager,
    contextCompactor: ContextCompactor,
    appContext: Context,
): StandardCompactContinuationResult {
    val pendingRequest = AtomicReference<AutomaticCompactContinuationRequest?>()
    lateinit var boundLauncher: BoundRunGenerationLauncher
    val continuationLauncher = StandardGenerationContinuationLauncher(
        conversations = convRepo,
        executionCoordinator = executionCoordinator,
        terminalSettlement = terminalSettlement,
        boundRunGenerationLauncher = { boundLauncher },
        toUiMessage = { it.toUiChatMessage(appContext) },
        isConversationOpen = { false },
        projectGraph = { _, _, _, _ -> },
    )
    boundLauncher = BoundRunGenerationLauncher(
        conversations = convRepo,
        generationManagerProvider = { generationManager },
        automaticCompactNeeded = contextCompactor::automaticNeeded,
        terminalSettlement = terminalSettlement,
        toUiMessage = { it.toUiChatMessage(appContext) },
        onAutomaticCompactContinuation = { request, generationState ->
            generationState.retainRunHandoff(request.generationRequest.uiToken)
            generationState.deferNextQueueDrain()
            check(pendingRequest.compareAndSet(null, request)) {
                "A standard generation produced overlapping continuation requests"
            }
        },
    )

    var originOwnerToken = initialRequest.generationRequest.uiToken
    try {
        var request: AutomaticCompactContinuationRequest? = initialRequest
        var lastModelMessageId: String? = null
        while (request != null) {
            val current = request
            originOwnerToken = current.generationRequest.uiToken
            val guidanceClaimRevision = state.guidanceClaimRevision()
            val compacted = compactForWork(
                conversationId = current.generationRequest.conversationId,
                contextLimit = current.generationRequest.snapshot.config.maxContextWindow,
                config = current.config,
                state = state,
                conversations = convRepo,
                // The Task run already holds this conversation's automation lease.
                alreadyHoldsConversationLock = true,
                continuesAfterSuccess = true,
            ) { compactLaunch ->
                try {
                    compactLaunch.job.join()
                    state.awaitGenerationSettled(compactLaunch.uiToken)
                } catch (cancelled: CancellationException) {
                    withContext(NonCancellable) {
                        compactLaunch.job.cancel(cancelled)
                        compactLaunch.job.join()
                    }
                    throw cancelled
                }
            }
            if (compacted.stopped) {
                state.finishRunHandoff(compacted.ownerToken)
                return StandardCompactContinuationResult(compacted.messageId, aborted = true)
            }
            val launch = try {
                launchStandardContinuationAfterGuidance(
                    state = state,
                    guidanceClaimRevision = guidanceClaimRevision,
                    handoffOwnerToken = compacted.ownerToken ?: originOwnerToken,
                ) {
                    pendingRequest.set(null)
                    val snapshot = current.generationRequest.snapshot
                    continuationLauncher.launch(
                        request = StandardGenerationContinuationRequest(
                            conversationId = current.generationRequest.conversationId,
                            parentMessageId = compacted.messageId ?: current.parentMessageId,
                            snapshot = snapshot.copy(automaticCompact = compacted.next(snapshot.automaticCompact)),
                            alreadyHoldsConversationLock = true,
                            touchConversationOnAdmission = false,
                        ),
                        state = state,
                    )
                }
            } catch (error: Exception) {
                state.finishRunHandoff(compacted.ownerToken)
                throw error
            } ?: return StandardCompactContinuationResult(lastModelMessageId)
            try {
                launch.job.join()
                state.awaitGenerationSettled(launch.uiToken)
            } catch (cancelled: CancellationException) {
                withContext(NonCancellable) {
                    launch.job.cancel(cancelled)
                    launch.job.join()
                }
                state.finishRunHandoff(launch.uiToken)
                throw cancelled
            }
            val continuationMessage = convRepo.getMessage(launch.modelMessageId)
            if (continuationMessage?.status == MessageStatus.STOPPED) {
                return StandardCompactContinuationResult(launch.modelMessageId, aborted = true)
            }
            if (continuationMessage != null) lastModelMessageId = launch.modelMessageId
            request = pendingRequest.getAndSet(null)
        }
        return StandardCompactContinuationResult(lastModelMessageId)
    } finally {
        state.finishRunHandoff(originOwnerToken)
        pendingRequest.get()?.let { state.finishRunHandoff(it.generationRequest.uiToken) }
    }
}
