package com.newoether.agora.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Whether an answer goes on by itself after the output limit, or when the AI only announced its next step. */
class KeepGoingStore(private val store: DataStore<Preferences>) {
    val enabled: Flow<Boolean> = store.data.map { it[KEEP_GOING] ?: true }

    suspend fun save(on: Boolean) { store.edit { it[KEEP_GOING] = on } }

    private companion object { val KEEP_GOING = booleanPreferencesKey("keep_going") }
}
