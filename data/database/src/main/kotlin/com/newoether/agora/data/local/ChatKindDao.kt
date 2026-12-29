package com.newoether.agora.data.local

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * Whether a chat belongs to the phone's assistant. A chat without a row is an ordinary one. The row is apart from the chat
 * because it can arrive from the NOIR server first, and because every sync writes the chat anew.
 */
@Entity(tableName = "chat_kinds")
data class ChatKind(
    @PrimaryKey val conversationId: String,
    val assistant: Boolean,
    val changedAt: Long,
    /** The NOIR server does not have this yet. */
    val unsent: Boolean = true,
)

@Dao
interface ChatKindDao {
    @Query("SELECT conversationId FROM chat_kinds WHERE assistant = 1")
    fun observeAssistant(): Flow<List<String>>

    @Query("SELECT EXISTS(SELECT 1 FROM chat_kinds WHERE conversationId = :id AND assistant = 1)")
    suspend fun isAssistant(id: String): Boolean

    @Query("SELECT EXISTS(SELECT 1 FROM chat_kinds k JOIN conversations c ON c.id = k.conversationId WHERE k.assistant = 1)")
    suspend fun hasAssistant(): Boolean

    @Query("SELECT c.* FROM conversations c JOIN chat_kinds k ON k.conversationId = c.id WHERE k.assistant = 1 AND c.lastUpdated < :before")
    suspend fun assistantBefore(before: Long): List<ChatEntity>

    @Query("SELECT * FROM chat_kinds")
    suspend fun all(): List<ChatKind>

    @Query("SELECT * FROM chat_kinds WHERE conversationId IN (:ids)")
    suspend fun get(ids: List<String>): List<ChatKind>

    @Upsert
    suspend fun put(rows: List<ChatKind>)
}
