package com.newoether.agora.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.newoether.agora.model.ContextBudget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put

/** How much of a chat is sent, and how it is compacted. Part of [SettingsManager]. */
interface ContextSettings {
    val dataStore: DataStore<Preferences>

    val maxContextWindow: Flow<Int> get() = dataStore.data.map { preferences ->
        ContextBudget.normalize(preferences[CONTEXT_TOKEN_BUDGET]?.toIntOrNull() ?: preferences[MAX_CONTEXT_WINDOW]?.toIntOrNull())
    }
    val visualizeContextRollout: Flow<Boolean> get() = dataStore.data.map { it[VISUALIZE_CONTEXT_ROLLOUT] ?: false }
    val contextCompactEnabled: Flow<Boolean> get() = dataStore.data.map {
        it[CONTEXT_COMPACT_ENABLED] ?: DEFAULT_CONTEXT_COMPACT_ENABLED
    }
    val contextCompactModel: Flow<String?> get() = dataStore.data.map { it[CONTEXT_COMPACT_MODEL] }
    val contextCompactPrompt: Flow<String> get() = dataStore.data.map { pref ->
        pref[CONTEXT_COMPACT_PROMPT]?.takeIf { it.isNotBlank() } ?: BuiltInPrompts.CONTEXT_COMPACT_SYSTEM
    }
    val contextCompactRetainCount: Flow<Int> get() = dataStore.data.map {
        it[CONTEXT_COMPACT_RETAIN_COUNT] ?: DEFAULT_CONTEXT_COMPACT_RETAIN_COUNT
    }
    val contextCompactPreserveSystemPrompt: Flow<Boolean> get() = dataStore.data.map {
        it[CONTEXT_COMPACT_PRESERVE_SYSTEM_PROMPT]
            ?: DEFAULT_CONTEXT_COMPACT_PRESERVE_SYSTEM_PROMPT
    }
    val contextCompactThresholdPercent: Flow<Int> get() = dataStore.data.map {
        it[CONTEXT_COMPACT_THRESHOLD_PERCENT]
            ?.takeIf(CONTEXT_COMPACT_THRESHOLD_PERCENT_RANGE::contains)
            ?: DEFAULT_CONTEXT_COMPACT_THRESHOLD_PERCENT
    }

    /** Null if the user never chose one. */
    val chosenCompactThreshold: Flow<Int?> get() = dataStore.data.map { it[CONTEXT_COMPACT_THRESHOLD_PERCENT]?.takeIf(CONTEXT_COMPACT_THRESHOLD_PERCENT_RANGE::contains) }

    suspend fun chooseCompactThreshold(percent: Int?) {
        if (percent != null) saveContextCompactThresholdPercent(percent) else dataStore.edit { it.remove(CONTEXT_COMPACT_THRESHOLD_PERCENT) }
    }

    suspend fun saveMaxContextWindow(window: Int) {
        dataStore.edit {
            it[CONTEXT_TOKEN_BUDGET] = ContextBudget.normalize(window).toString()
        }
    }
    suspend fun saveVisualizeContextRollout(enabled: Boolean) {
        dataStore.edit { it[VISUALIZE_CONTEXT_ROLLOUT] = enabled }
    }
    suspend fun saveContextCompactEnabled(enabled: Boolean) {
        dataStore.edit { it[CONTEXT_COMPACT_ENABLED] = enabled }
    }
    suspend fun saveContextCompactModel(model: String?) {
        dataStore.edit { prefs ->
            if (model == null) prefs.remove(CONTEXT_COMPACT_MODEL) else prefs[CONTEXT_COMPACT_MODEL] = model
        }
    }
    suspend fun saveContextCompactPrompt(prompt: String) {
        dataStore.edit { prefs ->
            if (prompt.isBlank()) prefs.remove(CONTEXT_COMPACT_PROMPT) else prefs[CONTEXT_COMPACT_PROMPT] = prompt
        }
    }
    suspend fun saveContextCompactRetainCount(count: Int) {
        require(count >= 0)
        dataStore.edit { it[CONTEXT_COMPACT_RETAIN_COUNT] = count }
    }
    suspend fun saveContextCompactPreserveSystemPrompt(enabled: Boolean) {
        dataStore.edit { it[CONTEXT_COMPACT_PRESERVE_SYSTEM_PROMPT] = enabled }
    }
    suspend fun saveContextCompactThresholdPercent(percent: Int) {
        require(percent in CONTEXT_COMPACT_THRESHOLD_PERCENT_RANGE)
        dataStore.edit { it[CONTEXT_COMPACT_THRESHOLD_PERCENT] = percent }
    }
}

/** The same for the screens: they do not wait for the store. Part of `SettingsRepository`. */
interface ContextSetters {
    val settingsManager: SettingsManager
    val scope: CoroutineScope

    // ── Simple setting toggles ────────────────────────────────
    fun setMaxContextWindow(window: Int) = scope.launch { settingsManager.saveMaxContextWindow(window) }
    fun setVisualizeContextRollout(enabled: Boolean) = scope.launch { settingsManager.saveVisualizeContextRollout(enabled) }
    fun setContextCompactEnabled(enabled: Boolean) = scope.launch { settingsManager.saveContextCompactEnabled(enabled) }
    fun setContextCompactModel(model: String?) = scope.launch { settingsManager.saveContextCompactModel(model) }
    fun setContextCompactPrompt(prompt: String) = scope.launch { settingsManager.saveContextCompactPrompt(prompt) }
    fun setContextCompactRetainCount(count: Int) = scope.launch { settingsManager.saveContextCompactRetainCount(count) }
    fun setContextCompactPreserveSystemPrompt(enabled: Boolean) =
        scope.launch { settingsManager.saveContextCompactPreserveSystemPrompt(enabled) }
    fun setContextCompactThresholdPercent(percent: Int) = scope.launch {
        settingsManager.saveContextCompactThresholdPercent(percent)
    }
}

internal suspend fun JsonObjectBuilder.putContext(sm: SettingsManager) {
    put("contextTokenBudget", JsonPrimitive(sm.maxContextWindow.first()))
    put("visualizeContextRollout", JsonPrimitive(sm.visualizeContextRollout.first()))
    put("contextCompactEnabled", JsonPrimitive(sm.contextCompactEnabled.first()))
    putNullableString("contextCompactModel", sm.contextCompactModel.first())
    put("contextCompactPrompt", JsonPrimitive(sm.contextCompactPrompt.first()))
    put("contextCompactRetainCount", JsonPrimitive(sm.contextCompactRetainCount.first()))
    put(
        "contextCompactPreserveSystemPrompt",
        JsonPrimitive(sm.contextCompactPreserveSystemPrompt.first()),
    )
    put("contextCompactThresholdPercent", JsonPrimitive(sm.contextCompactThresholdPercent.first()))
}

internal suspend fun SettingsImport.restoreContext() {
    (obj.int("contextTokenBudget") ?: obj.int("maxContextWindow"))
        ?.let { sm.saveMaxContextWindow(it) }
    obj.boolean("visualizeContextRollout")?.let { sm.saveVisualizeContextRollout(it) }
    obj.boolean("contextCompactEnabled")?.let { sm.saveContextCompactEnabled(it) }
    if (obj.containsKey("contextCompactModel")) {
        sm.saveContextCompactModel(obj.nullableString("contextCompactModel")?.let(remapModel))
    }
    obj.string("contextCompactPrompt")?.let { sm.saveContextCompactPrompt(noirNames(it)) }
    obj.int("contextCompactRetainCount")?.takeIf { it >= 0 }?.let { sm.saveContextCompactRetainCount(it) }
    obj.boolean("contextCompactPreserveSystemPrompt")?.let {
        sm.saveContextCompactPreserveSystemPrompt(it)
    }
    importedContextCompactThresholdPercent(
        obj.int("contextCompactThresholdPercent"),
    )?.let { sm.saveContextCompactThresholdPercent(it) }
}
