package com.newoether.agora.viewmodel

import com.newoether.agora.api.ProviderRequestResolver
import com.newoether.agora.automation.isLocalModel
import com.newoether.agora.data.ChatBackupStore
import com.newoether.agora.data.modelAliasDisplayName
import com.newoether.agora.data.repository.SettingsRepository
import kotlinx.coroutines.flow.first

/** The backup models that can answer in this chat, each with the settings that it would use itself. */
internal suspend fun ChatBackupStore.capture(
    mainId: String,
    providers: ProviderRegistry,
    settings: SettingsRepository,
    prompt: suspend () -> GenerationPromptTemplate?,
    resolver: (GenerationPromptTemplate, id: String, screenshots: Int) -> ProviderRequestResolver,
    pair: suspend (provider: String, id: String, key: String) -> Pair<GenerationConfig, GenerationContext>,
): ChatBackups? {
    val saved = this.settings.first().takeIf { it.models.isNotEmpty() } ?: return null
    val mayLeave = !providers.isLocalModel(mainId) || cloudAllowed.first()
    val template = prompt()
    val models = saved.models.map(providers::canonicalModelId).distinct().mapNotNull { id ->
        val provider = providers.providerForModel(id)
        val key = settings.resolveActiveKey(provider).orEmpty()
        if (id == mainId || !providers.isConfigured(provider, key)) return@mapNotNull null
        if (!mayLeave && !providers.isLocalModel(id)) return@mapNotNull null
        val (config, context) = pair(provider, id, key)
        val own = if (config.lowContextModeEnabled || template == null) config else config.copy(
            promptTemplate = template,
            requestResolver = resolver(template, id, config.phoneMaxScreenshots),
        )
        BackupModel(id, own, context.acceptsVideo)
    }
    if (models.isEmpty()) return null
    val names = (models.map(BackupModel::id) + mainId).associateWith {
        modelAliasDisplayName(it, settings.modelAliases.value, settings.customProviders.value)
    }
    return ChatBackups(models, names, saved.retryCalls, saved.retryMinutes)
}
