package com.newoether.agora.sync.noir

import com.newoether.agora.connectors.ConnectorEntry
import com.newoether.agora.connectors.Connectors
import com.newoether.agora.data.ApiKeyEntry
import com.newoether.agora.data.CustomProviderConfig
import com.newoether.agora.data.McpServerConfig
import com.newoether.agora.data.McpTransportType
import com.newoether.agora.data.SettingsManager
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** MCP mcpList and the custom provider, written just as `server/mobile_keys.py` writes them. */
class NoirSecretsSettingsTest {
    private val keys = MutableStateFlow(emptyList<ApiKeyEntry>())
    private val active = MutableStateFlow(emptyMap<String, String>())
    private val urls = MutableStateFlow(emptyMap<String, String>())
    private val custom = MutableStateFlow(emptyList<CustomProviderConfig>())
    private val mcpList = MutableStateFlow(emptyList<McpServerConfig>())
    private val settings = mockk<SettingsManager> {
        every { apiKeys } returns keys
        every { activeApiKeyIds } returns active
        every { webSearchApiKeys } returns flowOf(emptyMap())
        every { providerBaseUrls } returns urls
        every { customProviders } returns custom
        every { mcpServers } returns mcpList
        coEvery { saveApiKeys(any()) } answers { keys.value = firstArg() }
        coEvery { setActiveApiKeyId(any(), any()) } answers { active.value += firstArg<String>() to secondArg<String>() }
        coEvery { saveProviderBaseUrl(any(), any()) } answers { urls.value += firstArg<String>() to secondArg<String>() }
        coEvery { saveCustomProviders(any()) } answers { custom.value = firstArg() }
        coEvery { saveCustomEndpointResolution(any(), any()) } returns Unit
        coEvery { saveMcpServers(any()) } answers { mcpList.value = firstArg() }
    }
    private val connectors = mockk<Connectors> { every { entries } returns MutableStateFlow(emptyMap<String, ConnectorEntry>()) }
    private val phone = NoirSecretsSettings(settings) { connectors }

    @Test fun mcpServersKeepWhatTheUserChoseOnThePhone() = runBlocking {
        val mine = McpServerConfig(name = "My Home!", enabled = false, url = " https://mcp.example/b ", transport = McpTransportType.SSE,
            headers = mapOf("X-B" to "2", "Authorization" to "Bearer s"), disabledTools = setOf("wipe"))
        mcpList.value = listOf(mine, McpServerConfig(name = "???", url = "https://no.name"))
        val sent = phone.read()
        assertEquals(mapOf("mcp:my-home" to """{"headers":{"Authorization":"Bearer s","X-B":"2"},"transport":"sse","url":"https://mcp.example/b"}"""), sent)
        assertEquals("my-home", phone.title("mcp:my-home"))
        val next = """{"headers":{},"url":"https://mcp.example/c"}"""
        phone.write("mcp:my-home", next, true)
        phone.write("mcp:new", next, true)
        val (old, new) = mcpList.value.first() to mcpList.value.last()
        assertEquals(mine.copy(url = "https://mcp.example/c", transport = McpTransportType.STREAMABLE_HTTP, headers = emptyMap()), old)
        assertEquals("new" to "https://mcp.example/c", new.name to new.url)
        assertEquals(next, phone.read()["mcp:my-home"])
    }

    @Test fun theCustomProviderNeverReplacesAnotherOne() = runBlocking {
        val noir = """{"key":"k-noir","url":"https://noir.example/v1"}"""
        assertNull(phone.read()["provider:custom"])
        phone.write("provider:custom", noir, true)
        assertEquals(noir, phone.read()["provider:custom"])
        assertEquals(listOf(NoirSecretsSettings.CUSTOM), custom.value.map { it.name })
        phone.write("provider:custom", """{"key":"k-2","url":"https://noir.example/v1"}""", true)
        assertEquals(listOf("k-2"), keys.value.map { it.key })

        custom.value = listOf(CustomProviderConfig("Mine"))
        urls.value = mapOf("Mine" to "https://mine.example/v1")
        keys.value = listOf(ApiKeyEntry(name = "a", key = "k-mine", provider = "Mine"))
        assertEquals("""{"key":"k-mine","url":"https://mine.example/v1"}""", phone.read()["provider:custom"])
        phone.write("provider:custom", noir, false)
        assertEquals("https://mine.example/v1", urls.value["Mine"])
        assertEquals(listOf("k-mine", "k-noir"), keys.value.map { it.key })
        assertEquals(noir, phone.read()["provider:custom"])

        custom.value = listOf(CustomProviderConfig("One"), CustomProviderConfig("Two"))
        urls.value = mapOf("One" to "https://one.example", "Two" to "https://two.example")
        assertNull(phone.read()["provider:custom"])
    }
}
