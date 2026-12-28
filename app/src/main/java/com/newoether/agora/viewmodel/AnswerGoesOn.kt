package com.newoether.agora.viewmodel

import com.newoether.agora.automation.ConversationExecutionCoordinator
import com.newoether.agora.data.local.MessageEntity
import com.newoether.agora.data.local.RunEntity
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.model.MessageStatus
import com.newoether.agora.model.Participant
import com.newoether.agora.util.Constants
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Goes on with an answer that an update of the app cut off: a new part right below it. The user does not see a message
 * for that, only the AI gets [NOTE].
 */
internal class AnswerGoesOn(
    private val conversations: ConversationRepository,
    private val coordinator: ConversationExecutionCoordinator,
    private val state: (String) -> ConversationGenerationState,
    private val snapshot: suspend (conversationId: String, runId: String, modelId: String) -> GenerationAdmissionSnapshot,
    private val launch: (StandardGenerationContinuationRequest, ConversationGenerationState) -> StandardGenerationContinuationLaunch?,
) {
    suspend fun goOn(run: RunEntity): Boolean {
        val id = run.conversationId
        // What the update left open is closed first, as when the chat is opened.
        coordinator.withConversationLock(id) { conversations.recoverConversationRuntime(id) }
        val answer = conversations.getMessagesForRuns(listOf(run.id)).lastOrNull(::isAnswer) ?: return false
        if (answer.status != MessageStatus.STOPPED) return false
        val model = answer.modelName?.takeIf(String::isNotBlank)
            ?: conversations.getConversation(id)?.modelId?.takeIf(String::isNotBlank) ?: return false
        val taken = snapshot(id, run.id, model)
        val launched = launch(
            StandardGenerationContinuationRequest(
                conversationId = id,
                parentMessageId = answer.id,
                snapshot = taken.copy(config = taken.config.copy(initialUserPrompt = NOTE)),
                touchConversationOnAdmission = true,
                conversationModelId = null,
            ),
            state(id),
        ) ?: return false
        return withTimeoutOrNull(START_MS) { launched.started.await() } != false
    }

    private fun isAnswer(message: MessageEntity) = message.participant == Participant.MODEL &&
        listOf(Constants.TOOL_MSG_PREFIX, Constants.RESULT_MSG_PREFIX, Constants.COMPACT_MSG_PREFIX).none(message.id::startsWith)

    companion object {
        private const val START_MS = 5_000L

        const val NOTE = "[NOIR, not the user: The app was updated while you were working. That cut you off here. Go on with the task " +
            "from this point, in a new paragraph. Repeat nothing that is written above, and do not mention this. A tool call " +
            "without a result may have run anyway, completely or partly: check that before you do it again.]"
    }
}
