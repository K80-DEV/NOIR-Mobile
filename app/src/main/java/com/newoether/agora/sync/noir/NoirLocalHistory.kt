package com.newoether.agora.sync.noir

import com.newoether.agora.data.local.ChatEntity
import com.newoether.agora.data.local.RunEntity
import com.newoether.agora.data.local.MessageEntity
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.model.MessageSegment
import com.newoether.agora.model.MessageStatus
import com.newoether.agora.model.Participant
import com.newoether.agora.model.RunEndReason
import com.newoether.agora.model.RunStatus
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

internal data class NoirLocalSnapshot(
    val chat: ChatEntity,
    val runs: List<RunEntity>,
    val rows: List<MessageEntity>,
    val messages: List<NoirMessage>,
)

internal class NoirLocalHistory(private val repository: ConversationRepository) {
    suspend fun snapshot(id: String): NoirLocalSnapshot? =
        repository.withProviderContextSnapshot { read(id) }

    private suspend fun read(id: String): NoirLocalSnapshot? {
        val chat = repository.getConversation(id) ?: return null
        check(chat.origin == "user" && chat.taskId == null && chat.parentConversationId == null &&
            repository.getSubagentIds(id).isEmpty()) {
            "NOIR sync supports regular conversations without subagent chats."
        }
        check(repository.database?.syncHistoryDao()?.hasLiveLoop(id) != true) {
            "Pause the conversation loop before syncing."
        }
        val runs = repository.getRunsForConversationSnapshot(id)
        check(runs.size <= 500) { "This conversation exceeds the sync limit." }
        check(runs.all { it.status.isTerminal }) { "Wait for the local response to finish before syncing." }
        val byParent = runs.associateBy { it.parentRunId }
        check(byParent.size == runs.size) { "This conversation branches. NOIR sync supports linear histories." }
        val ordered = generateSequence(byParent[null]) { byParent[it.id] }.take(runs.size).toList()
        check(ordered.size == runs.size) { "The local conversation is not a linear history." }
        val byRun = runs.map { it.id }.chunked(100)
            .flatMap { repository.getMessagesForRuns(it) }.groupBy { it.runId }
        val rows = ArrayList<MessageEntity>(runs.size * 2)
        val messages = ArrayList<NoirMessage>(runs.size * 2)
        var bytes = 0L
        for (run in ordered) {
            val turn = byRun[run.id].orEmpty()
            check(turn.size == 2 && turn[0].participant == Participant.USER &&
                turn[1].participant == Participant.MODEL && run.status == RunStatus.COMPLETED) {
                "NOIR sync needs completed plain-text turns."
            }
            for (row in turn) {
                val segments = row.toolCallJson?.takeUnless { it.isBlank() }?.let {
                    Json.decodeFromString<List<MessageSegment>>(it)
                }.orEmpty()
                check(row.parentId == rows.lastOrNull()?.id && row.status == MessageStatus.SUCCESS &&
                    row.images.isEmpty() && (row.attachmentMeta.isNullOrBlank() || row.attachmentMeta == "{}") &&
                    row.sourceJson.isNullOrBlank() && row.planSnapshotJson.isNullOrBlank() &&
                    segments.all { it.type == "answer" || it.type == "thought" } &&
                    row.text.isNotBlank()) {
                    "This conversation has branches, attachments, or tool data outside plain-text sync."
                }
                val size = row.text.encodeToByteArray().size
                bytes += size
                check(size <= 64 * 1024 && bytes <= 1024 * 1024) { "This conversation exceeds the sync text limit." }
                rows += row
                messages += NoirMessage(if (row.participant == Participant.USER) "user" else "assistant", row.text)
            }
        }
        return NoirLocalSnapshot(chat, ordered, rows, messages)
    }

    suspend fun append(id: String, before: NoirLocalSnapshot?, remote: NoirThread) {
        val pending = remote.messages.drop(before?.messages?.size ?: 0)
        require(pending.isNotEmpty() && pending.size % 2 == 0)
        val now = System.currentTimeMillis()
        val runs = before?.runs.orEmpty().toMutableList()
        val rows = before?.rows.orEmpty().toMutableList()
        val previousRowCount = rows.size
        val previousRunCount = runs.size
        for ((user, assistant) in pending.chunked(2)) {
            require(user.role == "user" && assistant.role == "assistant")
            val run = RunEntity(
                id = uuid(), conversationId = id, parentRunId = runs.lastOrNull()?.id,
                status = RunStatus.COMPLETED, activeSlot = null, startedAt = now,
                lastCheckpointAt = now, endedAt = now, endReason = RunEndReason.MODEL_COMPLETED,
            )
            runs += run
            for ((index, content) in listOf(user, assistant).withIndex()) {
                rows += MessageEntity(
                    id = uuid(), conversationId = id, parentId = rows.lastOrNull()?.id,
                    text = content.text, participant = if (index == 0) Participant.USER else Participant.MODEL,
                    timestamp = now, runId = run.id, runSequence = index.toLong(),
                    consumedAtPass = if (index == 0) 0 else null,
                )
            }
        }
        val inserted = rows.drop(previousRowCount)
        repository.withSemanticTransaction(inserted.map { it.id }, now) {
            check(read(id) == before) { "The local conversation changed. Refresh and sync again." }
            val dao = repository.chatDao
            if (before == null) dao.upsertConversation(ChatEntity(id = id, title = remote.title))
            runs.drop(previousRunCount).forEach { dao.insertRun(it) }
            inserted.forEach { dao.insertMessage(it) }
            check(dao.updateConversationForRunAdmission(
                conversationId = id,
                selectedBranchesJson = Json.encodeToString(rows.associate { (it.parentId ?: "null") to it.id }),
                selectedRunBranchesJson = Json.encodeToString(runs.associate { (it.parentRunId ?: "null") to it.id }),
                modelId = null, at = now, touchConversationOnAdmission = true,
            ) == 1)
        }
    }

    private fun uuid() = UUID.randomUUID().toString()
}
