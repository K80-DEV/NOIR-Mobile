package com.newoether.agora.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Whether the list of chats stays beside the chat on a wide screen. */
class ChatListStore(private val store: DataStore<Preferences>) {
    val open: Flow<Boolean> = store.data.map { it[OPEN] ?: true }

    suspend fun save(open: Boolean) { store.edit { it[OPEN] = open } }

    private companion object { val OPEN = booleanPreferencesKey("chat_list_open") }
}
