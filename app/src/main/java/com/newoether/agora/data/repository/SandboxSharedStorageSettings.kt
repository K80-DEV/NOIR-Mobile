package com.newoether.agora.data.repository

import androidx.datastore.preferences.core.edit
import com.newoether.agora.data.SANDBOX_SHARED_STORAGE_ENABLED
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.data.dataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal val SettingsManager.sandboxSharedStorageEnabled: Flow<Boolean>
    get() = context.dataStore.data.map { it[SANDBOX_SHARED_STORAGE_ENABLED] ?: false }

internal suspend fun SettingsManager.saveSandboxSharedStorageEnabled(enabled: Boolean) {
    context.dataStore.edit { it[SANDBOX_SHARED_STORAGE_ENABLED] = enabled }
}

internal fun SettingsRepository.sharedStorageFlow(): StateFlow<Boolean> =
    publication.hot(settingsManager.sandboxSharedStorageEnabled, false)

internal fun SettingsRepository.saveSharedStorageSetting(enabled: Boolean) = scope.launch {
    settingsManager.saveSandboxSharedStorageEnabled(enabled)
}
