package com.newoether.agora.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable

/** The backup models of all chats, and when a chat goes back to its own model: whichever comes first. */
@Serializable
data class ChatBackupSettings(
    val models: List<String> = emptyList(),
    val retryCalls: Int = RETRY_CALLS,
    val retryMinutes: Int = RETRY_MINUTES,
) {
    companion object {
        const val RETRY_CALLS = 10
        const val RETRY_MINUTES = 5
    }
}

class ChatBackupStore(private val store: DataStore<Preferences>) {
    val settings: Flow<ChatBackupSettings> = store.data.map {
        ChatBackupSettings(
            decodeModelList(it[CHAT_BACKUP_MODELS]),
            (it[CHAT_BACKUP_CALLS] ?: ChatBackupSettings.RETRY_CALLS).coerceAtLeast(1),
            (it[CHAT_BACKUP_MINUTES] ?: ChatBackupSettings.RETRY_MINUTES).coerceAtLeast(1),
        )
    }

    /** The user agreed that a cloud model may take over a chat from a local one. */
    val cloudAllowed: Flow<Boolean> = store.data.map { it[CHAT_CLOUD_BACKUPS] == true }

    suspend fun save(settings: ChatBackupSettings) {
        store.edit {
            it[CHAT_BACKUP_MODELS] = encodeModelList(settings.models)
            it[CHAT_BACKUP_CALLS] = settings.retryCalls
            it[CHAT_BACKUP_MINUTES] = settings.retryMinutes
        }
    }

    suspend fun allowCloud(allowed: Boolean) { store.edit { it[CHAT_CLOUD_BACKUPS] = allowed } }
}
