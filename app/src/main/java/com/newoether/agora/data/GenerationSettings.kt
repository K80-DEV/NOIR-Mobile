package com.newoether.agora.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.newoether.agora.model.OpenAiServiceTiers
import com.newoether.agora.model.ThinkingLevels
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put

/** What a request asks of the model. Part of [SettingsManager]. */
interface GenerationSettings {
    val dataStore: DataStore<Preferences>

    val codeExecutionEnabled: Flow<Boolean> get() = dataStore.data.map { it[CODE_EXECUTION_ENABLED] ?: false }
    val googleSearchEnabled: Flow<Boolean> get() = dataStore.data.map { it[GOOGLE_SEARCH_ENABLED] ?: false }
    val thinkingEnabled: Flow<Boolean> get() = dataStore.data.map { it[THINKING_ENABLED] ?: true }
    val thinkingLevel: Flow<String> get() = dataStore.data.map { ThinkingLevels.normalize(it[THINKING_LEVEL]) }
    val thinkingBudgetEnabled: Flow<Boolean> get() = dataStore.data.map { pref ->
        pref[THINKING_BUDGET_ENABLED] ?: (ThinkingLevels.legacyBudgetTokens(pref[THINKING_LEVEL]) != null)
    }
    val thinkingBudgetTokens: Flow<Int> get() = dataStore.data.map { pref ->
        pref[THINKING_BUDGET_TOKENS]
            ?: ThinkingLevels.legacyBudgetTokens(pref[THINKING_LEVEL])
            ?: ThinkingLevels.DefaultBudgetTokens
    }
    val openAiServiceTierEnabled: Flow<Boolean> get() =
        dataStore.data.map { it[OPENAI_SERVICE_TIER_ENABLED] ?: false }
    val openAiServiceTier: Flow<String> get() = dataStore.data.map { pref ->
        OpenAiServiceTiers.normalize(pref[OPENAI_SERVICE_TIER])
    }
    val openAiResponsesApiEnabled: Flow<Boolean> get() = dataStore.data.map { it[OPENAI_RESPONSES_API_ENABLED] ?: false }
    val replayReasoningInHistory: Flow<Boolean> get() = dataStore.data.map { it[REPLAY_REASONING_IN_HISTORY] ?: false }
    val defaultTemperature: Flow<Float?> get() = dataStore.data.map { it[DEFAULT_TEMPERATURE]?.toFloatOrNull() }
    val defaultMaxTokens: Flow<Int?> get() = dataStore.data.map { it[DEFAULT_MAX_TOKENS] }
    val defaultTopP: Flow<Float?> get() = dataStore.data.map { it[DEFAULT_TOP_P]?.toFloatOrNull() }
    val defaultFrequencyPenalty: Flow<Float?> get() = dataStore.data.map { it[DEFAULT_FREQUENCY_PENALTY]?.toFloatOrNull() }
    val defaultPresencePenalty: Flow<Float?> get() = dataStore.data.map { it[DEFAULT_PRESENCE_PENALTY]?.toFloatOrNull() }

    suspend fun saveCodeExecutionEnabled(enabled: Boolean) {
        dataStore.edit { it[CODE_EXECUTION_ENABLED] = enabled }
    }
    suspend fun saveGoogleSearchEnabled(enabled: Boolean) {
        dataStore.edit { it[GOOGLE_SEARCH_ENABLED] = enabled }
    }
    suspend fun saveThinkingEnabled(enabled: Boolean) {
        dataStore.edit { it[THINKING_ENABLED] = enabled }
    }
    suspend fun saveThinkingLevel(level: String) {
        dataStore.edit { it[THINKING_LEVEL] = ThinkingLevels.normalize(level) }
    }
    suspend fun saveThinkingBudgetEnabled(enabled: Boolean) {
        dataStore.edit { it[THINKING_BUDGET_ENABLED] = enabled }
    }
    suspend fun saveThinkingBudgetTokens(tokens: Int) {
        dataStore.edit { it[THINKING_BUDGET_TOKENS] = tokens.coerceAtLeast(1) }
    }
    suspend fun saveOpenAiServiceTierEnabled(enabled: Boolean) {
        dataStore.edit { it[OPENAI_SERVICE_TIER_ENABLED] = enabled }
    }
    suspend fun saveOpenAiServiceTier(tier: String) {
        dataStore.edit {
            it[OPENAI_SERVICE_TIER] = OpenAiServiceTiers.normalize(tier)
        }
    }
    suspend fun saveOpenAiResponsesApiEnabled(enabled: Boolean) {
        dataStore.edit { it[OPENAI_RESPONSES_API_ENABLED] = enabled }
    }
    suspend fun saveDefaultTemperature(value: Float?) {
        dataStore.edit { prefs ->
            if (value == null) prefs.remove(DEFAULT_TEMPERATURE) else prefs[DEFAULT_TEMPERATURE] = value.toString()
        }
    }
    suspend fun saveDefaultMaxTokens(value: Int?) {
        dataStore.edit { prefs ->
            if (value == null) prefs.remove(DEFAULT_MAX_TOKENS) else prefs[DEFAULT_MAX_TOKENS] = value
        }
    }
    suspend fun saveDefaultTopP(value: Float?) {
        dataStore.edit { prefs ->
            if (value == null) prefs.remove(DEFAULT_TOP_P) else prefs[DEFAULT_TOP_P] = value.toString()
        }
    }
    suspend fun saveDefaultFrequencyPenalty(value: Float?) {
        dataStore.edit { prefs ->
            if (value == null) prefs.remove(DEFAULT_FREQUENCY_PENALTY) else prefs[DEFAULT_FREQUENCY_PENALTY] = value.toString()
        }
    }
    suspend fun saveDefaultPresencePenalty(value: Float?) {
        dataStore.edit { prefs ->
            if (value == null) prefs.remove(DEFAULT_PRESENCE_PENALTY) else prefs[DEFAULT_PRESENCE_PENALTY] = value.toString()
        }
    }
    suspend fun saveReplayReasoningInHistory(enabled: Boolean) =
        dataStore.edit { it[REPLAY_REASONING_IN_HISTORY] = enabled }
}

/** The same for the screens: they do not wait for the store. Part of `SettingsRepository`. */
interface GenerationSetters {
    val settingsManager: SettingsManager
    val scope: CoroutineScope

    fun setThinkingEnabled(enabled: Boolean) = scope.launch { settingsManager.saveThinkingEnabled(enabled) }
    fun setReplayReasoningInHistory(enabled: Boolean) =
        scope.launch { settingsManager.saveReplayReasoningInHistory(enabled) }
    fun setThinkingLevel(level: String) = scope.launch { settingsManager.saveThinkingLevel(level) }
    fun setThinkingBudgetEnabled(enabled: Boolean) = scope.launch { settingsManager.saveThinkingBudgetEnabled(enabled) }
    fun setThinkingBudgetTokens(tokens: Int) = scope.launch { settingsManager.saveThinkingBudgetTokens(tokens) }
    fun setOpenAiServiceTierEnabled(enabled: Boolean) = scope.launch { settingsManager.saveOpenAiServiceTierEnabled(enabled) }
    fun setOpenAiServiceTier(tier: String) =
        scope.launch { settingsManager.saveOpenAiServiceTier(tier) }
    fun setOpenAiResponsesApiEnabled(enabled: Boolean) =
        scope.launch { settingsManager.saveOpenAiResponsesApiEnabled(enabled) }
    fun setDefaultTemperature(v: Float?) = scope.launch { settingsManager.saveDefaultTemperature(v) }
    fun setDefaultMaxTokens(v: Int?) = scope.launch { settingsManager.saveDefaultMaxTokens(v) }
    fun setDefaultTopP(v: Float?) = scope.launch { settingsManager.saveDefaultTopP(v) }
    fun setDefaultFrequencyPenalty(v: Float?) = scope.launch { settingsManager.saveDefaultFrequencyPenalty(v) }
    fun setDefaultPresencePenalty(v: Float?) = scope.launch { settingsManager.saveDefaultPresencePenalty(v) }
}

internal suspend fun JsonObjectBuilder.putGeneration(sm: SettingsManager) {
    put("codeExecutionEnabled", JsonPrimitive(sm.codeExecutionEnabled.first()))
    put("googleSearchEnabled", JsonPrimitive(sm.googleSearchEnabled.first()))
    put("thinkingEnabled", JsonPrimitive(sm.thinkingEnabled.first()))
    put("thinkingLevel", JsonPrimitive(sm.thinkingLevel.first()))
    put("thinkingBudgetEnabled", JsonPrimitive(sm.thinkingBudgetEnabled.first()))
    put("thinkingBudgetTokens", JsonPrimitive(sm.thinkingBudgetTokens.first()))
    put("openAiServiceTierEnabled", JsonPrimitive(sm.openAiServiceTierEnabled.first()))
    put("openAiServiceTier", JsonPrimitive(sm.openAiServiceTier.first()))
    put("openAiResponsesApiEnabled", JsonPrimitive(sm.openAiResponsesApiEnabled.first()))
    putNullableFloat("defaultTemperature", sm.defaultTemperature.first())
    putNullableInt("defaultMaxTokens", sm.defaultMaxTokens.first())
    putNullableFloat("defaultTopP", sm.defaultTopP.first())
    putNullableFloat("defaultFrequencyPenalty", sm.defaultFrequencyPenalty.first())
    putNullableFloat("defaultPresencePenalty", sm.defaultPresencePenalty.first())
}

internal suspend fun SettingsImport.restoreGeneration() {
    obj.boolean("codeExecutionEnabled")?.let { sm.saveCodeExecutionEnabled(it) }
    obj.boolean("googleSearchEnabled")?.let { sm.saveGoogleSearchEnabled(it) }
    obj.boolean("thinkingEnabled")?.let { sm.saveThinkingEnabled(it) }
    obj.string("thinkingLevel")?.let { level ->
        val legacyBudgetTokens = ThinkingLevels.legacyBudgetTokens(level)
        sm.saveThinkingLevel(ThinkingLevels.normalize(level))
        if (!obj.containsKey("thinkingBudgetEnabled") && legacyBudgetTokens != null) {
            sm.saveThinkingBudgetEnabled(true)
        }
        if (!obj.containsKey("thinkingBudgetTokens") && legacyBudgetTokens != null) {
            sm.saveThinkingBudgetTokens(legacyBudgetTokens)
        }
    }
    obj.boolean("thinkingBudgetEnabled")?.let { sm.saveThinkingBudgetEnabled(it) }
    obj.int("thinkingBudgetTokens")?.let { sm.saveThinkingBudgetTokens(it) }
    obj.boolean("openAiServiceTierEnabled")?.let { sm.saveOpenAiServiceTierEnabled(it) }
    obj.string("openAiServiceTier")?.let {
        sm.saveOpenAiServiceTier(OpenAiServiceTiers.normalize(it))
    }
    obj.boolean("openAiResponsesApiEnabled")?.let {
        sm.saveOpenAiResponsesApiEnabled(it)
    }
    if (obj.containsKey("defaultTemperature")) {
        sm.saveDefaultTemperature(obj.float("defaultTemperature"))
    }
    if (obj.containsKey("defaultMaxTokens")) {
        sm.saveDefaultMaxTokens(obj.int("defaultMaxTokens"))
    }
    if (obj.containsKey("defaultTopP")) {
        sm.saveDefaultTopP(obj.float("defaultTopP"))
    }
    if (obj.containsKey("defaultFrequencyPenalty")) {
        sm.saveDefaultFrequencyPenalty(obj.float("defaultFrequencyPenalty"))
    }
    if (obj.containsKey("defaultPresencePenalty")) {
        sm.saveDefaultPresencePenalty(obj.float("defaultPresencePenalty"))
    }
}
