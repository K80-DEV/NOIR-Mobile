package com.newoether.agora.viewmodel

import com.newoether.agora.api.HttpClient
import com.newoether.agora.api.ProviderConfig
import com.newoether.agora.data.PredefinedVariables
import com.newoether.agora.data.PromptItemType
import com.newoether.agora.data.PromptTemplateItem
import com.newoether.agora.data.ServerPlan
import com.newoether.agora.data.isAnthropicCacheEnabledForProvider
import com.newoether.agora.data.isResponsesApiEnabledForProvider
import com.newoether.agora.data.repository.SettingsRepository
import com.newoether.agora.util.Constants
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The stable name under which a server is remembered. Renaming a provider does not change it. */
internal fun SettingsRepository.serverId(providerName: String): String =
    customProviders.value.firstOrNull { it.name == providerName || it.providerId == providerName }?.providerId ?: providerName

/** Models on the phone itself are not servers. */
internal suspend fun SettingsRepository.serverPlan(providerName: String, address: String?): ServerPlan =
    if (providerName == Constants.PROVIDER_LOCAL) ServerPlan() else settingsManager.servers.plan(serverId(providerName), address)

/** True if [other] goes on with a chat that this model has read, and its server reuses that. */
internal fun GenerationConfig.reads(other: GenerationConfig) =
    server.keepsMedia && providerName == other.providerName && modelId == other.modelId

/**
 * The time in the system prompt changes with every request, and then a server reads the whole chat anew.
 * So it stands at each message instead, where it never changes again.
 */
internal fun GenerationPromptTemplate.steadyFor(server: ServerPlan): GenerationPromptTemplate {
    fun PromptTemplateItem.holds(name: String) = type == PromptItemType.PREDEFINED && value == name
    if (!server.steady) return this
    fun List<PromptTemplateItem>.sent() = map {
        when {
            it.holds(PredefinedVariables.TIME) -> it.copy(value = PredefinedVariables.SENT_TIME)
            it.holds(PredefinedVariables.DATE) -> it.copy(value = PredefinedVariables.SENT_DATE)
            else -> it
        }
    }
    val user = userItems.sent()
    val told = systemItems.none { it.holds(PredefinedVariables.TIME) } || user.any { it.holds(PredefinedVariables.SENT_TIME) }
    return copy(
        systemItems = systemItems.map { if (it.holds(PredefinedVariables.TIME)) it.copy(type = PromptItemType.CUSTOM, value = "(stands at each message)") else it },
        userItems = if (told) user else STAMP + user,
        assistantItems = assistantItems.sent(),
    )
}

private val STAMP = listOf(
    PromptTemplateItem(type = PromptItemType.CUSTOM, value = "[Sent "),
    PromptTemplateItem(type = PromptItemType.PREDEFINED, value = PredefinedVariables.SENT_DATE),
    PromptTemplateItem(type = PromptItemType.CUSTOM, value = " "),
    PromptTemplateItem(type = PromptItemType.PREDEFINED, value = PredefinedVariables.SENT_TIME),
    PromptTemplateItem(type = PromptItemType.CUSTOM, value = "]\n"),
)

/**
 * A new chat asks for its title together with the first answer. A server that does one thing at a time
 * would then keep the user waiting, so the title comes afterwards. True if it waited.
 */
internal suspend fun awaitAnswer(server: ServerPlan, chat: ConversationGenerationState?): Boolean {
    if (!server.oneAtATime || chat == null) return false
    withTimeoutOrNull(START_MS) { chat.generating.first { it } } ?: return false
    withTimeoutOrNull(ANSWER_MS) { chat.generating.first { !it } }
    return true
}

private const val START_MS = 5_000L
private const val ANSWER_MS = 20 * 60_000L

/** Tests a server with one of its models and remembers what came out. */
internal suspend fun ChatViewModel.checkServer(providerName: String, model: String, onStep: (ServerChecker.Step) -> Unit) {
    val provider = checkNotNull(getProviderInstanceOrNull(providerName))
    val customs = settings.customProviders.value
    val config = ProviderConfig(
        apiKey = settings.resolveActiveKey(providerName).orEmpty(), modelId = model, baseUrl = serverAddress(providerName),
        thinkingEnabled = settings.thinkingEnabled.value, thinkingLevel = settings.thinkingLevel.value,
        responsesApiEnabled = isResponsesApiEnabledForProvider(providerName, false, customs),
        anthropicCacheEnabled = isAnthropicCacheEnabledForProvider(providerName, settings.anthropicCacheEnabled.value, customs),
    )
    val found = withContext(Dispatchers.IO) {
        HttpClient.withStreamScope(scope = null) { ServerChecker(provider, config, engine = findEngine(config.baseUrl.orEmpty(), config.apiKey)).check { step -> onStep(step) } }
    }
    settings.settingsManager.servers.change(settings.serverId(providerName)) { it.copy(check = found) }
}
