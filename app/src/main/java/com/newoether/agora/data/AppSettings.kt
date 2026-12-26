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

/** The app itself: updates, first start, developer options. Part of [SettingsManager]. */
interface AppSettings {
    val dataStore: DataStore<Preferences>

    val autoUpdateCheck: Flow<Boolean> get() = dataStore.data.map { it[AUTO_UPDATE_CHECK] ?: false }
    val lastUpdateCheckTime: Flow<Long> get() = dataStore.data.map { it[LAST_UPDATE_CHECK_TIME] ?: 0L }
    val showDocumentationFab: Flow<Boolean> get() = dataStore.data.map { it[SHOW_DOCUMENTATION_FAB] ?: true }
    /** Release-build feature gate kept local to this installation. */
    val developerOptionsEnabled: Flow<Boolean> get() = dataStore.data.map { it[DEVELOPER_OPTIONS_ENABLED] ?: false }
    val debugModelEnabled: Flow<Boolean> get() = dataStore.data.map { preferences ->
        (preferences[DEVELOPER_OPTIONS_ENABLED] ?: false) &&
            (preferences[DEBUG_MODEL_ENABLED] ?: false)
    }
    val firstLaunchTime: Flow<Long?> get() = dataStore.data.map { it[FIRST_LAUNCH_TIME] }
    val onboardingCompleted: Flow<Boolean> get() = dataStore.data.map { it[ONBOARDING_COMPLETED] ?: false }
    val totalMessagesSent: Flow<Int> get() = dataStore.data.map { it[TOTAL_MESSAGES_SENT] ?: 0 }

    suspend fun saveAutoUpdateCheck(enabled: Boolean) {
        dataStore.edit { it[AUTO_UPDATE_CHECK] = enabled }
    }
    suspend fun saveLastUpdateCheckTime(time: Long) {
        dataStore.edit { it[LAST_UPDATE_CHECK_TIME] = time }
    }
    suspend fun saveShowDocumentationFab(enabled: Boolean) {
        dataStore.edit { it[SHOW_DOCUMENTATION_FAB] = enabled }
    }
    suspend fun saveDeveloperOptionsEnabled(enabled: Boolean) {
        dataStore.edit {
            it[DEVELOPER_OPTIONS_ENABLED] = enabled
            if (!enabled) {
                it[DEBUG_MODEL_ENABLED] = false
                it[VOICE_PHASE_LABEL_ENABLED] = false
            }
        }
    }
    suspend fun saveDebugModelEnabled(enabled: Boolean) {
        dataStore.edit { it[DEBUG_MODEL_ENABLED] = enabled && (it[DEVELOPER_OPTIONS_ENABLED] ?: false) }
    }
    suspend fun saveFirstLaunchTime(time: Long) {
        dataStore.edit { it[FIRST_LAUNCH_TIME] = time }
    }
    suspend fun saveOnboardingCompleted(completed: Boolean) {
        dataStore.edit { it[ONBOARDING_COMPLETED] = completed }
    }
}

/** The same for the screens: they do not wait for the store. Part of `SettingsRepository`. */
interface AppSetters {
    val settingsManager: SettingsManager
    val scope: CoroutineScope

    fun setAutoUpdateCheck(enabled: Boolean) = scope.launch { settingsManager.saveAutoUpdateCheck(enabled) }
    fun setLastUpdateCheckTime(time: Long) = scope.launch { settingsManager.saveLastUpdateCheckTime(time) }
    fun setShowDocumentationFab(enabled: Boolean) = scope.launch { settingsManager.saveShowDocumentationFab(enabled) }
    fun setDeveloperOptionsEnabled(enabled: Boolean) =
        scope.launch { settingsManager.saveDeveloperOptionsEnabled(enabled) }
    fun setDebugModelEnabled(enabled: Boolean) =
        scope.launch { settingsManager.saveDebugModelEnabled(enabled) }
}

internal suspend fun JsonObjectBuilder.putApp(sm: SettingsManager) {
    put("autoUpdateCheck", JsonPrimitive(sm.autoUpdateCheck.first()))
    put("showDocumentationFab", JsonPrimitive(sm.showDocumentationFab.first()))
}

internal suspend fun SettingsImport.restoreApp() {
    obj.boolean("autoUpdateCheck")?.let { sm.saveAutoUpdateCheck(it) }
    obj.boolean("showDocumentationFab")?.let { sm.saveShowDocumentationFab(it) }
}
