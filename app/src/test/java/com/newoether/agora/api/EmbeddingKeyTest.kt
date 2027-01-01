package com.newoether.agora.api

import com.newoether.agora.util.Constants
import org.junit.Assert.assertEquals
import org.junit.Test

/** Once, a search model without a key got any saved key, and sent it to OpenAI. */
class EmbeddingKeyTest {
    private val all = mapOf(
        "Anthropic" to "secret-a", Constants.PROVIDER_OPENAI to "secret-o", Constants.PROVIDER_OPEN_ROUTER to "secret-r",
        "Mistral" to "secret-m", "Mine" to "secret-x",
    )
    private val urls = mapOf("Mine" to "http://10.0.0.5:8080/v1")
    private fun key(url: String, keys: Map<String, String> = all) = ProviderDefaults.embeddingKey(url, keys, urls)

    @Test fun `a key goes only to its own provider`() {
        assertEquals("secret-o", key("https://api.openai.com/v1"))
        assertEquals("secret-r", key("https://OpenRouter.ai/api/v1/"))
        assertEquals("secret-m", key("https://api.mistral.ai/v1"))
        assertEquals("secret-x", key("http://10.0.0.5:8080/v1"))
        assertEquals("another port is another server", "", key("http://10.0.0.5:9090/v1"))
        assertEquals("", key("https://api.voyageai.com/v1"))
        assertEquals("", key("https://api.openai.com.example.org/v1"))
        assertEquals("", key("http://localhost:11434/v1"))
        assertEquals("", key(""))
        assertEquals("", key("https://api.openai.com/v1", mapOf("Anthropic" to "secret-a")))
    }

    @Test fun `only a server of the user is asked without a key`() {
        listOf("", "https://api.openai.com/v1", "https://openrouter.ai/api/v1", "https://api.mistral.ai/v1").forEach {
            assertEquals(it, true, ProviderDefaults.embeddingNeedsKey(it))
        }
        listOf("http://localhost:11434/v1", "http://10.0.0.5:8080/v1").forEach { assertEquals(it, false, ProviderDefaults.embeddingNeedsKey(it)) }
    }

    @Test fun `without an address the provider with a key is asked`() {
        assertEquals("https://api.openai.com/v1", ProviderDefaults.embeddingUrl(all, urls))
        val router = ProviderDefaults.embeddingUrl(all - Constants.PROVIDER_OPENAI, urls)
        assertEquals("https://openrouter.ai/api/v1", router)
        assertEquals("secret-r", key(router, all - Constants.PROVIDER_OPENAI))
        assertEquals("https://api.openai.com/v1", ProviderDefaults.embeddingUrl(mapOf("Anthropic" to "secret-a"), urls))
    }
}
