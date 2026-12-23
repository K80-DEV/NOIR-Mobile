package com.newoether.agora.assistant

import android.content.Context
import com.newoether.agora.api.util.isToolProtocolMessage
import com.newoether.agora.di.AppContainer
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.Participant
import com.newoether.agora.model.isContextCompact
import com.newoether.agora.speech.VoiceCallService
import com.newoether.agora.viewmodel.ChatViewModel
import com.newoether.agora.viewmodel.NEW_CHAT_WORKSPACE_ID
import com.newoether.agora.viewmodel.VoiceChatPhase
import com.newoether.agora.viewmodel.VoiceChatUiState
import com.newoether.agora.viewmodel.prepareFrameAttachment
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The last question and what has come of it so far. */
internal data class AssistantExchange(
    val question: String? = null,
    val answer: String? = null,
    val failed: Boolean = false,
    /** The tool that runs right now. */
    val tool: String? = null,
)

/** The chat the panel talks to. All calls are made on the main thread. */
internal interface AssistantChat {
    val screen: AssistantScreen
    val conversationId: String?
    val working: Boolean
    val voice: VoiceChatUiState
    val canTalk: Boolean
    val controlsPhone: Boolean

    /** When the panel was last in use, or null in a fresh process. */
    var lastUsedAt: Long?

    fun exchange(): AssistantExchange
    fun newChat()
    fun useModel(model: String?)
    fun releaseModel()
    fun talk()
    fun hangUp()
    fun toggleMute()
    suspend fun send(text: String): Boolean
    fun stop()

    /** A message the app would show at the bottom of the screen, once. */
    fun takeNotice(): String?
}

/** Lives as long as the process, so that an answer can finish after the panel was closed. */
internal class ViewModelAssistantChat(
    private val context: Context,
    private val container: AppContainer,
    private val scope: CoroutineScope,
    private val viewModel: ChatViewModel = container.chatViewModelFactory().createForAssistant(),
) : AssistantChat {
    override val screen = AssistantScreen()
    override var lastUsedAt: Long? = null
    private var temporaryModel: String? = null
    private var notice: String? = null

    init {
        viewModel.voiceChat.turnImage = ::pictureFor
        scope.launch { viewModel.snackbarMessage.collect { notice = it.message } }
    }

    override val conversationId: String? get() = viewModel.currentConversationId.value
    override val working: Boolean get() = viewModel.isLoading.value
    override val voice: VoiceChatUiState get() = viewModel.voiceChat.uiState.value
    override val canTalk: Boolean get() = viewModel.voiceChat.isAvailable.value
    override val controlsPhone: Boolean get() = container.phoneControlHeld.value != null

    override fun exchange(): AssistantExchange = lastExchange(viewModel.messages.value)

    override fun newChat() {
        hangUp()
        viewModel.createNewChat()
    }

    override fun useModel(model: String?) {
        val usable = model?.takeIf { it in container.settingsRepository.enabledModels.value }
        val previous = temporaryModel
        if (usable != null) {
            viewModel.selectionController.useTemporaryModel(usable)
        } else if (previous != null) {
            viewModel.selectionController.releaseTemporaryModel(previous)
        }
        temporaryModel = usable
    }

    override fun releaseModel() {
        temporaryModel?.let(viewModel.selectionController::releaseTemporaryModel)
        temporaryModel = null
    }

    override fun talk() {
        val owner = conversationId ?: NEW_CHAT_WORKSPACE_ID
        if (!VoiceCallService.isCallActive) {
            viewModel.voiceChat.start(owner)
            return
        }
        // A call in the app still holds the microphone for a moment after it was ended.
        VoiceCallService.hangUpOpenCall()
        scope.launch {
            delay(MICROPHONE_HANDOVER_MS)
            viewModel.voiceChat.start(conversationId ?: NEW_CHAT_WORKSPACE_ID)
        }
    }

    override fun hangUp() {
        if (voice.phase != VoiceChatPhase.IDLE) viewModel.voiceChat.stop()
    }

    override fun toggleMute() = viewModel.voiceChat.toggleMute()

    override suspend fun send(text: String): Boolean {
        if (viewModel.voiceChat.submitText(text)) return true
        val picture = pictureFor(text)?.let { prepareFrameAttachment(context, it) }
        val sent = viewModel.conversationComposerSubmission.submit(
            ownerId = conversationId ?: NEW_CHAT_WORKSPACE_ID,
            text = text,
            attachmentIds = emptyList(),
            inlineAttachments = listOfNotNull(picture),
        )
        if (!sent) picture?.localPath?.let { path -> runCatching { java.io.File(path).delete() } }
        return sent
    }

    override fun stop() {
        viewModel.stopGeneration()
        if (voice.phase == VoiceChatPhase.THINKING || voice.phase == VoiceChatPhase.AI_SPEAKING) {
            viewModel.voiceChat.stopReading()
        }
    }

    override fun takeNotice(): String? = notice.also { notice = null }

    private fun pictureFor(text: String): ByteArray? =
        screen.takeFor(text, AssistantOption.SCREEN in container.assistantPreferences.settings.value)

    private companion object {
        const val MICROPHONE_HANDOVER_MS = 400L
    }
}

/** Reads the last exchange off the end of a chat, without tool traffic, summaries and automation. */
internal fun lastExchange(messages: List<ChatMessage>): AssistantExchange {
    val rows = messages.filterNot { it.isToolProtocolMessage() || it.isContextCompact() }
    val asked = rows.indexOfLast { it.participant == Participant.USER && it.source == null }
    val reply = rows.drop(asked + 1).lastOrNull { it.participant != Participant.USER }
    val segments = reply?.segments.orEmpty()
    val answer = segments.filter { it.type == "answer" && it.content.isNotBlank() }
        .joinToString("\n\n") { it.content }
        .ifBlank { reply?.text.orEmpty() }
    return AssistantExchange(
        question = rows.getOrNull(asked)?.text?.ifBlank { null },
        answer = answer.ifBlank { null },
        failed = reply?.participant == Participant.ERROR,
        tool = segments.lastOrNull { it.type != "citation" }?.takeIf { it.type == "tool" }?.toolName,
    )
}
