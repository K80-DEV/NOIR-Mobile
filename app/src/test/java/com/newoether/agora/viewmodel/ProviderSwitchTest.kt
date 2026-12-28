package com.newoether.agora.viewmodel

import com.newoether.agora.api.local.LocalProvider
import com.newoether.agora.data.CustomProviderConfig
import com.newoether.agora.data.CustomProviderIdentityPolicy
import com.newoether.agora.data.repository.SettingsRepository
import com.newoether.agora.util.Constants
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderSwitchTest {
    private var off = emptySet<String>()
    private val relay = CustomProviderConfig("Relay", id = CustomProviderIdentityPolicy.newId())
    private val settings = mockk<SettingsRepository> {
        every { customProviders } returns MutableStateFlow(listOf(relay))
        every { providerBaseUrls } returns MutableStateFlow(mapOf("Relay" to "https://relay.example/v1"))
        every { customEndpointResolutions } returns MutableStateFlow(emptyMap())
        every { developerOptionsEnabled } returns MutableStateFlow(false)
        every { debugModelEnabled } returns MutableStateFlow(false)
    }
    private val registry = ProviderRegistry(settings, mockk(), mockk<LocalProvider>(), TestScope(), off = { off })
        .also(ProviderRegistry::ensureCustomProvidersRegistered)

    @Test
    fun whatIsTurnedOffIsNotUsed() {
        val openAi = Constants.PROVIDER_OPENAI
        assertTrue(registry.isConfigured(openAi, "key") && registry.isConfigured("Relay", ""))
        off = setOf(openAi, relay.providerId)
        assertFalse(registry.isConfigured(openAi, "key") || registry.isConfigured("Relay", ""))
        assertTrue(registry.isConfigured(Constants.PROVIDER_ANTHROPIC, "key"))
        assertEquals("Provider is turned off: Relay", registry.whyNot("Relay"))
        assertEquals("Provider not configured: Anthropic", registry.whyNot(Constants.PROVIDER_ANTHROPIC))
    }
}
