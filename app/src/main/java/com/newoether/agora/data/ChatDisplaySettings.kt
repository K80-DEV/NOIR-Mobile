package com.newoether.agora.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.newoether.agora.model.ThinkingSegmentDisplayModes
import com.newoether.agora.model.ToolCallDisplayModes
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.put

/** How messages are shown. Part of [SettingsManager]. */
interface ChatDisplaySettings {
    val dataStore: DataStore<Preferences>

    val voicePhaseLabelEnabled: Flow<Boolean> get() = dataStore.data.map {
        (it[DEVELOPER_OPTIONS_ENABLED] ?: false) && (it[VOICE_PHASE_LABEL_ENABLED] ?: false)
    }
    val stickToBottom: Flow<Boolean> get() = dataStore.data.map { it[STICK_TO_BOTTOM] ?: true }
    val messageNavigation: Flow<Boolean> get() = dataStore.data.map { it[MESSAGE_NAVIGATION] ?: true }
    val parseInlineDollarMath: Flow<Boolean> get() = dataStore.data.map { it[PARSE_INLINE_DOLLAR_MATH] ?: false }
    val autoWrapCodeBlocks: Flow<Boolean> get() = dataStore.data.map { it[AUTO_WRAP_CODE_BLOCKS] ?: true }
    val detailedTokenUsage: Flow<Boolean> get() = dataStore.data.map { it[DETAILED_TOKEN_USAGE] ?: false }
    val toolCallDisplayMode: Flow<String> get() = dataStore.data.map { ToolCallDisplayModes.normalize(it[TOOL_CALL_DISPLAY_MODE]) }
    val thinkingSegmentDisplayMode: Flow<String> get() = dataStore.data.map {
        ThinkingSegmentDisplayModes.normalize(it[THINKING_SEGMENT_DISPLAY_MODE])
    }
    val autoExpandActiveGroup: Flow<Boolean> get() = dataStore.data.map { it[AUTO_EXPAND_ACTIVE_GROUP] ?: true }

    suspend fun saveVoicePhaseLabelEnabled(enabled: Boolean) {
        dataStore.edit { it[VOICE_PHASE_LABEL_ENABLED] = enabled && (it[DEVELOPER_OPTIONS_ENABLED] ?: false) }
    }
    suspend fun saveStickToBottom(enabled: Boolean) {
        dataStore.edit { it[STICK_TO_BOTTOM] = enabled }
    }
    suspend fun saveParseInlineDollarMath(enabled: Boolean) {
        dataStore.edit { it[PARSE_INLINE_DOLLAR_MATH] = enabled }
    }
    suspend fun saveAutoWrapCodeBlocks(enabled: Boolean) {
        dataStore.edit { it[AUTO_WRAP_CODE_BLOCKS] = enabled }
    }
    suspend fun saveDetailedTokenUsage(enabled: Boolean) {
        dataStore.edit { it[DETAILED_TOKEN_USAGE] = enabled }
    }
    suspend fun saveToolCallDisplayMode(mode: String) {
        dataStore.edit { it[TOOL_CALL_DISPLAY_MODE] = ToolCallDisplayModes.normalize(mode) }
    }
    suspend fun saveThinkingSegmentDisplayMode(mode: String) {
        dataStore.edit {
            it[THINKING_SEGMENT_DISPLAY_MODE] = ThinkingSegmentDisplayModes.normalize(mode)
        }
    }
    suspend fun saveAutoExpandActiveGroup(enabled: Boolean) {
        dataStore.edit { it[AUTO_EXPAND_ACTIVE_GROUP] = enabled }
    }
}

/** The same for the screens: they do not wait for the store. Part of `SettingsRepository`. */
interface ChatDisplaySetters {
    val settingsManager: SettingsManager
    val scope: CoroutineScope

    fun setVoicePhaseLabelEnabled(enabled: Boolean) = scope.launch { settingsManager.saveVoicePhaseLabelEnabled(enabled) }
    fun setStickToBottom(enabled: Boolean) = scope.launch { settingsManager.saveStickToBottom(enabled) }
    fun setParseInlineDollarMath(enabled: Boolean) = scope.launch { settingsManager.saveParseInlineDollarMath(enabled) }
    fun setAutoWrapCodeBlocks(enabled: Boolean) = scope.launch { settingsManager.saveAutoWrapCodeBlocks(enabled) }
    fun setDetailedTokenUsage(enabled: Boolean) =
        scope.launch { settingsManager.saveDetailedTokenUsage(enabled) }
    fun setToolCallDisplayMode(mode: String) = scope.launch { settingsManager.saveToolCallDisplayMode(mode) }
    fun setThinkingSegmentDisplayMode(mode: String) =
        scope.launch { settingsManager.saveThinkingSegmentDisplayMode(mode) }
    fun setAutoExpandActiveGroup(enabled: Boolean) =
        scope.launch { settingsManager.saveAutoExpandActiveGroup(enabled) }
}

internal suspend fun JsonObjectBuilder.putChatDisplay(sm: SettingsManager) {
    put("messageNavigation", JsonPrimitive(sm.messageNavigation.first()))
    put("stickToBottom", JsonPrimitive(sm.stickToBottom.first()))
    put("parseInlineDollarMath", JsonPrimitive(sm.parseInlineDollarMath.first()))
    put("autoWrapCodeBlocks", JsonPrimitive(sm.autoWrapCodeBlocks.first()))
    put("detailedTokenUsage", JsonPrimitive(sm.detailedTokenUsage.first()))
    put("toolCallDisplayMode", JsonPrimitive(sm.toolCallDisplayMode.first()))
    put("thinkingSegmentDisplayMode", JsonPrimitive(sm.thinkingSegmentDisplayMode.first()))
    put("autoExpandActiveGroup", JsonPrimitive(sm.autoExpandActiveGroup.first()))
}

internal suspend fun SettingsImport.restoreChatDisplay() {
    obj.boolean("stickToBottom")?.let { sm.saveStickToBottom(it) }
    obj.boolean("parseInlineDollarMath")?.let { sm.saveParseInlineDollarMath(it) }
    obj.boolean("autoWrapCodeBlocks")?.let { sm.saveAutoWrapCodeBlocks(it) }
    obj.boolean("detailedTokenUsage")?.let { sm.saveDetailedTokenUsage(it) }
    obj.string("toolCallDisplayMode")?.let { sm.saveToolCallDisplayMode(it) }
    obj.string("thinkingSegmentDisplayMode")?.let { sm.saveThinkingSegmentDisplayMode(it) }
    obj.boolean("autoExpandActiveGroup")?.let { sm.saveAutoExpandActiveGroup(it) }
}
