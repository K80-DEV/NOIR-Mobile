package com.newoether.agora.data

import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import java.io.File

internal data class RestoredCustomFont(
    val path: String,
    val displayName: String,
)

/**
 * The explicit cross-device settings allowlist used by native backup v4.
 *
 * Nothing enters this object merely because it lives in DataStore. Derived model catalogs,
 * device-local paths/models/sandbox state, app lifecycle metadata, backup scheduling, secrets,
 * and per-conversation overrides are intentionally absent.
 */
internal fun importedContextCompactThresholdPercent(value: Int?): Int? =
    value?.takeIf(CONTEXT_COMPACT_THRESHOLD_PERCENT_RANGE::contains)

internal object PortableSettingsArchive {
    private val json = settingsJson

    suspend fun toJsonObject(
        sm: SettingsManager,
        customFontIncluded: Boolean,
    ): JsonObject = buildJsonObject {
        putAppearance(sm)
        putChatDisplay(sm)
        putContext(sm)
        putGeneration(sm)
        putTitle(sm)
        putImage(sm)
        putMemoryAndSearch(sm)
        putWeb(sm)
        putTools(sm)
        putApp(sm)

        put("selectedModel", JsonPrimitive(sm.selectedModel.first()))
        putEncoded("customModels", sm.customModels.first())
        putEncoded("enabledModels", sm.enabledModels.first())
        putEncoded("modelAliases", sm.modelAliases.first())
        putEncoded("modelProviderNames", sm.modelProviderNames.first())
        putEncoded("contextLimits", sm.contextLimits.limits.first())
        putEncoded("spending", sm.spending.settings.first())
        putEncoded("contextCompactMedia", sm.compactMedia.settings.first())
        putEncoded("chatNotebook", sm.notebook.settings.first())
        putEncoded("serverTuning", sm.servers.servers.first())
        put("anthropicCacheEnabled", JsonPrimitive(sm.anthropicCacheEnabled.first()))
        put("anthropicCacheTtl", JsonPrimitive(sm.anthropicCacheTtl.first()))
        putEncoded("providerBaseUrls", sm.providerBaseUrls.first())
        val remoteEmbeddingModels = sm.embeddingModels.first()
            .mapNotNull(EmbeddingModelConfig::asPortableRemoteConfig)
        putEncoded("remoteEmbeddingModels", remoteEmbeddingModels)
        val activeEmbeddingId = sm.activeEmbeddingModelId.first()
            .takeIf { activeId -> remoteEmbeddingModels.any { it.id == activeId } }
        putNullableString("activeRemoteEmbeddingModelId", activeEmbeddingId)

        val imageQuality = sm.imageQuality.settings.first()
        put("imageQualityMode", JsonPrimitive(imageQuality.mode))
        put("imageQualityMaxLongEdge", JsonPrimitive(imageQuality.customMaxLongEdge))
        put("imageQualityJpegQuality", JsonPrimitive(imageQuality.customJpegQuality))
        SpeechRecognitionPortableSettings.export(sm.speechRecognition).forEach { (key, value) -> put(key, value) }
        TextToSpeechPortableSettings.export(sm.textToSpeech).forEach { (key, value) -> put(key, value) }
        put("goalEnabled", JsonPrimitive(sm.plan.goalEnabled.first()))
        put("planAfterCompact", JsonPrimitive(sm.plan.planAfterCompact.first()))
        val subagentMaxTotal = sm.subagentMaxTotal.first()
        put("subagentMaxTotal", JsonPrimitive(subagentMaxTotal))
        put(
            "subagentMaxConcurrent",
            JsonPrimitive(normalizeSubagentMaxConcurrent(sm.subagentMaxConcurrent.first(), subagentMaxTotal)),
        )
        putEncoded("subagentEnabledModels", sm.subagentEnabledModels.first())
        putNullableString("subagentRecommendedModel", sm.subagentRecommendedModel.first())
        putEncoded("shellDevices", sm.shellDevices.first().map(ShellDeviceConfig::withoutSecrets))
        putEncoded("taskBackupModels", sm.taskBackups.models.first())
        putEncoded("chatBackups", sm.chatBackups.settings.first())
        put("keepGoing", JsonPrimitive(sm.keepGoing.enabled.first()))
        put("supportCard", JsonPrimitive(sm.supportCard.wanted.first()))
        putEncoded("workChecks", sm.workChecks.options.first())
        putEncoded("customProviders", sm.customProviders.first())
        putEncoded("providerList", sm.providerListStore.providerList.first())
        putEncoded("hiddenProviderModels", sm.providerListStore.hiddenProviderModels.first())
        putEncoded("providersOff", sm.providerListStore.providersOff.first())
        put("mcpToolsEnabled", JsonPrimitive(sm.mcpToolsEnabled.first()))
        put("uiFontScalePercent", JsonPrimitive(sm.uiFontScalePercent.first()))
        put("chatFontScalePercent", JsonPrimitive(sm.chatFontScalePercent.first()))
        put("codeBlockFontSizeSp", JsonPrimitive(sm.codeBlockFontSizeSp.first()))
        put("sidebarWidthDp", JsonPrimitive(sm.sidebarWidthDp.first()))
        put("agentName", JsonPrimitive(sm.agentName.first()))
        putEncoded("foldables", sm.foldables.settings.first())
        sm.backupParts.save().forEach(::put)
        val fontPreference = sm.fontPreference.first()
        put(
            "fontPreference",
            JsonPrimitive(
                if (fontPreference == "custom" && !customFontIncluded) {
                    "app_default"
                } else {
                    fontPreference
                },
            ),
        )
        if (customFontIncluded) {
            put("customFontName", JsonPrimitive(sm.customFontName.first()))
        }

        putNullableString("activeSystemPromptId", sm.activeSystemPromptId.first())
    }

    /**
     * Restores only keys present in [obj]. MERGE therefore cannot reset fields absent from an old
     * archive. REPLACE first clears the portable allowlist, so absent fields resolve to current app
     * defaults without touching device-local or secret state.
     */
    suspend fun restoreFromJsonObject(
        obj: JsonObject,
        sm: SettingsManager,
        replace: Boolean,
        allowLegacySecrets: Boolean,
        restoredCustomFont: RestoredCustomFont?,
        resolveSystemPromptId: (String?) -> String?,
    ): List<String> {
        val warnings = mutableListOf<String>()
        warnings += sm.backupParts.restore(obj)
        val previousShellDevices = sm.shellDevices.first()
        val previousMcpServers = sm.mcpServers.first()
        val previousEmbeddingModels = sm.embeddingModels.first()
        val previousSpeech = sm.speechRecognition.snapshot()
        val previousTts = sm.textToSpeech.snapshot()
        val previousFontPath = sm.customFontPath.first()
        val previousFontName = sm.customFontName.first()
        val previousCustomProviders = sm.customProviders.first()
        val cacheRecords = listOf(obj) + (obj["customProviders"] as? JsonArray)
            .orEmpty().mapNotNull { it as? JsonObject }
        cacheRecords.forEach { record ->
            record["anthropicCacheTtl"]?.let { value ->
                require(value is JsonPrimitive && value.isString && value.content in setOf("5m", "1h")) {
                    "Invalid Anthropic cache duration"
                }
            }
            record["anthropicCacheEnabled"]?.let { value ->
                require(value is JsonPrimitive && !value.isString && value.booleanOrNull != null) {
                    "Invalid Anthropic cache switch"
                }
            }
        }
        obj["imageQualityMode"]?.let { value ->
            require(value is JsonPrimitive && value.isString) { "Invalid image quality mode" }
        }
        listOf("imageQualityMaxLongEdge", "imageQualityJpegQuality").forEach { key ->
            obj[key]?.let { value ->
                require(value is JsonPrimitive && !value.isString && value.intOrNull != null) {
                    "Invalid image quality integer"
                }
            }
        }
        val importedCacheTtl = obj.string("anthropicCacheTtl")
        val importedProviderIdentities = prepareImportedCustomProviders(
            raw = obj.decode<List<CustomProviderConfig>>("customProviders").orEmpty(),
            existing = previousCustomProviders,
            replace = replace,
        )
        if (importedProviderIdentities.rejected.isNotEmpty()) {
            warnings += "skipped invalid custom provider name(s): " +
                importedProviderIdentities.rejected.joinToString { it.name }
        }
        fun remapModel(modelId: String): String = modelId.remapProviderReference(
            importedProviderIdentities.modelReferenceRemap,
        )
        fun remapProvider(reference: String): String = remapModel("$reference:model").removeSuffix(":model")

        if (replace) sm.resetPortableSettingsForImport()
        with(SettingsImport(obj, sm, replace, ::remapModel)) {
            restoreAppearance()
            restoreChatDisplay()
            restoreContext()
            restoreGeneration()
            restoreTitle()
            restoreImage()
            restoreMemoryAndSearch()
            restoreWeb()
            restoreTools()
            restoreApp()
        }
        obj.boolean("anthropicCacheEnabled")?.let { sm.saveAnthropicCacheEnabled(it) }
        importedCacheTtl?.let { sm.saveAnthropicCacheTtl(it) }

        obj.string("selectedModel")?.let { sm.saveSelectedModel(remapModel(it)) }

        obj.decode<Set<String>>("customModels")?.let { imported ->
            val remapped = imported.mapTo(linkedSetOf(), ::remapModel)
            val value = if (replace) remapped else sm.customModels.first() + remapped
            sm.saveCustomModels(value)
        }
        obj.decode<Set<String>>("enabledModels")?.let { imported ->
            val remapped = imported.mapTo(linkedSetOf(), ::remapModel)
            val value = if (replace) remapped else sm.enabledModels.first() + remapped
            sm.saveEnabledModels(value)
        }
        obj.decode<Map<String, String>>("modelAliases")?.let { imported ->
            val remapped = imported.entries.associateTo(linkedMapOf()) { (modelId, alias) ->
                remapModel(modelId) to alias
            }
            val value = if (replace) remapped else sm.modelAliases.first() + remapped
            sm.saveModelAliases(value)
        }
        obj.decode<Map<String, Boolean>>("modelProviderNames")?.let { imported ->
            sm.saveModelProviderNames(
                remapModelPreferenceKeys(imported, importedProviderIdentities.modelReferenceRemap),
                replace = replace,
            )
        }

        val renamed = importedProviderIdentities.modelReferenceRemap
        obj.decode<Map<String, Int>>("contextLimits")?.let { remapModelPreferenceKeys(it, renamed) }?.let { imported ->
            sm.contextLimits.save(if (replace) imported else sm.contextLimits.limits.first() + imported)
        }
        obj.decode<SpendingSettings>("spending")?.let { imported ->
            if (replace || sm.spending.settings.first() == SpendingSettings()) {
                sm.spending.save(imported.copy(prices = remapModelPreferenceKeys(imported.prices, renamed)))
            }
        }
        obj.decode<CompactMedia>("contextCompactMedia")?.let { imported -> sm.compactMedia.change { imported } }
        obj.decode<NotebookSettings>("chatNotebook")?.let { imported -> sm.notebook.change { imported } }
        obj.decode<Map<String, ServerTuning>>("serverTuning")?.forEach { (server, imported) ->
            sm.servers.change(renamed[server] ?: server) { if (replace || it == ServerTuning()) imported else it }
        }
        obj.decode<Map<String, String>>("providerBaseUrls")?.let { imported ->
            val remapped = imported.entries.associateTo(linkedMapOf()) { (name, url) ->
                (importedProviderIdentities.providerNameRemap[name] ?: name) to url
            }
            val value = if (replace) remapped else sm.providerBaseUrls.first() + remapped
            sm.saveProviderBaseUrls(value)
        }
        val remoteModelsElement = obj["remoteEmbeddingModels"] ?: obj["embeddingModels"]
        val hasActiveReference = obj.containsKey("activeRemoteEmbeddingModelId") ||
            obj.containsKey("activeEmbeddingModelId")
        if (remoteModelsElement != null || replace || hasActiveReference) {
            val importedRemote = remoteModelsElement
                ?.let { runCatching { json.decodeFromJsonElement<List<EmbeddingModelConfig>>(it) }.getOrNull() }
                .orEmpty()
                .mapNotNull(EmbeddingModelConfig::asPortableRemoteConfig)
            val previousById = previousEmbeddingModels.associateBy { it.id }
            val restoredRemote = importedRemote.map { imported ->
                val legacyKey = if (allowLegacySecrets) {
                    runCatching {
                        json.decodeFromJsonElement<List<EmbeddingModelConfig>>(remoteModelsElement!!)
                            .firstOrNull { it.id == imported.id }
                            ?.remoteApiKey
                    }.getOrNull().orEmpty()
                } else {
                    ""
                }
                imported.copy(
                    remoteApiKey = legacyKey.ifBlank {
                        previousById[imported.id]?.remoteApiKey.orEmpty()
                    },
                    localFilePath = "",
                )
            }
            val existingLocal = previousEmbeddingModels.filter { it.type == EmbeddingModelType.LOCAL }
            val finalRemote = if (replace) {
                restoredRemote
            } else {
                mergeById(
                    previousEmbeddingModels.filter { it.type == EmbeddingModelType.REMOTE },
                    restoredRemote,
                ) { it.id }
            }
            val finalModels = existingLocal + finalRemote
            sm.saveEmbeddingModels(finalModels)

            val requestedActive = when {
                obj.containsKey("activeRemoteEmbeddingModelId") ->
                    obj.nullableString("activeRemoteEmbeddingModelId")
                // v1-v3 compatibility.
                obj.containsKey("activeEmbeddingModelId") -> obj.string("activeEmbeddingModelId")
                else -> null
            }
            val previousActive = sm.activeEmbeddingModelId.first()
            val active = requestedActive
                ?.takeIf { requested -> finalRemote.any { it.id == requested } }
                ?: previousActive.takeIf { previous ->
                    finalModels.any {
                        it.id == previous &&
                            (it.type == EmbeddingModelType.LOCAL || (!replace && !hasActiveReference))
                    }
                }
                .orEmpty()
            sm.setActiveEmbeddingModelId(active)
        }

        obj.string("appLanguage")?.let { sm.saveAppLanguage(it) }
        sm.imageQuality.update(
            mode = obj.string("imageQualityMode"),
            customMaxLongEdge = obj.int("imageQualityMaxLongEdge"),
            customJpegQuality = obj.int("imageQualityJpegQuality"),
        )
        SpeechRecognitionPortableSettings.restore(obj, sm.speechRecognition, previousSpeech, replace)
        TextToSpeechPortableSettings.restore(obj, sm.textToSpeech, previousTts, replace)
        obj.boolean("goalEnabled")?.let { sm.plan.saveGoalEnabled(it) }
        obj.boolean("planAfterCompact")?.let { sm.plan.savePlanAfterCompact(it) }
        val subagentMaxTotal = obj.int("subagentMaxTotal")
        val subagentMaxConcurrent = obj.int("subagentMaxConcurrent")
        if (subagentMaxTotal != null || subagentMaxConcurrent != null) {
            sm.saveSubagentLimits(subagentMaxTotal, subagentMaxConcurrent)
        }
        obj.decode<Set<String>>("subagentEnabledModels")?.let { imported ->
            sm.saveSubagentEnabledModels(imported.mapTo(linkedSetOf(), ::remapModel), merge = !replace)
        }
        obj.nullableString("subagentRecommendedModel")?.let(::remapModel)?.let { recommended ->
            if (recommended in sm.subagentModelIds.first()) {
                sm.saveSubagentRecommendedModel(recommended)
            }
        }
        val shellElement = obj["shellDevices"]
        if (shellElement != null || replace) {
            val decoded = shellElement
                ?.let { runCatching { json.decodeFromJsonElement<List<ShellDeviceConfig>>(it) }.getOrNull() }
                .orEmpty()
            val previousById = previousShellDevices.associateBy { it.id }
            val imported = decoded.map { raw ->
                val existing = previousById[raw.id]
                raw.copy(
                    apiKey = if (allowLegacySecrets) raw.apiKey else existing?.apiKey.orEmpty(),
                    sshPassword = if (allowLegacySecrets) {
                        raw.sshPassword
                    } else {
                        existing?.sshPassword.orEmpty()
                    },
                    // Private keys were introduced after secrets moved out of structural settings.
                    // Even legacy mode cannot authorize a settings-embedded private key.
                    sshPrivateKey = existing?.sshPrivateKey.orEmpty(),
                    sshKeyPassphrase = existing?.sshKeyPassphrase.orEmpty(),
                )
            }
            sm.saveShellDevices(
                if (replace) imported else mergeById(previousShellDevices, imported) { it.id },
            )
        }
        obj["taskBackupModels"]?.let { decodeModelList(it.toString()).mapNotNull(::remapModel) }?.let { imported ->
            if (replace || sm.taskBackups.models.first().isEmpty()) sm.taskBackups.save(imported)
        }
        obj.decode<ChatBackupSettings>("chatBackups")?.let { imported ->
            if (replace || sm.chatBackups.settings.first().models.isEmpty()) {
                sm.chatBackups.save(imported.copy(models = imported.models.mapNotNull(::remapModel)))
            }
        }
        obj.boolean("keepGoing")?.let { sm.keepGoing.save(it) }
        obj.boolean("supportCard")?.let { sm.supportCard.save(it) }
        obj.decode<com.newoether.agora.viewmodel.work.WorkOptions>("workChecks")?.let { imported -> sm.workChecks.change { imported } }
        if (obj.containsKey("customProviders")) {
            val value = if (replace) {
                importedProviderIdentities.providers
            } else {
                mergeById(
                    previousCustomProviders,
                    importedProviderIdentities.providers,
                ) { it.providerId }
            }
            sm.saveCustomProviders(value)
        }
        // After custom Providers, URLs and enabled models, so derivation and parking see them.
        sm.providerListStore.restoreImported(
            importedList = obj.decode<List<String>>("providerList")
                ?.map { importedProviderIdentities.providerNameRemap[it] ?: it },
            importedHidden = obj.decode<Map<String, Set<String>>>("hiddenProviderModels")
                .orEmpty()
                .entries.associate { (provider, models) -> remapProvider(provider) to models.mapTo(linkedSetOf(), ::remapModel) },
            importedOff = obj.decode<Set<String>>("providersOff").orEmpty().mapTo(linkedSetOf(), ::remapProvider),
            knownCustom = previousCustomProviders.mapTo(hashSetOf()) { it.providerId },
            replace = replace,
        )

        obj.boolean("mcpToolsEnabled")?.let { sm.saveMcpToolsEnabled(it) }
        val mcpElement = obj["mcpServers"]
        if (mcpElement != null || replace) {
            val decoded = mcpElement
                ?.let { runCatching { json.decodeFromJsonElement<List<McpServerConfig>>(it) }.getOrNull() }
                .orEmpty()
            val previousById = previousMcpServers.associateBy { it.id }
            val imported = decoded.map { raw ->
                val existing = previousById[raw.id]
                raw.copy(
                    headers = if (allowLegacySecrets) raw.headers else existing?.headers.orEmpty(),
                )
            }
            sm.saveMcpServers(
                if (replace) imported else mergeById(previousMcpServers, imported) { it.id },
            )
        }

        restoreFont(
            obj = obj,
            sm = sm,
            replace = replace,
            restoredCustomFont = restoredCustomFont,
            previousFontPath = previousFontPath,
            previousFontName = previousFontName,
        )

        val activePromptKey = when {
            obj.containsKey("activeSystemPromptId") -> "activeSystemPromptId"
            obj.containsKey("active_system_prompt_id") -> "active_system_prompt_id"
            else -> null
        }
        if (activePromptKey != null) {
            sm.setActiveSystemPromptId(
                resolveSystemPromptId(obj.nullableString(activePromptKey)),
            )
        } else if (replace) {
            sm.setActiveSystemPromptId(null)
        }

        sm.invalidatePortableModelCaches()
        return warnings
    }

    private suspend fun restoreFont(
        obj: JsonObject,
        sm: SettingsManager,
        replace: Boolean,
        restoredCustomFont: RestoredCustomFont?,
        previousFontPath: String,
        previousFontName: String,
    ) {
        obj.boolean("messageNavigation")?.let { sm.saveMessageNavigation(it) }
        obj.int("uiFontScalePercent")?.let { sm.saveUiFontScalePercent(it) }
        obj.int("chatFontScalePercent")?.let { sm.saveChatFontScalePercent(it) }
        obj.int("codeBlockFontSizeSp")?.let { sm.saveCodeBlockFontSizeSp(it) }
        obj.int("sidebarWidthDp")?.let { sm.saveSidebarWidthDp(it) }
        obj.string("agentName")?.let { sm.saveAgentName(it) }
        obj.decode<FoldSettings>("foldables")?.let { imported -> sm.foldables.change { imported } }
        if (obj.containsKey("fontPreference") || replace) {
            val requestedPreference = obj.string("fontPreference") ?: "app_default"
            when {
                restoredCustomFont != null -> {
                    sm.saveCustomFontPath(restoredCustomFont.path)
                    sm.saveCustomFontName(restoredCustomFont.displayName)
                    sm.saveFontPreference(requestedPreference)
                }
                requestedPreference == "custom" &&
                    previousFontPath.isNotBlank() &&
                    File(previousFontPath).isFile -> {
                    sm.saveCustomFontPath(previousFontPath)
                    sm.saveCustomFontName(previousFontName)
                    sm.saveFontPreference("custom")
                }
                else -> {
                    if (replace) {
                        sm.saveCustomFontPath("")
                        sm.saveCustomFontName("")
                    }
                    sm.saveFontPreference(
                        if (requestedPreference == "custom") "app_default" else requestedPreference,
                    )
                }
            }
        }
    }

    private fun <T, K> mergeById(
        existing: List<T>,
        imported: List<T>,
        key: (T) -> K,
    ): List<T> {
        val merged = LinkedHashMap<K, T>()
        existing.forEach { merged[key(it)] = it }
        imported.forEach { merged[key(it)] = it }
        return merged.values.toList()
    }

    internal data class ImportedCustomProviderIdentities(
        val providers: List<CustomProviderConfig>,
        val rejected: List<CustomProviderConfig>,
        val modelReferenceRemap: Map<String, String>,
        val providerNameRemap: Map<String, String>,
    )

    internal fun prepareImportedCustomProviders(
        raw: List<CustomProviderConfig>,
        existing: List<CustomProviderConfig>,
        replace: Boolean,
    ): ImportedCustomProviderIdentities {
        val sanitization = CustomProviderNamePolicy.sanitize(raw)
        require(raw.all { it.anthropicCacheTtl == "5m" || it.anthropicCacheTtl == "1h" }) {
            "Invalid Anthropic cache duration"
        }
        val occupied = if (replace) linkedSetOf() else existing
            .mapTo(linkedSetOf(), CustomProviderConfig::providerId)
        val normalized = mutableListOf<CustomProviderConfig>()
        val modelRemap = linkedMapOf<String, String>()
        val nameRemap = linkedMapOf<String, String>()

        sanitization.accepted.forEach { imported ->
            val importedReference = imported.id
                .takeIf(CustomProviderIdentityPolicy::isStableId)
                ?: imported.name
            val matching = if (replace) null else existing.firstOrNull { current ->
                (CustomProviderIdentityPolicy.isStableId(imported.id) && current.id == imported.id) ||
                    current.name.equals(imported.name, ignoreCase = true)
            }
            val target = if (matching != null) {
                imported.copy(
                    name = matching.name,
                    id = matching.providerId,
                    legacyNames = buildSet {
                        addAll(matching.legacyNames)
                        addAll(imported.legacyNames)
                        if (importedReference != matching.providerId) add(importedReference)
                    },
                )
            } else {
                CustomProviderIdentityPolicy.normalize(
                    rawProviders = listOf(imported),
                    occupiedIds = occupied,
                ).providers.single()
            }
            occupied += target.providerId
            normalized += target
            modelRemap[importedReference] = target.providerId
            imported.legacyNames.forEach { legacy -> modelRemap[legacy] = target.providerId }
            nameRemap[imported.name] = target.name
        }
        return ImportedCustomProviderIdentities(
            providers = normalized,
            rejected = sanitization.rejected,
            modelReferenceRemap = modelRemap,
            providerNameRemap = nameRemap,
        )
    }
}
