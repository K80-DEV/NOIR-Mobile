package com.newoether.agora.viewmodel

import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.model.MessageSegment
import com.newoether.agora.model.isSuccessfulContextCompact
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val segmentJson = Json { ignoreUnknownKeys = true }

/** Null if nothing of the open branch was compacted yet: there is no place for a line. */
internal suspend fun readNotebook(conversations: ConversationRepository, conversationId: String): List<NotebookLine>? =
    ChatPast(conversations).messages(conversationId, sinceCompact = true).firstOrNull()?.takeIf { it.isSuccessfulContextCompact() }?.let { ChatNotebook.read(it.text) }

internal suspend fun changeNotebook(conversations: ConversationRepository, conversationId: String, change: (List<NotebookLine>) -> List<NotebookLine>): Boolean {
    val id = ChatPast(conversations).messages(conversationId, sinceCompact = true).firstOrNull()?.takeIf { it.isSuccessfulContextCompact() }?.id ?: return false
    val row = conversations.getMessage(id) ?: return false
    val text = ChatNotebook.write(row.text, change(ChatNotebook.read(row.text)))
    // The answer is stored a second time among the segments.
    val segments = row.toolCallJson?.let { raw ->
        runCatching { segmentJson.decodeFromString<List<MessageSegment>>(raw) }.getOrNull()
            ?.map { if (it.type == "answer" && it.content == row.text) it.copy(content = text) else it }?.let { segmentJson.encodeToString(it) } ?: raw
    }
    conversations.upsertMessage(row.copy(text = text, toolCallJson = segments))
    return true
}

internal suspend fun ChatViewModel.readNotebook(conversationId: String) = readNotebook(convRepo, conversationId)
internal suspend fun ChatViewModel.changeNotebook(conversationId: String, change: (List<NotebookLine>) -> List<NotebookLine>) =
    !isLoading.value && changeNotebook(convRepo, conversationId, change)

/** The first letter was typed in this chat. */
internal fun ChatViewModel.readAhead(conversationId: String) {
    val model = currentActiveModel.value
    if (conversationId == currentConversationId.value && model.isNotBlank()) chatRuntime.readAhead.typing(conversationId, model)
}
