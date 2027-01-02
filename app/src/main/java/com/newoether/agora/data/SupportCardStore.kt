package com.newoether.agora.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Whether a new chat may show how to support NOIR. Off for good once the user closed it. */
class SupportCardStore(private val store: DataStore<Preferences>) {
    val wanted: Flow<Boolean> = store.data.map { it[SUPPORT_CARD] ?: true }

    suspend fun save(on: Boolean) { store.edit { it[SUPPORT_CARD] = on } }

    private companion object { val SUPPORT_CARD = booleanPreferencesKey("support_card") }
}
