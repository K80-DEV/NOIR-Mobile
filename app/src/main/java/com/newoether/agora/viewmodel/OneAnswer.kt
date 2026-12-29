package com.newoether.agora.viewmodel

import com.newoether.agora.api.HttpClient
import com.newoether.agora.api.ProviderConfig
import com.newoether.agora.api.StreamEvent
import com.newoether.agora.data.anthropicCacheTtlForProvider
import com.newoether.agora.data.isAnthropicCacheEnabledForProvider
import com.newoether.agora.data.RequestUsageTracker
import com.newoether.agora.data.SpendingGuard
import com.newoether.agora.data.local.UsageLedgerSource
import com.newoether.agora.data.repository.SettingsRepository
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.ContextBudget
import com.newoether.agora.model.MessageStatus
import com.newoether.agora.model.ModelId
import com.newoether.agora.model.Participant
import java.io.IOException

/** One question to one of the chat models, outside of any chat. */
internal suspend fun oneAnswer(settings: SettingsRepository, providers: ProviderRegistry, model: String, rules: String, question: String): String {
    settings.awaitInitialLoad()
    providers.awaitInitialSync()
    val name = providers.providerForModel(model)
    val key = settings.awaitActiveKey(name)?.takeIf { it.isNotBlank() } ?: settings.resolveActiveKey(name).orEmpty()
    val provider = providers.getInstanceOrNull(name)
    if (provider == null || !providers.isConfigured(name, key)) throw IOException(providers.whyNot(name))
    val id = ModelId.parse(providers.canonicalModelId(model)).modelName
    val custom = settings.customProviders.value
    val config = ProviderConfig(
        apiKey = key, modelId = id, systemPrompt = rules,
        // A long text must fit, with room for the answer.
        maxContextWindow = ContextBudget.normalize(maxOf(ContextBudget.MIN_TOKENS, (rules.length + question.length) / 2 + 2000)),
        thinkingEnabled = false, baseUrl = providers.getEffectiveBaseUrl(name),
        anthropicCacheEnabled = isAnthropicCacheEnabledForProvider(name, settings.anthropicCacheEnabled.value, custom),
        anthropicCacheTtl = anthropicCacheTtlForProvider(name, settings.anthropicCacheTtl.value, custom),
        engine = settings.serverPlan(name, providers.getEffectiveBaseUrl(name)).copy(aside = true).fields(),
    )
    val answer = StringBuilder()
    var problem: String? = null
    val usage = RequestUsageTracker()
    val whole = ModelId(name, id).prefixed
    try {
        HttpClient.withStreamScope(scope = null) {
            SpendingGuard.guard(whole, provider.generateResponse(listOf(ChatMessage(text = question, participant = Participant.USER, status = MessageStatus.SUCCESS)), config)).collect { event ->
                usage.observe(event)
                when (event) {
                    is StreamEvent.TextChunk -> answer.append(event.text)
                    is StreamEvent.Retrying -> if (event.resetCurrentAttempt) { answer.clear(); problem = null }
                    is StreamEvent.Error -> problem = event.message
                    else -> Unit
                }
            }
        }
    } finally {
        usage.record(name, whole, UsageLedgerSource.CHAT)
    }
    problem?.let { throw IOException(it) }
    return answer.toString()
}
