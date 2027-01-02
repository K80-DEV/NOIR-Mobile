package com.newoether.agora.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.newoether.agora.viewmodel.work.WorkOptions
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** What NOIR looks at while the AI changes files, and the user's own rules for that. */
class WorkChecksStore(private val store: DataStore<Preferences>) {
    val options: Flow<WorkOptions> = store.data.map(::read)

    suspend fun change(change: (WorkOptions) -> WorkOptions) {
        store.edit { it[WORK_CHECKS] = json.encodeToString(change(read(it))) }
    }

    private fun read(stored: Preferences): WorkOptions =
        stored[WORK_CHECKS]?.let { runCatching { json.decodeFromString<WorkOptions>(it) }.getOrNull() } ?: WorkOptions()

    private companion object {
        val WORK_CHECKS = stringPreferencesKey("work_checks")
        val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
    }
}
