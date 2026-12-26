package com.newoether.agora.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put

/** Memories, skills, older chats and the search in them. Part of [SettingsManager]. */
interface MemoryAndSearchSettings {
    val dataStore: DataStore<Preferences>

    val accessPastConversations: Flow<Boolean> get() = dataStore.data.map { it[ACCESS_PAST_CONVERSATIONS] ?: true }
    val accessSavedMemories: Flow<Boolean> get() = dataStore.data.map { it[ACCESS_SAVED_MEMORIES] ?: true }
    val accessActiveMemory: Flow<Boolean> get() = dataStore.data.map { it[ACCESS_ACTIVE_MEMORY] ?: true }
    val accessSkills: Flow<Boolean> get() = dataStore.data.map { it[ACCESS_SKILLS] ?: false }
    /** Modify access follows the legacy single access_skills value until explicitly set. */
    val accessSkillsModify: Flow<Boolean> get() = dataStore.data.map { pref ->
        pref[ACCESS_SKILLS_MODIFY] ?: pref[ACCESS_SKILLS] ?: false
    }
    val ragSearchEnabled: Flow<Boolean> get() = dataStore.data.map { it[RAG_SEARCH_ENABLED] ?: false }
    val modelSearchMethod: Flow<String> get() = dataStore.data.map { it[MODEL_SEARCH_METHOD] ?: "keyword" }
    val manualSearchMethod: Flow<String> get() = dataStore.data.map { it[MANUAL_SEARCH_METHOD] ?: "keyword" }
    val embeddingModels: Flow<List<EmbeddingModelConfig>> get() = dataStore.data.map { pref ->
        val jsonStr = pref[EMBEDDING_MODELS_JSON] ?: "[]"
        try { settingsJson.decodeFromString<List<EmbeddingModelConfig>>(jsonStr) } catch (e: Exception) { emptyList() }
    }
    val activeEmbeddingModelId: Flow<String> get() = dataStore.data.map { it[ACTIVE_EMBEDDING_MODEL_ID] ?: "" }
    val searchContextWindow: Flow<Int> get() = dataStore.data.map { it[SEARCH_CONTEXT_WINDOW] ?: 8 }
    val searchMatchLimit: Flow<Int> get() = dataStore.data.map { it[SEARCH_MATCH_LIMIT] ?: 10 }
    val ragThreshold: Flow<Float> get() = dataStore.data.map { it[RAG_THRESHOLD]?.toFloatOrNull() ?: 0.5f }
    val autoCacheEnabled: Flow<Boolean> get() = dataStore.data.map { it[AUTO_CACHE_ENABLED] ?: true }
    val showUncachedNotification: Flow<Boolean> get() = dataStore.data.map { it[SHOW_UNCACHED_NOTIFICATION] ?: true }

    suspend fun saveAccessPastConversations(enabled: Boolean) {
        dataStore.edit { it[ACCESS_PAST_CONVERSATIONS] = enabled }
    }
    suspend fun saveAccessSavedMemories(enabled: Boolean) {
        dataStore.edit { it[ACCESS_SAVED_MEMORIES] = enabled }
    }
    suspend fun saveAccessActiveMemory(enabled: Boolean) {
        dataStore.edit { it[ACCESS_ACTIVE_MEMORY] = enabled }
    }
    suspend fun saveAccessSkills(enabled: Boolean) {
        dataStore.edit { it[ACCESS_SKILLS] = enabled }
    }
    suspend fun saveAccessSkillsModify(enabled: Boolean) {
        dataStore.edit { it[ACCESS_SKILLS_MODIFY] = enabled }
    }
    suspend fun saveRagSearchEnabled(enabled: Boolean) {
        dataStore.edit { it[RAG_SEARCH_ENABLED] = enabled }
    }
    suspend fun saveAutoCacheEnabled(enabled: Boolean) {
        dataStore.edit { it[AUTO_CACHE_ENABLED] = enabled }
    }
    suspend fun saveShowUncachedNotification(enabled: Boolean) {
        dataStore.edit { it[SHOW_UNCACHED_NOTIFICATION] = enabled }
    }
    suspend fun saveModelSearchMethod(method: String) { dataStore.edit { it[MODEL_SEARCH_METHOD] = method } }
    suspend fun saveManualSearchMethod(method: String) { dataStore.edit { it[MANUAL_SEARCH_METHOD] = method } }
    suspend fun saveEmbeddingModels(models: List<EmbeddingModelConfig>) {
        dataStore.edit { it[EMBEDDING_MODELS_JSON] = settingsJson.encodeToString(models) }
    }
    suspend fun setActiveEmbeddingModelId(id: String) {
        dataStore.edit { it[ACTIVE_EMBEDDING_MODEL_ID] = id }
    }
    suspend fun saveSearchMatchLimit(n: Int) {
        dataStore.edit { it[SEARCH_MATCH_LIMIT] = n }
    }
    suspend fun saveSearchContextWindow(n: Int) {
        dataStore.edit { it[SEARCH_CONTEXT_WINDOW] = n }
    }
    suspend fun saveRagThreshold(threshold: Float) {
        dataStore.edit { it[RAG_THRESHOLD] = threshold.toString() }
    }
}

/** The same for the screens: they do not wait for the store. Part of `SettingsRepository`. */
interface MemoryAndSearchSetters {
    val settingsManager: SettingsManager
    val scope: CoroutineScope

    fun setAccessPastConversations(enabled: Boolean) = scope.launch { settingsManager.saveAccessPastConversations(enabled) }
    fun setAccessSavedMemories(enabled: Boolean) = scope.launch { settingsManager.saveAccessSavedMemories(enabled) }
    fun setAccessActiveMemory(enabled: Boolean) = scope.launch { settingsManager.saveAccessActiveMemory(enabled) }
    fun setAccessSkills(enabled: Boolean) = scope.launch { settingsManager.saveAccessSkills(enabled) }
    fun setAccessSkillsModify(enabled: Boolean) = scope.launch { settingsManager.saveAccessSkillsModify(enabled) }
    fun setRagSearchEnabled(enabled: Boolean) = scope.launch { settingsManager.saveRagSearchEnabled(enabled) }
    fun setAutoCacheEnabled(enabled: Boolean) = scope.launch { settingsManager.saveAutoCacheEnabled(enabled) }
    fun setShowUncachedNotification(enabled: Boolean) = scope.launch { settingsManager.saveShowUncachedNotification(enabled) }
    fun setModelSearchMethod(method: String) = scope.launch { settingsManager.saveModelSearchMethod(method) }
    fun setManualSearchMethod(method: String) = scope.launch { settingsManager.saveManualSearchMethod(method) }
    fun setSearchMatchLimit(n: Int) = scope.launch { settingsManager.saveSearchMatchLimit(n) }
    fun setSearchContextWindow(n: Int) = scope.launch { settingsManager.saveSearchContextWindow(n) }
    fun setRagThreshold(threshold: Float) = scope.launch { settingsManager.saveRagThreshold(threshold) }
}

internal suspend fun JsonObjectBuilder.putMemoryAndSearch(sm: SettingsManager) {
    put("accessPastConversations", JsonPrimitive(sm.accessPastConversations.first()))
    put("accessSavedMemories", JsonPrimitive(sm.accessSavedMemories.first()))
    put("accessActiveMemory", JsonPrimitive(sm.accessActiveMemory.first()))
    put("accessSkills", JsonPrimitive(sm.accessSkills.first()))
    put("ragSearchEnabled", JsonPrimitive(sm.ragSearchEnabled.first()))
    put("modelSearchMethod", JsonPrimitive(sm.modelSearchMethod.first()))
    put("manualSearchMethod", JsonPrimitive(sm.manualSearchMethod.first()))
    put("searchContextWindow", JsonPrimitive(sm.searchContextWindow.first()))
    put("searchMatchLimit", JsonPrimitive(sm.searchMatchLimit.first()))
    put("ragThreshold", JsonPrimitive(sm.ragThreshold.first()))
    put("autoCacheEnabled", JsonPrimitive(sm.autoCacheEnabled.first()))
    put("showUncachedNotification", JsonPrimitive(sm.showUncachedNotification.first()))
}

internal suspend fun SettingsImport.restoreMemoryAndSearch() {
    obj.boolean("accessPastConversations")?.let { sm.saveAccessPastConversations(it) }
    obj.boolean("accessSavedMemories")?.let { sm.saveAccessSavedMemories(it) }
    obj.boolean("accessActiveMemory")?.let { sm.saveAccessActiveMemory(it) }
    obj.boolean("accessSkills")?.let { sm.saveAccessSkills(it) }
    obj.boolean("ragSearchEnabled")?.let { sm.saveRagSearchEnabled(it) }
    obj.string("modelSearchMethod")?.let { sm.saveModelSearchMethod(it) }
    obj.string("manualSearchMethod")?.let { sm.saveManualSearchMethod(it) }
    obj.int("searchContextWindow")?.let { sm.saveSearchContextWindow(it) }
    obj.int("searchMatchLimit")?.let { sm.saveSearchMatchLimit(it) }
    obj.float("ragThreshold")?.let { sm.saveRagThreshold(it) }
    obj.boolean("autoCacheEnabled")?.let { sm.saveAutoCacheEnabled(it) }
    obj.boolean("showUncachedNotification")?.let { sm.saveShowUncachedNotification(it) }
}
