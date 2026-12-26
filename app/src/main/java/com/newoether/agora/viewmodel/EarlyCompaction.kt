package com.newoether.agora.viewmodel

import com.newoether.agora.data.NotebookSettings
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Compacts after an answer, a little before the window is full, so that nobody waits for it in front of the next one. */
internal class EarlyCompaction(
    private val settings: suspend (String) -> NotebookSettings,
    private val compact: ConversationCompactController,
    private val pauseMs: Long = 2_000,
) {
    /** Starts nothing if somebody writes, or if something else runs in the chat. */
    fun afterAnswer(conversationId: String, contextLimit: Int, config: AutomaticCompactConfig, state: ConversationGenerationState) {
        if (!config.enabled) return
        state.scope.launch {
            try {
                if (!settings(conversationId).early) return@launch
                withTimeoutOrNull(30_000) { state.awaitSendAvailable() } ?: return@launch
                delay(pauseMs)
                if (state.generating.value || state.queuedSends.value.isNotEmpty()) return@launch
                compact.startAutomaticStandard(conversationId, contextLimit, config.copy(thresholdPercent = threshold(config.thresholdPercent)), state, inBackground = true)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                DebugLog.e("AgoraVM", "No early compaction errorType=${error.javaClass.simpleName}")
            }
        }
    }

    companion object {
        fun threshold(percent: Int) = (percent - 15).coerceAtLeast(50)
    }
}
