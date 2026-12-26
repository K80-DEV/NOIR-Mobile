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

/** Colours, fonts, language and movement. Part of [SettingsManager]. */
interface AppearanceSettings {
    val dataStore: DataStore<Preferences>

    val appLanguage: Flow<String> get() = dataStore.data.map { it[APP_LANGUAGE] ?: "system" }
    val themeMode: Flow<String> get() = dataStore.data.map { it[THEME_MODE] ?: "FOLLOW_DEVICE" }
    val amoledEnabled: Flow<Boolean> get() = dataStore.data.map { it[AMOLED_ENABLED] ?: false }
    val colorScheme: Flow<String> get() = dataStore.data.map(::colorSchemeName)
    val dynamicColor: Flow<Boolean> get() = dataStore.data.map {
        it[DYNAMIC_COLOR] ?: DEFAULT_DYNAMIC_COLOR
    }
    val blurEffectsEnabled: Flow<Boolean> get() = dataStore.data.map { it[BLUR_EFFECTS_ENABLED] ?: true }
    val reduceMotion: Flow<Boolean> get() = dataStore.data.map { it[REDUCE_MOTION] ?: false }
    val hapticsEnabled: Flow<Boolean> get() = dataStore.data.map { it[HAPTICS_ENABLED] ?: true }
    val schemeStyle: Flow<String> get() = dataStore.data.map { it[SCHEME_STYLE] ?: DEFAULT_SCHEME_STYLE }
    val fontPreference: Flow<String> get() = dataStore.data.map { it[FONT_PREFERENCE] ?: "app_default" }
    val customFontPath: Flow<String> get() = dataStore.data.map { it[CUSTOM_FONT_PATH] ?: "" }
    val customFontName: Flow<String> get() = dataStore.data.map { it[CUSTOM_FONT_NAME] ?: "" }

    suspend fun saveThemeMode(mode: String) {
        dataStore.edit { it[THEME_MODE] = mode }
    }
    suspend fun saveAmoledEnabled(enabled: Boolean) {
        dataStore.edit { it[AMOLED_ENABLED] = enabled }
    }
    suspend fun saveColorScheme(scheme: String) {
        dataStore.edit { it[COLOR_SCHEME] = scheme }
    }
    suspend fun saveDynamicColor(enabled: Boolean) {
        dataStore.edit { it[DYNAMIC_COLOR] = enabled }
    }
    suspend fun saveBlurEffectsEnabled(enabled: Boolean) {
        dataStore.edit { it[BLUR_EFFECTS_ENABLED] = enabled }
    }
    suspend fun saveReduceMotion(enabled: Boolean) {
        dataStore.edit { it[REDUCE_MOTION] = enabled }
    }
    suspend fun saveHapticsEnabled(enabled: Boolean) {
        dataStore.edit { it[HAPTICS_ENABLED] = enabled }
    }
    suspend fun saveFontPreference(value: String) {
        dataStore.edit { it[FONT_PREFERENCE] = value }
    }
    suspend fun saveCustomFontPath(value: String) {
        dataStore.edit { it[CUSTOM_FONT_PATH] = value }
    }
    suspend fun saveCustomFontName(value: String) {
        dataStore.edit { it[CUSTOM_FONT_NAME] = value }
    }
    suspend fun saveSchemeStyle(style: String) {
        dataStore.edit { it[SCHEME_STYLE] = style }
    }
}

/** The same for the screens: they do not wait for the store. Part of `SettingsRepository`. */
interface AppearanceSetters {
    val settingsManager: SettingsManager
    val scope: CoroutineScope

    fun setAppLanguage(language: String) = scope.launch { settingsManager.saveAppLanguage(language) }.also { settingsManager.mirrorAppLanguage(language) }
    fun setThemeMode(mode: String) = scope.launch { settingsManager.saveThemeMode(mode) }
    fun setAmoledEnabled(enabled: Boolean) = scope.launch { settingsManager.saveAmoledEnabled(enabled) }
    fun setColorScheme(scheme: String) = scope.launch { settingsManager.saveColorScheme(scheme) }
    fun setDynamicColor(enabled: Boolean) = scope.launch { settingsManager.saveDynamicColor(enabled) }
    fun setBlurEffectsEnabled(enabled: Boolean) = scope.launch { settingsManager.saveBlurEffectsEnabled(enabled) }
    fun setReduceMotion(enabled: Boolean) = scope.launch { settingsManager.saveReduceMotion(enabled) }
    fun setHapticsEnabled(enabled: Boolean) = scope.launch { settingsManager.saveHapticsEnabled(enabled) }
    fun setSchemeStyle(style: String) = scope.launch { settingsManager.saveSchemeStyle(style) }
    fun setFontPreference(value: String) = scope.launch { settingsManager.saveFontPreference(value) }
    fun setCustomFontPath(value: String) = scope.launch { settingsManager.saveCustomFontPath(value) }
    fun setCustomFontName(value: String) = scope.launch { settingsManager.saveCustomFontName(value) }
}

internal suspend fun JsonObjectBuilder.putAppearance(sm: SettingsManager) {
    put("appLanguage", JsonPrimitive(sm.appLanguage.first()))
    put("themeMode", JsonPrimitive(sm.themeMode.first()))
    put("amoledEnabled", JsonPrimitive(sm.amoledEnabled.first()))
    put("colorScheme", JsonPrimitive(sm.colorScheme.first()))
    put("dynamicColor", JsonPrimitive(sm.dynamicColor.first()))
    put("blurEffectsEnabled", JsonPrimitive(sm.blurEffectsEnabled.first()))
    put("reduceMotion", JsonPrimitive(sm.reduceMotion.first()))
    put("hapticsEnabled", JsonPrimitive(sm.hapticsEnabled.first()))
    put("schemeStyle", JsonPrimitive(sm.schemeStyle.first()))
}

internal suspend fun SettingsImport.restoreAppearance() {
    obj.string("themeMode")?.let { sm.saveThemeMode(it) }
    obj.boolean("amoledEnabled")?.let { sm.saveAmoledEnabled(it) }
    obj.string("colorScheme")?.let { sm.saveColorScheme(it) }
    obj.boolean("dynamicColor")?.let { sm.saveDynamicColor(it) }
    obj.boolean("blurEffectsEnabled")?.let { sm.saveBlurEffectsEnabled(it) }
    obj.boolean("reduceMotion")?.let { sm.saveReduceMotion(it) }
    obj.boolean("hapticsEnabled")?.let { sm.saveHapticsEnabled(it) }
    obj.string("schemeStyle")?.let { sm.saveSchemeStyle(it) }
}
