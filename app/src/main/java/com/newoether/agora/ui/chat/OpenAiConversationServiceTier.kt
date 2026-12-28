package com.newoether.agora.ui.chat

import androidx.compose.runtime.getValue
import com.newoether.agora.model.OpenAiServiceTiers
import com.newoether.agora.ui.common.NoirHaptics
import com.newoether.agora.viewmodel.ChatViewModel

internal fun updateOpenAiConversationServiceTierEnabled(
    viewModel: ChatViewModel,
    conversationId: String?,
    haptics: NoirHaptics,
    enabled: Boolean,
) {
    haptics.toggle(enabled)
    viewModel.updateConversationSetting(conversationId) {
        it.copy(openAiServiceTierEnabled = enabled)
    }
}

internal fun updateOpenAiConversationServiceTier(
    viewModel: ChatViewModel,
    conversationId: String?,
    haptics: NoirHaptics,
    tier: String,
) {
    haptics.selection()
    viewModel.updateConversationSetting(conversationId) {
        it.copy(openAiServiceTier = OpenAiServiceTiers.normalize(tier))
    }
}
