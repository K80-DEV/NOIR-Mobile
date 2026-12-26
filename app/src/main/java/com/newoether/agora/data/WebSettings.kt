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

/** Web search and the proxy. Part of [SettingsManager]. */
interface WebSettings {
    val dataStore: DataStore<Preferences>

    val webSearchEnabled: Flow<Boolean> get() = dataStore.data.map { it[WEB_SEARCH_ENABLED] ?: true }
    val webSearchProvider: Flow<String> get() = dataStore.data.map {
        normalizeWebSearchProvider(it[WEB_SEARCH_PROVIDER])
    }
    val webSearchApiKeys: Flow<Map<String, String>> get() = dataStore.data.map { preferences ->
        decodeWebSearchApiKeys(preferences, settingsJson)
    }
    val webSearchNumResults: Flow<Int> get() = dataStore.data.map { it[WEB_SEARCH_NUM_RESULTS] ?: 5 }
    val webSearchBaseUrl: Flow<String> get() = dataStore.data.map { it[WEB_SEARCH_BASE_URL] ?: "" }
    val proxyEnabled: Flow<Boolean> get() = dataStore.data.map { it[PROXY_ENABLED] ?: false }
    val proxyType: Flow<String> get() = dataStore.data.map { it[PROXY_TYPE] ?: "http" }
    val proxyHost: Flow<String> get() = dataStore.data.map { it[PROXY_HOST] ?: SettingsManager.DEFAULT_PROXY_HOST }
    val proxyPort: Flow<String> get() = dataStore.data.map { it[PROXY_PORT] ?: SettingsManager.DEFAULT_PROXY_PORT }
    val proxyUsername: Flow<String> get() = dataStore.data.map { it[PROXY_USERNAME] ?: "" }
    val proxyPassword: Flow<String> get() = dataStore.data.map { it[PROXY_PASSWORD] ?: "" }
    val proxyBypass: Flow<String> get() = dataStore.data.map { it[PROXY_BYPASS] ?: SettingsManager.DEFAULT_PROXY_BYPASS }

    suspend fun saveWebSearchEnabled(enabled: Boolean) {
        dataStore.edit { it[WEB_SEARCH_ENABLED] = enabled }
    }
    suspend fun saveWebSearchProvider(provider: String) {
        dataStore.edit { it[WEB_SEARCH_PROVIDER] = normalizeWebSearchProvider(provider) }
    }
    suspend fun saveWebSearchApiKey(provider: String, apiKey: String) {
        dataStore.edit { prefs ->
            val current = com.newoether.agora.util.SecretCrypto.decrypt(prefs[WEB_SEARCH_API_KEYS_JSON] ?: "{}")
            val map = try { settingsJson.decodeFromString<MutableMap<String, String>>(current) } catch (e: Exception) { mutableMapOf() }
            if (apiKey.isBlank()) map.remove(provider) else map[provider] = apiKey
            prefs[WEB_SEARCH_API_KEYS_JSON] = com.newoether.agora.util.SecretCrypto.encrypt(settingsJson.encodeToString(map))
        }
    }
    suspend fun saveWebSearchApiKeys(keys: Map<String, String>) {
        val nonBlank = keys.filterValues { it.isNotBlank() }
        dataStore.edit { prefs ->
            if (nonBlank.isEmpty()) {
                prefs.remove(WEB_SEARCH_API_KEYS_JSON)
            } else {
                prefs[WEB_SEARCH_API_KEYS_JSON] =
                    com.newoether.agora.util.SecretCrypto.encrypt(settingsJson.encodeToString(nonBlank))
            }
        }
    }
    suspend fun saveWebSearchNumResults(n: Int) {
        dataStore.edit { it[WEB_SEARCH_NUM_RESULTS] = n.coerceIn(1, 10) }
    }
    suspend fun saveWebSearchBaseUrl(url: String) {
        dataStore.edit { it[WEB_SEARCH_BASE_URL] = url }
    }
    suspend fun saveProxyEnabled(enabled: Boolean) { dataStore.edit { it[PROXY_ENABLED] = enabled } }
    suspend fun saveProxyType(type: String) { dataStore.edit { it[PROXY_TYPE] = type } }
    suspend fun saveProxyHost(host: String) { dataStore.edit { it[PROXY_HOST] = host } }
    suspend fun saveProxyPort(port: String) { dataStore.edit { it[PROXY_PORT] = port } }
    suspend fun saveProxyUsername(user: String) { dataStore.edit { it[PROXY_USERNAME] = user } }
    suspend fun saveProxyPassword(pass: String) { dataStore.edit { it[PROXY_PASSWORD] = pass } }
    suspend fun saveProxyBypass(bypass: String) { dataStore.edit { it[PROXY_BYPASS] = bypass } }
}

/** The same for the screens: they do not wait for the store. Part of `SettingsRepository`. */
interface WebSetters {
    val settingsManager: SettingsManager
    val scope: CoroutineScope

    fun setWebSearchEnabled(enabled: Boolean) = scope.launch { settingsManager.saveWebSearchEnabled(enabled) }
    fun setWebSearchProvider(provider: String) = scope.launch { settingsManager.saveWebSearchProvider(provider) }
    fun setWebSearchApiKey(provider: String, apiKey: String) = scope.launch { settingsManager.saveWebSearchApiKey(provider, apiKey) }
    fun setWebSearchNumResults(n: Int) = scope.launch { settingsManager.saveWebSearchNumResults(n) }
    fun setWebSearchBaseUrl(url: String) = scope.launch { settingsManager.saveWebSearchBaseUrl(url) }
    fun setProxyEnabled(enabled: Boolean) = scope.launch { settingsManager.saveProxyEnabled(enabled) }
    fun setProxyType(type: String) = scope.launch { settingsManager.saveProxyType(type) }
    fun setProxyHost(host: String) = scope.launch { settingsManager.saveProxyHost(host) }
    fun setProxyPort(port: String) = scope.launch { settingsManager.saveProxyPort(port) }
    fun setProxyUsername(user: String) = scope.launch { settingsManager.saveProxyUsername(user) }
    fun setProxyPassword(pass: String) = scope.launch { settingsManager.saveProxyPassword(pass) }
    fun setProxyBypass(bypass: String) = scope.launch { settingsManager.saveProxyBypass(bypass) }
}

internal suspend fun JsonObjectBuilder.putWeb(sm: SettingsManager) {
    put("webSearchEnabled", JsonPrimitive(sm.webSearchEnabled.first()))
    put("webSearchProvider", JsonPrimitive(sm.webSearchProvider.first()))
    put("webSearchNumResults", JsonPrimitive(sm.webSearchNumResults.first()))
    put("webSearchBaseUrl", JsonPrimitive(sm.webSearchBaseUrl.first()))
    put("proxyEnabled", JsonPrimitive(sm.proxyEnabled.first()))
    put("proxyType", JsonPrimitive(sm.proxyType.first()))
    put("proxyHost", JsonPrimitive(sm.proxyHost.first()))
    put("proxyPort", JsonPrimitive(sm.proxyPort.first()))
    put("proxyUsername", JsonPrimitive(sm.proxyUsername.first()))
    put("proxyBypass", JsonPrimitive(sm.proxyBypass.first()))
}

internal suspend fun SettingsImport.restoreWeb() {
    obj.boolean("webSearchEnabled")?.let { sm.saveWebSearchEnabled(it) }
    obj.string("webSearchProvider")?.let { sm.saveWebSearchProvider(it) }
    obj.int("webSearchNumResults")?.let { sm.saveWebSearchNumResults(it) }
    obj.string("webSearchBaseUrl")?.let { sm.saveWebSearchBaseUrl(it) }
    obj.boolean("proxyEnabled")?.let { sm.saveProxyEnabled(it) }
    obj.string("proxyType")?.let { sm.saveProxyType(it) }
    obj.string("proxyHost")?.let { sm.saveProxyHost(it) }
    obj.string("proxyPort")?.let { sm.saveProxyPort(it) }
    obj.string("proxyUsername")?.let { sm.saveProxyUsername(it) }
    obj.string("proxyBypass")?.let { sm.saveProxyBypass(it) }
}
