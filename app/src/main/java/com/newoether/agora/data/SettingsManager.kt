package com.newoether.agora.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import java.util.Locale
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal val settingsJson = Json { ignoreUnknownKeys = true }

internal val Context.dataStore by preferencesDataStore(
    name = "settings", produceMigrations = { listOf(modelProviderNamesMigration, toolCallDisplayModeMigration) },
)

class SettingsManager(internal val context: Context) :
    AppearanceSettings, ChatDisplaySettings, ContextSettings, GenerationSettings, TitleSettings,
    ImageSettings, MemoryAndSearchSettings, WebSettings, ToolsSettings, AppSettings {
    override val dataStore: DataStore<Preferences> = context.dataStore

    private val json = settingsJson
    internal val modelPreferenceStore = SettingsModelPreferenceStore(context.dataStore, json)
    val taskBackups = TaskBackupStore(context.dataStore)
    val chatBackups = ChatBackupStore(context.dataStore)
    val keepGoing = KeepGoingStore(context.dataStore)
    val workChecks = WorkChecksStore(context.dataStore)
    val supportCard = SupportCardStore(context.dataStore)
    val contextLimits = ContextLimitStore(context.dataStore)
    val spending = SpendingStore(context.dataStore)
    val compactMedia = CompactMediaStore(context.dataStore)
    val notebook = NotebookStore(context.dataStore)
    val servers = ServerTuningStore(context.dataStore)
    val chatList = ChatListStore(context.dataStore)
    val foldables = FoldSettingsStore(context.dataStore)
    internal val backupParts = BackupParts()
    internal val backupPreferenceStore = SettingsBackupPreferenceStore(context.dataStore)
    internal val systemPromptStore = SettingsSystemPromptStore(context.dataStore, json)
    internal val shellDeviceStore = SettingsShellDeviceStore(context.dataStore, json)
    internal val attachmentStore = SettingsAttachmentStore(context.dataStore)
    internal val localInferenceStore = SettingsLocalInferenceStore(context.dataStore)
    internal val providerListStore = ProviderListStore(context.dataStore, json)
    internal val providerEditorStore = ProviderEditorStore(context.dataStore, json, providerListStore)

    companion object {
        const val DEFAULT_PROXY_HOST = "127.0.0.1"
        const val DEFAULT_PROXY_PORT = "7890"
        const val DEFAULT_PROXY_BYPASS =
            "localhost\n127.0.0.1\n10.0.0.0/8\n172.16.0.0/12\n192.168.0.0/16\n::1"
    }

    val selectedModel: Flow<String> = modelPreferenceStore.selectedModel
    val anthropicCacheEnabled: Flow<Boolean> = modelPreferenceStore.anthropicCacheEnabled
    val anthropicCacheTtl: Flow<String> = modelPreferenceStore.anthropicCacheTtl
    suspend fun saveAnthropicCacheEnabled(enabled: Boolean) = modelPreferenceStore.saveAnthropicCacheEnabled(enabled)
    suspend fun saveAnthropicCacheTtl(ttl: String) = modelPreferenceStore.saveAnthropicCacheTtl(ttl)
    suspend fun updateCustomProviderCache(providerId: String, enabled: Boolean? = null, ttl: String? = null) =
        modelPreferenceStore.updateCustomProviderCache(providerId, enabled, ttl)
    val providerBaseUrls: Flow<Map<String, String>> = modelPreferenceStore.providerBaseUrls
    val customEndpointResolutions: Flow<Map<String, CustomEndpointResolution>> = modelPreferenceStore.customEndpointResolutions
    val availableModels: Flow<Map<String, List<String>>> = modelPreferenceStore.availableModels
    val customModels: Flow<Set<String>> = modelPreferenceStore.customModels
    val enabledModels: Flow<Set<String>> = modelPreferenceStore.enabledModels
    val modelAliases: Flow<Map<String, String>> = modelPreferenceStore.modelAliases
    val modelProviderNames: Flow<Map<String, Boolean>> = modelPreferenceStore.modelProviderNames
    val apiKeys: Flow<List<ApiKeyEntry>> = modelPreferenceStore.apiKeys
    val activeApiKeyIds: Flow<Map<String, String>> = modelPreferenceStore.activeApiKeyIds

    val systemPrompts: Flow<List<SystemPromptEntry>> = systemPromptStore.systemPrompts
    val activeSystemPromptId: Flow<String?> = systemPromptStore.activeSystemPromptId

    val attachmentModes = attachmentStore.modes
    val imageQuality = ImageQualitySettingsStore(context.dataStore)
    val speechRecognition = SpeechRecognitionSettingsStore(context.dataStore)
    val textToSpeech = TextToSpeechSettingsStore(context.dataStore)
    val conversationSettings: Flow<Map<String, ConversationSettings>> =
        context.dataStore.data.map { preferences -> decodeConversationSettings(preferences, json) }
    val localChatModels: Flow<List<LocalChatModelConfig>> = modelPreferenceStore.localChatModels
    val phoneUse = com.newoether.agora.phone.PhoneUseSettingsStore(context.dataStore)
    val localModelIdleRetentionMinutes: Flow<Int> = modelPreferenceStore.localModelIdleRetentionMinutes
    val localLowContextModeEnabled: Flow<Boolean> = modelPreferenceStore.localLowContextModeEnabled
    val localToolIncapableModels: Flow<Set<String>> = modelPreferenceStore.localToolIncapableModels
    val localInferenceThreads: Flow<Int> = localInferenceStore.inferenceThreads
    val localKvCacheType: Flow<String> = localInferenceStore.kvCacheType
    suspend fun markLocalToolIncapableTemplate(modelId: String) =
        modelPreferenceStore.markLocalToolIncapable(modelId)
    val customProviders: Flow<List<CustomProviderConfig>> = modelPreferenceStore.customProviders

    val plan = PlanPreferences(context)
    val subagentEnabledModels: Flow<Set<String>?> = modelPreferenceStore.subagentEnabledModels
    val subagentRecommendedModel: Flow<String?> = modelPreferenceStore.subagentRecommendedModel
    val subagentModelIds: Flow<Set<String>> = modelPreferenceStore.subagentModelIds
    suspend fun addSubagentModels(models: Set<String>) = modelPreferenceStore.addSubagentModels(models)
    suspend fun removeSubagentModel(model: String) = modelPreferenceStore.removeSubagentModel(model)
    suspend fun saveSubagentEnabledModels(models: Set<String>?, merge: Boolean = false) =
        modelPreferenceStore.saveSubagentEnabledModels(models, merge)
    suspend fun saveSubagentRecommendedModel(model: String?) = modelPreferenceStore.saveSubagentRecommendedModel(model)
    val shellDevices: Flow<List<ShellDeviceConfig>> =
        context.dataStore.data.map { preferences -> decodeEncryptedShellDevices(preferences, json) }
    // ── Auto Backup ───────────────────────────────────────────
    val autoBackupEnabled: Flow<Boolean> = backupPreferenceStore.autoBackupEnabled
    val autoBackupPeriodHours: Flow<Int> = backupPreferenceStore.autoBackupPeriodHours
    val autoBackupCategories: Flow<String> = backupPreferenceStore.autoBackupCategories
    val autoBackupDirectory: Flow<String> = backupPreferenceStore.autoBackupDirectory
    val autoDeleteEnabled: Flow<Boolean> = backupPreferenceStore.autoDeleteEnabled
    val autoBackupEncrypted: Flow<Boolean> = backupPreferenceStore.autoBackupEncrypted
    val autoDeletePeriodHours: Flow<Int> = backupPreferenceStore.autoDeletePeriodHours
    val lastBackupTimestamp: Flow<Long> = backupPreferenceStore.lastBackupTimestamp
    val lastModelsFetchFingerprint: Flow<String> = modelPreferenceStore.lastModelsFetchFingerprint

    suspend fun saveProviderBaseUrl(provider: String, url: String) =
        modelPreferenceStore.saveProviderBaseUrl(provider, url)

    suspend fun saveProviderBaseUrls(urls: Map<String, String>) =
        modelPreferenceStore.saveProviderBaseUrls(urls)

    suspend fun saveCustomEndpointResolution(
        provider: String,
        resolution: CustomEndpointResolution?,
    ) = modelPreferenceStore.saveCustomEndpointResolution(provider, resolution)

    suspend fun renameCustomEndpointResolution(oldName: String, newName: String) =
        modelPreferenceStore.renameCustomEndpointResolution(oldName, newName)

    suspend fun saveSelectedModel(model: String) =
        modelPreferenceStore.saveSelectedModel(model)

    suspend fun saveAvailableModels(provider: String, models: List<String>) =
        modelPreferenceStore.saveAvailableModels(provider, models)

    suspend fun renameProviderModelReferences(oldName: String, newName: String) = modelPreferenceStore.renameProviderModelReferences(oldName, newName)

    suspend fun saveCustomModels(models: Set<String>) =
        modelPreferenceStore.saveCustomModels(models)

    suspend fun addCustomModel(modelId: String, alias: String, showProviderName: Boolean = providerNameShownByDefault(modelId)) =
        modelPreferenceStore.addCustomModel(modelId, alias, showProviderName)

    suspend fun replaceCustomModel(
        oldModelId: String,
        newModelId: String?,
        alias: String,
        showProviderName: Boolean? = null,
    ) = modelPreferenceStore.replaceCustomModel(oldModelId, newModelId, alias, showProviderName)

    suspend fun saveEnabledModels(models: Set<String>) =
        modelPreferenceStore.saveEnabledModels(models)

    suspend fun saveModelAliases(aliases: Map<String, String>) =
        modelPreferenceStore.saveModelAliases(aliases)

    suspend fun updateModelAlias(modelId: String, alias: String, showProviderName: Boolean? = null) =
        modelPreferenceStore.updateModelAlias(modelId, alias, showProviderName)

    suspend fun saveModelProviderNames(values: Map<String, Boolean>, replace: Boolean = true) =
        modelPreferenceStore.saveModelProviderNames(values, replace)

    suspend fun synchronizeLocalModelAliases(aliases: Map<String, String>) =
        modelPreferenceStore.synchronizeLocalModelAliases(aliases)

    suspend fun removeModelAliasesForProvider(providerId: String) =
        modelPreferenceStore.removeModelAliasesForProvider(providerId)

    suspend fun saveApiKeys(keys: List<ApiKeyEntry>) =
        modelPreferenceStore.saveApiKeys(keys)

    suspend fun saveActiveApiKeyIds(ids: Map<String, String>) =
        modelPreferenceStore.saveActiveApiKeyIds(ids)

    suspend fun setActiveApiKeyId(provider: String, id: String?) =
        modelPreferenceStore.setActiveApiKeyId(provider, id)

    suspend fun renameApiKeyProvider(oldProvider: String, newProvider: String) =
        modelPreferenceStore.renameApiKeyProvider(oldProvider, newProvider)

    suspend fun saveSystemPrompts(prompts: List<SystemPromptEntry>) = systemPromptStore.save(prompts)
    suspend fun initializeFirstInstallDefaults(
        locale: Locale = Locale.getDefault(),
        now: Long = System.currentTimeMillis()
    ) = systemPromptStore.initialize(locale, now)

    suspend fun setActiveSystemPromptId(id: String?) = systemPromptStore.setActive(id)
    suspend fun saveFullVideo(model: String, full: Boolean) = attachmentStore.saveFullVideo(model, full)
    suspend fun saveAttachmentMode(type: String, link: Boolean, video: VideoDefault? = null) = attachmentStore.save(type, link, video)
    fun mirrorAppLanguage(language: String) = com.newoether.agora.ActivityLanguage.persist(context, language)
    suspend fun saveAppLanguage(language: String) { mirrorAppLanguage(language); dataStore.edit { it[APP_LANGUAGE] = language } }
    suspend fun saveConversationSettings(
        conversationId: String,
        settings: ConversationSettings?,
    ): Map<String, ConversationSettings> {
        var updated: Map<String, ConversationSettings> = emptyMap()
        context.dataStore.edit { prefs ->
            val map = decodeConversationSettings(prefs, json).toMutableMap()
            if (settings == null || settings.isAllNull()) map.remove(conversationId)
            else map[conversationId] = settings.normalizedServiceTier()
            updated = map.toMap()
            prefs[CONVERSATION_SETTINGS_JSON] = json.encodeToString(map)
        }
        return updated
    }
    suspend fun saveConversationSettingsMap(settings: Map<String, ConversationSettings>) {
        val nonEmpty = settings.filterValues { !it.isAllNull() }
            .mapValues { (_, value) -> value.normalizedServiceTier() }
        context.dataStore.edit { prefs ->
            if (nonEmpty.isEmpty()) {
                prefs.remove(CONVERSATION_SETTINGS_JSON)
            } else {
                prefs[CONVERSATION_SETTINGS_JSON] = json.encodeToString(nonEmpty)
            }
        }
    }
    suspend fun saveLocalChatModels(models: List<LocalChatModelConfig>) =
        modelPreferenceStore.saveLocalChatModels(models)

    suspend fun saveLocalModelIdleRetentionMinutes(minutes: Int) =
        modelPreferenceStore.saveLocalModelIdleRetentionMinutes(minutes)

    suspend fun saveLocalLowContextModeEnabled(enabled: Boolean) =
        modelPreferenceStore.saveLocalLowContextModeEnabled(enabled)
    suspend fun saveLocalInferenceThreads(threads: Int) = localInferenceStore.saveInferenceThreads(threads)
    suspend fun saveLocalKvCacheType(type: String) = localInferenceStore.saveKvCacheType(type)

    suspend fun saveCustomProviders(providers: List<CustomProviderConfig>) =
        modelPreferenceStore.saveCustomProviders(providers)

    internal suspend fun normalizeCustomProviderIdentities(): List<CustomProviderIdentityMigration> =
        modelPreferenceStore.normalizeCustomProviderIdentities()

    internal suspend fun clearLegacyCustomProviderNames(
        completed: List<CustomProviderIdentityMigration>,
    ) = modelPreferenceStore.clearLegacyCustomProviderNames(completed)

    suspend fun saveShellDevices(devices: List<ShellDeviceConfig>) {
        context.dataStore.edit { it[SHELL_DEVICES_JSON] = encryptShellDevices(devices, json) }
    }
    suspend fun incrementMessagesSent() {
        context.dataStore.edit { it[TOTAL_MESSAGES_SENT] = (it[TOTAL_MESSAGES_SENT] ?: 0) + 1 }
    }

    // ── Auto Backup ───────────────────────────────────────────
    suspend fun saveAutoBackupEnabled(enabled: Boolean) = backupPreferenceStore.saveAutoBackupEnabled(enabled)
    suspend fun saveAutoBackupPeriodHours(hours: Int) = backupPreferenceStore.saveAutoBackupPeriodHours(hours)
    suspend fun saveAutoBackupCategories(categories: String) = backupPreferenceStore.saveAutoBackupCategories(categories)
    suspend fun saveAutoBackupDirectory(path: String) = backupPreferenceStore.saveAutoBackupDirectory(path)
    suspend fun saveAutoBackupPassword(password: String?): Boolean = backupPreferenceStore.saveAutoBackupPassword(password)
    suspend fun autoBackupPassword(): String? = backupPreferenceStore.snapshot().password()
    suspend fun saveAutoDeleteEnabled(enabled: Boolean) = backupPreferenceStore.saveAutoDeleteEnabled(enabled)
    suspend fun saveAutoDeletePeriodHours(hours: Int) = backupPreferenceStore.saveAutoDeletePeriodHours(hours)
    suspend fun saveLastBackupTimestamp(timestamp: Long) = backupPreferenceStore.saveLastBackupTimestamp(timestamp)
    suspend fun saveLastModelsFetchFingerprint(fingerprint: String) =
        modelPreferenceStore.saveLastModelsFetchFingerprint(fingerprint)

    /**
     * Clears only settings that are portable across devices. Secrets, conversation-scoped
     * overrides, local model files, sandbox state, onboarding metadata, and auto-backup
     * configuration are deliberately outside this reset boundary.
     *
     * Composite portable records (remote embedding models, shell devices, MCP servers, and the
     * custom font) are rebuilt separately by the importer so device-local records and credentials
     * can be retained or cleared according to their own import category.
     */
    suspend fun resetPortableSettingsForImport() {
        mirrorAppLanguage("system")
        context.dataStore.edit { prefs ->
            clearPortableSettings(prefs)
        }
    }
    suspend fun invalidatePortableModelCaches() =
        modelPreferenceStore.invalidatePortableModelCaches()
}
