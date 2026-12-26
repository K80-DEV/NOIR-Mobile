package com.newoether.agora.viewmodel

import com.newoether.agora.data.NotebookSettings
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.util.Constants
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Lets a server of one's own read the chat while the user still types, so that the answer starts sooner.
 * It asks for one single word, which nobody sees. Only for servers that cost nothing per word.
 */
internal class ReadAhead(
    private val scope: CoroutineScope,
    private val settings: Flow<NotebookSettings>,
    private val conversations: ConversationRepository,
    private val builder: GenerationRequestBuilder,
    private val manager: () -> GenerationManager,
    private val busy: (String) -> Boolean,
    private val ownServer: (String) -> Boolean,
) {
    private var read: String? = null
    private var job: Job? = null

    /** When somebody starts to type in this chat. */
    fun typing(conversationId: String, modelId: String) {
        if (busy(conversationId) || job?.isActive == true) return
        job = scope.launch {
            try {
                if (!settings.first().readAhead) return@launch
                val topology = conversations.getProviderContextTopologySnapshot(conversationId) ?: return@launch
                val last = selectedVisibleContextMessageIds(topology).lastOrNull() ?: return@launch
                if (read == "$last $modelId") return@launch
                val snapshot = builder.captureAdmissionSnapshot(conversationId, "read_ahead", modelId)
                if (!ownServer(snapshot.config.providerName) || busy(conversationId)) return@launch
                read = "$last $modelId"
                val path = manager().buildApiPath(GenerationApiPathRequest(last, conversationId, snapshot.config, snapshot.context))
                val provider = snapshot.providerInstances[snapshot.config.providerName] ?: return@launch
                withTimeoutOrNull(300_000) { provider.generateResponse(path.messages, path.providerConfig.copy(maxTokens = 1)).firstOrNull() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                DebugLog.d("AgoraVM", "Reading ahead did not work: ${error.javaClass.simpleName}")
            }
        }
    }

    companion object {
        fun ownServer(providerName: String, custom: Collection<String>) = providerName == Constants.PROVIDER_OLLAMA || providerName in custom
    }
}
