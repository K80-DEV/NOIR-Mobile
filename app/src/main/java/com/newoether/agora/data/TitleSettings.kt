package com.newoether.agora.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put

/** Titles of chats. Part of [SettingsManager]. */
interface TitleSettings {
    val dataStore: DataStore<Preferences>

    val titleGenerationEnabled: Flow<Boolean> get() = dataStore.data.map { it[TITLE_GENERATION_ENABLED] ?: true }
    val titleGenerationModel: Flow<String?> get() = dataStore.data.map { it[TITLE_GENERATION_MODEL] }
    val titleGenerationPrompt: Flow<String> get() = dataStore.data.map { pref ->
        pref[TITLE_GENERATION_PROMPT]?.takeIf { it.isNotBlank() } ?: BuiltInPrompts.TITLE_GENERATION_SYSTEM
    }
    val titleGenerationNotificationsEnabled: Flow<Boolean> get() = dataStore.data.map { it[TITLE_GENERATION_NOTIFICATIONS_ENABLED] ?: false }

    suspend fun saveTitleGenerationEnabled(enabled: Boolean) {
        dataStore.edit { it[TITLE_GENERATION_ENABLED] = enabled }
    }
    suspend fun saveTitleGenerationNotificationsEnabled(enabled: Boolean) {
        dataStore.edit { it[TITLE_GENERATION_NOTIFICATIONS_ENABLED] = enabled }
    }
    suspend fun saveTitleGenerationModel(model: String?) {
        dataStore.edit {
            if (model == null) it.remove(TITLE_GENERATION_MODEL)
            else it[TITLE_GENERATION_MODEL] = model
        }
    }
    suspend fun saveTitleGenerationPrompt(prompt: String) {
        dataStore.edit {
            if (prompt.isBlank()) it.remove(TITLE_GENERATION_PROMPT)
            else it[TITLE_GENERATION_PROMPT] = prompt
        }
    }
}

/** The same for the screens: they do not wait for the store. Part of `SettingsRepository`. */
interface TitleSetters {
    val settingsManager: SettingsManager
    val scope: CoroutineScope

    fun setTitleGenerationEnabled(enabled: Boolean) = scope.launch { settingsManager.saveTitleGenerationEnabled(enabled) }
    fun setTitleGenerationNotificationsEnabled(enabled: Boolean) = scope.launch { settingsManager.saveTitleGenerationNotificationsEnabled(enabled) }
    fun setTitleGenerationModel(model: String?) = scope.launch { settingsManager.saveTitleGenerationModel(model) }
    fun setTitleGenerationPrompt(prompt: String) = scope.launch { settingsManager.saveTitleGenerationPrompt(prompt) }
}

internal suspend fun JsonObjectBuilder.putTitle(sm: SettingsManager) {
    put("titleGenerationEnabled", JsonPrimitive(sm.titleGenerationEnabled.first()))
    putNullableString("titleGenerationModel", sm.titleGenerationModel.first())
    put("titleGenerationPrompt", JsonPrimitive(sm.titleGenerationPrompt.first()))
    put(
        "titleGenerationNotificationsEnabled",
        JsonPrimitive(sm.titleGenerationNotificationsEnabled.first()),
    )
}

internal suspend fun SettingsImport.restoreTitle() {
    obj.boolean("titleGenerationEnabled")?.let { sm.saveTitleGenerationEnabled(it) }
    if (obj.containsKey("titleGenerationModel")) {
        sm.saveTitleGenerationModel(obj.nullableString("titleGenerationModel")?.let(remapModel))
    }
    obj.string("titleGenerationPrompt")?.let { sm.saveTitleGenerationPrompt(noirNames(it)) }
    obj.boolean("titleGenerationNotificationsEnabled")?.let {
        sm.saveTitleGenerationNotificationsEnabled(it)
    }
}
