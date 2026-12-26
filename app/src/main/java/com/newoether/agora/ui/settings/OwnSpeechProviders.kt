package com.newoether.agora.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import com.newoether.agora.data.CustomEndpointProtocol
import com.newoether.agora.viewmodel.ChatViewModel

/** A provider that the user added for chatting. It may offer speech at the same address, with the same key. */
internal data class OwnSpeechProvider(val name: String, val url: String, val key: String) {
    val id: String get() = PREFIX + name

    companion object {
        const val PREFIX = "own:"
    }
}

@Composable
internal fun rememberOwnSpeechProviders(viewModel: ChatViewModel): List<OwnSpeechProvider> {
    val custom by viewModel.settings.customProviders.collectAsState()
    val urls by viewModel.settings.providerBaseUrls.collectAsState()
    val keys by viewModel.settings.apiKeys.collectAsState()
    return remember(custom, urls, keys) {
        custom.filter { it.protocol == CustomEndpointProtocol.OPENAI }.mapNotNull { provider ->
            val url = (urls[provider.name] ?: urls[provider.providerId])?.trim()?.trimEnd('/')?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            OwnSpeechProvider(provider.name, url, keys.firstOrNull { it.provider == provider.name || provider.ownsIdentity(it.provider) }?.key.orEmpty())
        }
    }
}
