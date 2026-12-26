package com.newoether.agora.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** An ordered list of model IDs in one column or preference. A deleted model can leave a null behind. */
internal fun decodeModelList(saved: String?): List<String> =
    saved?.let { runCatching { Json.decodeFromString<List<String?>>(it) }.getOrNull() }.orEmpty()
        .filterNotNull().filter(String::isNotBlank).distinct()

internal fun encodeModelList(models: List<String>): String = Json.encodeToString(models.distinct())

/** Renames the listed models everywhere, or drops those for which [change] returns null. */
internal fun MutablePreferences.changeBackupModels(change: (String) -> String?) {
    listOf(TASK_BACKUP_MODELS, CHAT_BACKUP_MODELS).forEach { key ->
        this[key]?.let { this[key] = encodeModelList(decodeModelList(it).mapNotNull(change)) }
    }
    changeModelLimits(change)
}

/** The backup models for every task that has no list of its own. */
class TaskBackupStore(private val store: DataStore<Preferences>) {
    val models: Flow<List<String>> = store.data.map { decodeModelList(it[TASK_BACKUP_MODELS]) }

    /** The user agreed that a cloud model may take over from a local one. */
    val cloudAllowed: Flow<Boolean> = store.data.map { it[TASK_CLOUD_BACKUPS] == true }

    suspend fun save(models: List<String>) { store.edit { it[TASK_BACKUP_MODELS] = encodeModelList(models) } }

    suspend fun allowCloud() { store.edit { it[TASK_CLOUD_BACKUPS] = true } }
}
