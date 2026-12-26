package com.newoether.agora.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** What one chat does differently from the settings. */
@Serializable
data class NotebookChoice(val on: Boolean? = null, val tools: Int? = null, val thinking: Int? = null) {
    val isEmpty get() = on == null && tools == null && thinking == null

    fun over(settings: NotebookSettings) =
        settings.copy(on = on ?: settings.on, tools = tools ?: settings.tools, thinking = thinking ?: settings.thinking).checked()
}

internal val NOTEBOOK = stringPreferencesKey("chat_notebook")
private val NOTEBOOK_CHATS = stringPreferencesKey("chat_notebook_chats")

class NotebookStore(private val store: DataStore<Preferences>) {
    val settings: Flow<NotebookSettings> = store.data.map(::read)

    fun choice(conversationId: String): Flow<NotebookChoice> = store.data.map { chats(it)[conversationId] ?: NotebookChoice() }

    suspend fun of(conversationId: String): NotebookSettings = store.data.first().let { (chats(it)[conversationId] ?: NotebookChoice()).over(read(it)) }

    suspend fun change(change: (NotebookSettings) -> NotebookSettings) {
        store.edit { it[NOTEBOOK] = json.encodeToString(change(read(it)).checked()) }
    }

    suspend fun choose(conversationId: String, choice: NotebookChoice) {
        store.edit {
            val others = chats(it) - conversationId
            // The oldest ones go, or deleted chats would pile up for ever.
            it[NOTEBOOK_CHATS] = json.encodeToString((if (choice.isEmpty) others else others + (conversationId to choice)).entries.toList().takeLast(500).associate { e -> e.key to e.value })
        }
    }

    private fun read(stored: Preferences) =
        stored[NOTEBOOK]?.let { runCatching { json.decodeFromString<NotebookSettings>(it).checked() }.getOrNull() } ?: NotebookSettings()

    private fun chats(stored: Preferences): Map<String, NotebookChoice> =
        stored[NOTEBOOK_CHATS]?.let { runCatching { json.decodeFromString<Map<String, NotebookChoice>>(it) }.getOrNull() }.orEmpty()

    private companion object { val json = Json { ignoreUnknownKeys = true } }
}
