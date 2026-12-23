package com.newoether.agora.viewmodel

import androidx.lifecycle.viewModelScope
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.model.AttachmentMeta
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.MessageStatus
import com.newoether.agora.model.Participant
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val metaJson = Json { ignoreUnknownKeys = true }

private fun ChatMessage.hasFullVideo() =
    participant == Participant.USER && attachmentMeta?.items.orEmpty().any { it.fullVideoMs != null }

/** Only the newest answer can be repeated, and only a failed one that followed a whole video. */
internal fun canSendSnapshotsInstead(path: List<ChatMessage>, messageId: String): Boolean =
    path.lastOrNull()?.let { it.id == messageId && it.status == MessageStatus.ERROR } == true &&
        path.any { it.hasFullVideo() }

/** Turns every Full video of these messages into Snapshots. The clips and snapshots stay stored. */
internal suspend fun chooseSnapshots(conversations: ConversationRepository, messageIds: List<String>) {
    conversations.getMessagesByIds(messageIds).forEach { row ->
        val meta = row.attachmentMeta?.let {
            runCatching { metaJson.decodeFromString<AttachmentMeta>(it) }.getOrNull()
        } ?: return@forEach
        if (meta.items.none { it.fullVideoMs != null }) return@forEach
        conversations.upsertMessage(row.copy(
            attachmentMeta = metaJson.encodeToString(meta.copy(items = meta.items.map { it.copy(fullVideoMs = null) })),
        ))
    }
}

internal fun ChatViewModel.sendSnapshotsInstead(messageId: String) {
    val path = messages.value
    if (isLoading.value || !canSendSnapshotsInstead(path, messageId)) return
    viewModelScope.launch {
        chooseSnapshots(convRepo, path.filter { it.hasFullVideo() }.map(ChatMessage::id))
        regenerate(messageId)
    }
}
