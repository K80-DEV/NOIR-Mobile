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

/** Descriptions of pictures, and making pictures. Part of [SettingsManager]. */
interface ImageSettings {
    val dataStore: DataStore<Preferences>

    val imageTranscriptionEnabled: Flow<Boolean> get() = dataStore.data.map { it[IMAGE_TRANSCRIPTION_ENABLED] ?: false }
    val imageTranscriptionEnabledModels: Flow<Set<String>> get() = dataStore.data.map { it[IMAGE_TRANSCRIPTION_ENABLED_MODELS] ?: emptySet() }
    val imageTranscriptionModel: Flow<String?> get() = dataStore.data.map { it[IMAGE_TRANSCRIPTION_MODEL] }
    val imageTranscriptionBatchSize: Flow<Int> get() = dataStore.data.map { it[IMAGE_TRANSCRIPTION_BATCH_SIZE] ?: 3 }
    val imageTranscriptionPrompt: Flow<String> get() = dataStore.data.map { pref ->
        pref[IMAGE_TRANSCRIPTION_PROMPT]?.takeIf { it.isNotBlank() } ?: BuiltInPrompts.IMAGE_TRANSCRIPTION_USER
    }
    val imageGenEnabled: Flow<Boolean> get() = dataStore.data.map { it[IMAGE_GEN_ENABLED] ?: false }
    // Selected image model "Provider:modelId" (null = none chosen). Creds reused from that provider.
    val imageGenModel: Flow<String?> get() = dataStore.data.map { it[IMAGE_GEN_MODEL] }
    val imageGenSize: Flow<String> get() = dataStore.data.map { it[IMAGE_GEN_SIZE] ?: "1024x1024" }

    suspend fun saveImageGenEnabled(enabled: Boolean) {
        dataStore.edit { it[IMAGE_GEN_ENABLED] = enabled }
    }
    suspend fun saveImageGenModel(model: String?) {
        dataStore.edit {
            if (model == null) it.remove(IMAGE_GEN_MODEL) else it[IMAGE_GEN_MODEL] = model
        }
    }
    suspend fun saveImageGenSize(size: String) {
        dataStore.edit { it[IMAGE_GEN_SIZE] = size }
    }
    suspend fun saveImageTranscriptionEnabledModels(models: Set<String>) =
        dataStore.edit { it[IMAGE_TRANSCRIPTION_ENABLED_MODELS] = models }
    suspend fun saveImageTranscriptionEnabled(enabled: Boolean) {
        dataStore.edit { it[IMAGE_TRANSCRIPTION_ENABLED] = enabled }
    }
    suspend fun saveImageTranscriptionModel(model: String?) {
        dataStore.edit {
            if (model == null) it.remove(IMAGE_TRANSCRIPTION_MODEL)
            else it[IMAGE_TRANSCRIPTION_MODEL] = model
        }
    }
    suspend fun saveImageTranscriptionBatchSize(size: Int) {
        dataStore.edit { it[IMAGE_TRANSCRIPTION_BATCH_SIZE] = size.coerceIn(1, 10) }
    }
    suspend fun saveImageTranscriptionPrompt(prompt: String) {
        dataStore.edit {
            if (prompt.isBlank()) it.remove(IMAGE_TRANSCRIPTION_PROMPT)
            else it[IMAGE_TRANSCRIPTION_PROMPT] = prompt
        }
    }
}

/** The same for the screens: they do not wait for the store. Part of `SettingsRepository`. */
interface ImageSetters {
    val settingsManager: SettingsManager
    val scope: CoroutineScope

    fun setImageTranscriptionEnabled(enabled: Boolean) =
        scope.launch { settingsManager.saveImageTranscriptionEnabled(enabled) }
    fun setImageTranscriptionModel(model: String?) = scope.launch { settingsManager.saveImageTranscriptionModel(model) }
    fun setImageTranscriptionBatchSize(size: Int) = scope.launch { settingsManager.saveImageTranscriptionBatchSize(size) }
    fun setImageTranscriptionPrompt(prompt: String) = scope.launch { settingsManager.saveImageTranscriptionPrompt(prompt) }
    fun setImageGenEnabled(enabled: Boolean) = scope.launch { settingsManager.saveImageGenEnabled(enabled) }
    fun setImageGenModel(model: String?) = scope.launch { settingsManager.saveImageGenModel(model) }
    fun setImageGenSize(size: String) = scope.launch { settingsManager.saveImageGenSize(size) }
}

internal suspend fun JsonObjectBuilder.putImage(sm: SettingsManager) {
    put("imageGenEnabled", JsonPrimitive(sm.imageGenEnabled.first()))
    putNullableString("imageGenModel", sm.imageGenModel.first())
    put("imageGenSize", JsonPrimitive(sm.imageGenSize.first()))
    put("imageTranscriptionEnabled", JsonPrimitive(sm.imageTranscriptionEnabled.first()))
    putEncoded(
        "imageTranscriptionEnabledModels",
        sm.imageTranscriptionEnabledModels.first(),
    )
    putNullableString("imageTranscriptionModel", sm.imageTranscriptionModel.first())
    put("imageTranscriptionBatchSize", JsonPrimitive(sm.imageTranscriptionBatchSize.first()))
    put("imageTranscriptionPrompt", JsonPrimitive(sm.imageTranscriptionPrompt.first()))
}

internal suspend fun SettingsImport.restoreImage() {
    obj.boolean("imageGenEnabled")?.let { sm.saveImageGenEnabled(it) }
    if (obj.containsKey("imageGenModel")) {
        sm.saveImageGenModel(obj.nullableString("imageGenModel")?.let(remapModel))
    }
    obj.string("imageGenSize")?.let { sm.saveImageGenSize(it) }
    obj.boolean("imageTranscriptionEnabled")?.let { sm.saveImageTranscriptionEnabled(it) }
    obj.decode<Set<String>>("imageTranscriptionEnabledModels")?.let { imported ->
        val remapped = imported.mapTo(linkedSetOf(), remapModel)
        val value = if (replace) remapped else {
            sm.imageTranscriptionEnabledModels.first() + remapped
        }
        sm.saveImageTranscriptionEnabledModels(value)
    }
    if (obj.containsKey("imageTranscriptionModel")) {
        sm.saveImageTranscriptionModel(
            obj.nullableString("imageTranscriptionModel")?.let(remapModel),
        )
    }
    obj.int("imageTranscriptionBatchSize")?.let { sm.saveImageTranscriptionBatchSize(it) }
    obj.string("imageTranscriptionPrompt")?.let { sm.saveImageTranscriptionPrompt(noirNames(it)) }
}
