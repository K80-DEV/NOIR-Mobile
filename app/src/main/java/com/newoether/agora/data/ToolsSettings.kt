package com.newoether.agora.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put

/** What the AI may use, and how it asks. Part of [SettingsManager]. */
interface ToolsSettings {
    val dataStore: DataStore<Preferences>

    val shellEnabled: Flow<Boolean> get() = dataStore.data.map { it[SHELL_ENABLED] ?: true }
    val automationToolsEnabled: Flow<Boolean> get() = dataStore.data.map { it[AUTOMATION_TOOLS_ENABLED] ?: false }
    val exactExecutionEnabled: Flow<Boolean> get() = dataStore.data.map { it[EXACT_EXECUTION_ENABLED] ?: false }
    val automationWakeLockEnabled: Flow<Boolean> get() =
        dataStore.data.map { it[AUTOMATION_WAKE_LOCK_ENABLED] ?: false }
    // Confirm before the model runs state-changing commands on remote shell servers. Default on.
    val shellConfirmEnabled: Flow<Boolean> get() = dataStore.data.map { it[SHELL_CONFIRM_ENABLED] ?: true }
    val askUserEnabled: Flow<Boolean> get() = dataStore.data.map { it[ASK_USER_ENABLED] ?: true }
    val askUserTimeoutMinutes: Flow<Int> get() = dataStore.data.map { normalizeAskUserTimeoutMinutes(it[ASK_USER_TIMEOUT_MINUTES]) }
    val todoEnabled: Flow<Boolean> get() = dataStore.data.map { it[TODO_ENABLED] ?: true }
    val subagentToolsEnabled: Flow<Boolean> get() = dataStore.data.map { it[SUBAGENT_TOOLS_ENABLED] ?: false }
    val subagentDeleteEnabled: Flow<Boolean> get() = dataStore.data.map { it[SUBAGENT_DELETE_ENABLED] ?: false }
    val subagentMaxTotal: Flow<Int> get() = dataStore.data.map { normalizeSubagentMaxTotal(it[SUBAGENT_MAX_TOTAL]) }
    val subagentMaxConcurrent: Flow<Int> get() = dataStore.data.map {
        normalizeSubagentMaxConcurrent(it[SUBAGENT_MAX_CONCURRENT], normalizeSubagentMaxTotal(it[SUBAGENT_MAX_TOTAL]))
    }
    val subagentCapsuleDisplayMode: Flow<String> get() = dataStore.data.map {
        SubagentCapsuleDisplayModes.normalize(it[SUBAGENT_CAPSULE_DISPLAY_MODE])
    }
    val mcpServers: Flow<List<McpServerConfig>> get() = dataStore.data.map { pref ->
        val jsonStr = com.newoether.agora.util.SecretCrypto.decrypt(pref[MCP_SERVERS_JSON] ?: "[]")
        try {
            settingsJson.decodeFromString<List<McpServerConfig>>(jsonStr)
        } catch (e: Exception) {
            DebugLog.e("SettingsManager", "Failed to decode MCP servers", e)
            emptyList()
        }
    }
    val sandboxEnabled: Flow<Boolean> get() = dataStore.data.map { it[SANDBOX_ENABLED] ?: false }
    val sandboxMirror: Flow<String> get() = dataStore.data.map { it[SANDBOX_MIRROR].orEmpty() }

    suspend fun saveShellEnabled(enabled: Boolean) { dataStore.edit { it[SHELL_ENABLED] = enabled } }
    suspend fun saveAutomationToolsEnabled(enabled: Boolean) { dataStore.edit { it[AUTOMATION_TOOLS_ENABLED] = enabled } }
    suspend fun saveExactExecutionEnabled(enabled: Boolean) {
        dataStore.edit { it[EXACT_EXECUTION_ENABLED] = enabled }
    }
    suspend fun saveAutomationWakeLockEnabled(enabled: Boolean) {
        dataStore.edit { it[AUTOMATION_WAKE_LOCK_ENABLED] = enabled }
    }
    suspend fun saveShellConfirmEnabled(enabled: Boolean) {
        dataStore.edit { it[SHELL_CONFIRM_ENABLED] = enabled }
    }
    suspend fun saveAskUserEnabled(enabled: Boolean) {
        dataStore.edit { it[ASK_USER_ENABLED] = enabled }
    }
    suspend fun saveAskUserTimeoutMinutes(minutes: Int) {
        dataStore.edit { it[ASK_USER_TIMEOUT_MINUTES] = normalizeAskUserTimeoutMinutes(minutes) }
    }
    suspend fun saveTodoEnabled(enabled: Boolean) {
        dataStore.edit { it[TODO_ENABLED] = enabled }
    }
    suspend fun saveSubagentMaxTotal(value: Int) = saveSubagentLimits(maxTotal = value)
    suspend fun saveSubagentMaxConcurrent(value: Int) = saveSubagentLimits(maxConcurrent = value)
    suspend fun saveSubagentLimits(maxTotal: Int? = null, maxConcurrent: Int? = null) {
        dataStore.edit { prefs ->
            val previousTotal = normalizeSubagentMaxTotal(prefs[SUBAGENT_MAX_TOTAL])
            val total = normalizeSubagentMaxTotal(maxTotal ?: previousTotal)
            val concurrent = maxConcurrent ?: normalizeSubagentMaxConcurrent(prefs[SUBAGENT_MAX_CONCURRENT], previousTotal)
            prefs[SUBAGENT_MAX_TOTAL] = total
            prefs[SUBAGENT_MAX_CONCURRENT] = normalizeSubagentMaxConcurrent(concurrent, total)
        }
    }
    suspend fun saveSubagentCapsuleDisplayMode(mode: String) {
        dataStore.edit { it[SUBAGENT_CAPSULE_DISPLAY_MODE] = SubagentCapsuleDisplayModes.normalize(mode) }
    }
    suspend fun saveSubagentToolsEnabled(enabled: Boolean) {
        dataStore.edit { it[SUBAGENT_TOOLS_ENABLED] = enabled }
    }
    suspend fun saveSubagentDeleteEnabled(enabled: Boolean) { dataStore.edit { it[SUBAGENT_DELETE_ENABLED] = enabled } }
    suspend fun saveMcpServers(servers: List<McpServerConfig>) {
        dataStore.edit {
            it[MCP_SERVERS_JSON] =
                com.newoether.agora.util.SecretCrypto.encrypt(settingsJson.encodeToString(servers))
        }
    }
    suspend fun saveSandboxEnabled(enabled: Boolean) {
        dataStore.edit { it[SANDBOX_ENABLED] = enabled }
    }
    suspend fun saveSandboxMirror(id: String) {
        dataStore.edit { it[SANDBOX_MIRROR] = id }
    }
}

/** The same for the screens: they do not wait for the store. Part of `SettingsRepository`. */
interface ToolsSetters {
    val settingsManager: SettingsManager
    val scope: CoroutineScope

    fun setSubagentRecommendedModel(model: String?) = scope.launch { settingsManager.saveSubagentRecommendedModel(model) }
    fun setShellEnabled(enabled: Boolean) = scope.launch { settingsManager.saveShellEnabled(enabled) }
    fun setAutomationToolsEnabled(enabled: Boolean) = scope.launch { settingsManager.saveAutomationToolsEnabled(enabled) }
    fun setExactExecutionEnabled(enabled: Boolean) = scope.launch { settingsManager.saveExactExecutionEnabled(enabled) }
    fun setAutomationWakeLockEnabled(enabled: Boolean) =
        scope.launch { settingsManager.saveAutomationWakeLockEnabled(enabled) }
    fun setSandboxEnabled(enabled: Boolean) = scope.launch { settingsManager.saveSandboxEnabled(enabled) }
    fun setShellConfirmEnabled(enabled: Boolean) = scope.launch { settingsManager.saveShellConfirmEnabled(enabled) }
    fun setAskUserEnabled(enabled: Boolean) = scope.launch { settingsManager.saveAskUserEnabled(enabled) }
    fun setAskUserTimeoutMinutes(minutes: Int) = scope.launch { settingsManager.saveAskUserTimeoutMinutes(minutes) }
    fun setTodoEnabled(enabled: Boolean) = scope.launch { settingsManager.saveTodoEnabled(enabled) }
    fun setSubagentMaxTotal(value: Int) = scope.launch { settingsManager.saveSubagentMaxTotal(value) }
    fun setSubagentMaxConcurrent(value: Int) = scope.launch { settingsManager.saveSubagentMaxConcurrent(value) }
    fun setSubagentToolsEnabled(enabled: Boolean) = scope.launch { settingsManager.saveSubagentToolsEnabled(enabled) }
    fun setSubagentDeleteEnabled(enabled: Boolean) = scope.launch { settingsManager.saveSubagentDeleteEnabled(enabled) }
    fun setSubagentCapsuleDisplayMode(mode: String) = scope.launch { settingsManager.saveSubagentCapsuleDisplayMode(mode) }
}

internal suspend fun JsonObjectBuilder.putTools(sm: SettingsManager) {
    put("shellEnabled", JsonPrimitive(sm.shellEnabled.first()))
    put("shellConfirmEnabled", JsonPrimitive(sm.shellConfirmEnabled.first()))
    put("askUserEnabled", JsonPrimitive(sm.askUserEnabled.first()))
    put("askUserTimeoutMinutes", JsonPrimitive(sm.askUserTimeoutMinutes.first()))
    put("todoEnabled", JsonPrimitive(sm.todoEnabled.first()))
    put("subagentToolsEnabled", JsonPrimitive(sm.subagentToolsEnabled.first()))
    put("subagentDeleteEnabled", JsonPrimitive(sm.subagentDeleteEnabled.first()))
    put("subagentCapsuleDisplayMode", JsonPrimitive(sm.subagentCapsuleDisplayMode.first()))
    put("automationToolsEnabled", JsonPrimitive(sm.automationToolsEnabled.first()))
    put("exactExecutionEnabled", JsonPrimitive(sm.exactExecutionEnabled.first()))
    put("automationWakeLockEnabled", JsonPrimitive(sm.automationWakeLockEnabled.first()))
    putEncoded("mcpServers", sm.mcpServers.first().map(McpServerConfig::withoutSecrets))
}

internal suspend fun SettingsImport.restoreTools() {
    obj.boolean("shellEnabled")?.let { sm.saveShellEnabled(it) }
    obj.boolean("shellConfirmEnabled")?.let { sm.saveShellConfirmEnabled(it) }
    obj.boolean("askUserEnabled")?.let { sm.saveAskUserEnabled(it) }
    obj.int("askUserTimeoutMinutes")?.let { sm.saveAskUserTimeoutMinutes(it) }
    obj.boolean("todoEnabled")?.let { sm.saveTodoEnabled(it) }
    obj.boolean("subagentToolsEnabled")?.let { sm.saveSubagentToolsEnabled(it) }
    obj.boolean("subagentDeleteEnabled")?.let { sm.saveSubagentDeleteEnabled(it) }
    obj.string("subagentCapsuleDisplayMode")?.let { sm.saveSubagentCapsuleDisplayMode(it) }
    obj.boolean("automationToolsEnabled")?.let { sm.saveAutomationToolsEnabled(it) }
    obj.boolean("exactExecutionEnabled")?.let { sm.saveExactExecutionEnabled(it) }
    obj.boolean("automationWakeLockEnabled")?.let {
        sm.saveAutomationWakeLockEnabled(it)
    }
}
