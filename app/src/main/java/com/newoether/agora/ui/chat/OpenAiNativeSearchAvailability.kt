package com.newoether.agora.ui.chat

import com.newoether.agora.ui.common.NoirHaptics
import com.newoether.agora.viewmodel.ChatViewModel

internal fun updateOpenAiNativeSearch(
    viewModel: ChatViewModel,
    conversationId: String?,
    haptics: NoirHaptics,
    enabled: Boolean,
) {
    haptics.toggle(enabled)
    viewModel.updateConversationSetting(conversationId) {
        it.copy(openAiWebSearchEnabled = enabled)
    }
}
