package com.newoether.agora.api

import com.newoether.agora.util.Constants

/**
 * Single source of truth for default API base URLs.
 *
 * - [OPENAI_BASE_URL] is the OpenAI-compatible default reused as the fallback for
 *   embedding / image clients that have no per-provider override configured.
 * - [embeddingBaseUrl] maps an embedding *provider name* to its default base URL.
 *   Note these are embedding providers (Mistral / Voyage / SiliconFlow are
 *   embedding-only and have no chat [LlmProvider] implementation), so their
 *   defaults cannot come from provider classes and are owned here instead.
 */
object ProviderDefaults {
    const val OPENAI_BASE_URL = "https://api.openai.com/v1"

    /** Resolves the base URL for OpenAI-compatible embedding, falling back to the default. */
    fun openAiCompatibleBaseUrl(baseUrls: Map<String, String>): String =
        baseUrls[Constants.PROVIDER_OPENAI] ?: OPENAI_BASE_URL

    /** Where search models without an address of their own are asked: at the provider whose key there is. */
    fun embeddingUrl(keys: Map<String, String>, baseUrls: Map<String, String>): String =
        if (keys[Constants.PROVIDER_OPENAI].isNullOrBlank() && !keys[Constants.PROVIDER_OPEN_ROUTER].isNullOrBlank()) {
            baseUrls[Constants.PROVIDER_OPEN_ROUTER] ?: embeddingBaseUrl(Constants.PROVIDER_OPEN_ROUTER)
        } else openAiCompatibleBaseUrl(baseUrls)

    /**
     * The saved key that belongs to [url], or an empty text. A key is only ever sent to the provider it is for.
     * [keys] and [baseUrls] are by provider name.
     */
    fun embeddingKey(url: String, keys: Map<String, String>, baseUrls: Map<String, String>): String {
        val host = hostOf(url) ?: return ""
        return keys.entries.firstOrNull { (provider, key) ->
            key.isNotBlank() && (hostOf(baseUrls[provider]) == host || hostOf(knownEmbeddingUrl(provider)) == host)
        }?.value.orEmpty()
    }

    /** Without a key these only refuse, so they are not even asked. A server of the user may need none. */
    fun embeddingNeedsKey(url: String): Boolean =
        url.isBlank() || listOf("openai", "mistral", "openrouter", "voyage", "siliconflow", "chutes").any { hostOf(knownEmbeddingUrl(it)) == hostOf(url) }

    private fun hostOf(url: String?): String? =
        url?.let { runCatching { java.net.URI(it.trim()) }.getOrNull() }?.takeIf { it.host != null }?.let { "${it.host.lowercase()}:${it.port}" }

    fun embeddingBaseUrl(provider: String): String = knownEmbeddingUrl(provider) ?: OPENAI_BASE_URL

    private fun knownEmbeddingUrl(provider: String): String? = when (provider.lowercase()) {
        "openai" -> OPENAI_BASE_URL
        "mistral" -> "https://api.mistral.ai/v1"
        "open router", "openrouter" -> "https://openrouter.ai/api/v1"
        "voyage ai", "voyage" -> "https://api.voyageai.com/v1"
        "siliconflow" -> "https://api.siliconflow.cn/v1"
        // Not the address of its chat models: https://chutes.ai/docs/models/chutes-qwen-qwen3-embedding-8b-tee
        "chutes" -> "https://chutes-qwen-qwen3-embedding-8b-tee.chutes.ai/v1"
        "ollama" -> "http://localhost:11434/v1"
        else -> null
    }
}
