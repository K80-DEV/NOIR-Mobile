package com.newoether.agora.service

import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object AppForegroundTracker {
    private val listeners = CopyOnWriteArraySet<(Boolean) -> Unit>()
    private val _foreground = MutableStateFlow(false)
    val foreground: StateFlow<Boolean> = _foreground.asStateFlow()
    private val _chatPresented = MutableStateFlow(false)
    val chatPresented: StateFlow<Boolean> = _chatPresented.asStateFlow()

    @Volatile
    var isInForeground: Boolean = false
        private set

    @Volatile
    var isChatPresented: Boolean = false
        private set

    fun setInForeground(inForeground: Boolean) {
        if (isInForeground == inForeground) return
        isInForeground = inForeground
        _foreground.value = inForeground
        listeners.forEach { it(inForeground) }
    }

    private val _presentedConversation = MutableStateFlow<String?>(null)

    /** Conversation shown by the chat screen, or null for a new chat or when none is composed. */
    val presentedConversation: StateFlow<String?> = _presentedConversation.asStateFlow()

    fun setPresentedConversation(conversationId: String?) {
        _presentedConversation.value = conversationId
    }

    /**
     * Whether a request from [conversationId] is on screen: the app is in front with the chat
     * showing that conversation. A request with no conversation can be answered from any chat.
     */
    fun isShownInChat(
        conversationId: String?,
        foreground: Boolean = _foreground.value,
        chatPresented: Boolean = _chatPresented.value,
        presented: String? = _presentedConversation.value,
    ): Boolean = foreground && chatPresented && (conversationId == null || conversationId == presented)

    /** Conversation the assistant panel shows over other apps, or null while the panel is closed. */
    val assistantConversations = MutableStateFlow<String?>(null)
    var assistantConversation: String?
        get() = assistantConversations.value
        set(value) { assistantConversations.value = value }

    /** Whether the user is looking at an answer in [conversationId], in the app or the assistant panel. */
    fun isConversationSeen(conversationId: String): Boolean =
        assistantConversation == conversationId || (
            isInForeground && isChatPresented &&
                _presentedConversation.value.let { it == null || it == conversationId }
            )

    fun setChatPresented(presented: Boolean) {
        if (isChatPresented == presented) return
        isChatPresented = presented
        _chatPresented.value = presented
    }

    fun addListener(listener: (Boolean) -> Unit) {
        listeners.add(listener)
        listener(isInForeground)
    }

    fun removeListener(listener: (Boolean) -> Unit) {
        listeners.remove(listener)
    }
}
