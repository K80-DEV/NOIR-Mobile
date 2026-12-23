package com.newoether.agora.data.local

import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert

/** Each id is used twice in one statement, and old Android versions allow 999 values there. */
private const val MESSAGE_BATCH = 256
private const val DELETE_BATCH = 256

/** Public message/graph writes own their derived semantic input; raw primitives stay here. */
interface SemanticMutationDao : SemanticEmbeddingDao {
    @Upsert
    suspend fun upsertConversationRow(conversation: ChatEntity)

    @Transaction
    suspend fun upsertConversation(conversation: ChatEntity) {
        ensureMetadataState()
        val before = getSemanticConversation(conversation.id)
        upsertConversationRow(conversation)
        ensureSemanticConversation(conversation.id)
        val eligible = conversation.taskId == null
        if (before != null && before.cacheEligible != eligible) {
            setSemanticConversationEligibility(conversation.id, eligible)
            advanceSemanticConversation(conversation.id, 0)
            if (!eligible) deleteEmbeddingsByConversation(conversation.id)
            markSemanticModelsPending(System.currentTimeMillis())
        }
    }

    @Upsert
    suspend fun upsertMessageRow(message: MessageEntity)

    @Insert
    suspend fun insertMessageRow(message: MessageEntity)

    @Transaction
    suspend fun upsertMessage(message: MessageEntity) {
        ensureMetadataState()
        upsertMessageRow(message)
        maintainSemanticSource(semanticSource(message.id, message.conversationId, message.participant, message.text))
    }

    @Transaction
    suspend fun insertMessage(message: MessageEntity) {
        ensureMetadataState()
        insertMessageRow(message)
        maintainSemanticSource(semanticSource(message.id, message.conversationId, message.participant, message.text))
    }

    @Insert
    suspend fun insertMessageRows(messages: List<MessageEntity>)

    @Query("SELECT id FROM messages WHERE id IN (:ids) UNION SELECT messageId FROM semantic_sources WHERE messageId IN (:ids)")
    suspend fun getKnownMessageIds(ids: List<String>): List<String>

    /**
     * Same result as [upsertMessage] for each message, for imports of any size. Messages that are new, which is
     * nearly all of them, have nothing to compare with, so their search metadata is written in one go.
     */
    @Transaction
    suspend fun upsertMessages(messages: List<MessageEntity>) {
        ensureMetadataState()
        for (batch in messages.chunked(MESSAGE_BATCH)) {
            val ids = batch.map { it.id }
            if (ids.toSet().size != ids.size) {
                batch.forEach { upsertMessage(it) }
                continue
            }
            val known = getKnownMessageIds(ids).toSet()
            val (old, new) = batch.partition { it.id in known }
            old.forEach { upsertMessage(it) }
            insertMessageRows(new)
            addSemanticSources(new.map { semanticSource(it.id, it.conversationId, it.participant, it.text) })
        }
    }

    @Update(entity = MessageEntity::class)
    suspend fun updateMessageCheckpointRow(checkpoint: MessageStreamCheckpoint): Int

    @Transaction
    suspend fun updateMessageCheckpoint(checkpoint: MessageStreamCheckpoint): Int {
        ensureMetadataState()
        val identity = getSemanticMessageIdentity(checkpoint.id) ?: return 0
        val changed = updateMessageCheckpointRow(checkpoint)
        if (changed == 1) maintainSemanticSource(
            semanticSource(identity.id, identity.conversationId, identity.participant, checkpoint.text),
        )
        return changed
    }

    @Query("DELETE FROM messages WHERE id IN (:ids)")
    suspend fun deleteMessageRowsByIds(ids: List<String>)

    @Transaction
    suspend fun deleteMessagesByIds(ids: List<String>) {
        ids.distinct().forEach { removeSemanticSource(it) }
        deleteMessageRowsByIds(ids)
    }

    @Query("DELETE FROM messages WHERE conversationId = :conversationId")
    suspend fun deleteMessageRowsByConversation(conversationId: String)

    @Query("DELETE FROM semantic_sources WHERE conversationId = :conversationId")
    suspend fun deleteConversationSemanticSources(conversationId: String)

    @Transaction
    suspend fun deleteMessagesByConversation(conversationId: String) {
        val owner = getSemanticConversation(conversationId)
        deleteEmbeddingsByConversation(conversationId)
        deleteConversationSemanticSources(conversationId)
        if (owner != null && owner.eligibleCount > 0) {
            advanceSemanticConversation(conversationId, -owner.eligibleCount)
            markSemanticModelsPending(System.currentTimeMillis())
        }
        deleteMessageRowsByConversation(conversationId)
    }

    @Query("WITH RECURSIVE removed(id) AS (SELECT id FROM runs WHERE id = :runId UNION SELECT r.id FROM runs r JOIN removed ON r.parentRunId = removed.id) SELECT m.id FROM messages m WHERE m.runId IN (SELECT id FROM removed)")
    suspend fun getRunCascadeMessageIds(runId: String): List<String>

    @Query("WITH RECURSIVE removed(id) AS (SELECT id FROM runs WHERE id = :runId UNION SELECT r.id FROM runs r JOIN removed ON r.parentRunId = removed.id) SELECT id FROM removed")
    suspend fun getRunCascadeIds(runId: String): List<String>

    // Each turn of a chat is the child of the one before. SQLite deletes children of children only
    // 1000 levels deep and then fails, so the links go first.
    @Query("UPDATE runs SET parentRunId = NULL WHERE id IN (:runIds) AND parentRunId IS NOT NULL")
    suspend fun unlinkRuns(runIds: List<String>)

    @Query("UPDATE runs SET parentRunId = NULL WHERE conversationId = :conversationId AND parentRunId IS NOT NULL")
    suspend fun unlinkConversationRuns(conversationId: String)

    @Query("UPDATE runs SET parentRunId = NULL WHERE parentRunId IS NOT NULL")
    suspend fun unlinkAllRuns()

    @Query("DELETE FROM runs WHERE id IN (:runIds)")
    suspend fun deleteRunRows(runIds: List<String>)

    @Query("DELETE FROM runs WHERE id = :runId")
    suspend fun deleteRunRow(runId: String): Int

    @Transaction
    suspend fun deleteRun(runId: String): Int {
        val later = getRunCascadeIds(runId) - runId
        getRunCascadeMessageIds(runId).forEach { removeSemanticSource(it) }
        later.chunked(900).forEach { unlinkRuns(it) }
        later.chunked(900).forEach { deleteRunRows(it) }
        return deleteRunRow(runId)
    }

    @Query("DELETE FROM conversations WHERE id = :conversationId")
    suspend fun deleteConversationRow(conversationId: String)

    @Transaction
    suspend fun deleteConversation(conversationId: String) {
        deleteEmbeddingsByConversation(conversationId)
        unlinkConversationRuns(conversationId)
        deleteConversationRow(conversationId)
        markSemanticModelsPending(System.currentTimeMillis())
    }

    @Query("DELETE FROM conversations")
    suspend fun deleteAllConversationRows()

    // Until a statement ends, Android keeps the old content of everything it changes in memory. A single
    // statement for all chats therefore needs as much memory as the whole database.
    @Query("DELETE FROM embeddings WHERE rowid IN (SELECT rowid FROM embeddings LIMIT :limit)")
    suspend fun deleteSomeEmbeddingRows(limit: Int = DELETE_BATCH): Int

    @Query("DELETE FROM messages WHERE rowid IN (SELECT rowid FROM messages LIMIT :limit)")
    suspend fun deleteSomeMessageRows(limit: Int = DELETE_BATCH): Int

    @Query("SELECT COUNT(*) FROM messages")
    suspend fun countMessageRows(): Int

    @Transaction
    suspend fun deleteAllConversations() {
        while (deleteSomeEmbeddingRows() > 0) Unit
        deleteAllEmbeddings()
        while (deleteSomeMessageRows() > 0) Unit
        unlinkAllRuns()
        deleteAllConversationRows()
        advanceLegacyMetadata(null, true)
        markSemanticModelsPending(System.currentTimeMillis())
    }
}
