package com.newoether.agora.service

import java.util.concurrent.CopyOnWriteArraySet
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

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

    private val _presentedConversations = MutableStateFlow<Map<Any, String?>>(emptyMap())

    /** Conversation shown by each chat on screen, null for a new chat. There can be two, or none. */
    val presentedConversations: StateFlow<Map<Any, String?>> = _presentedConversations.asStateFlow()

    fun setPresentedConversation(chat: Any, conversationId: String?) = _presentedConversations.update { it + (chat to conversationId) }

    fun removePresentedConversation(chat: Any) = _presentedConversations.update { it - chat }

    /**
     * Whether a request from [conversationId] is on screen: the app is in front with the chat
     * showing that conversation. A request with no conversation can be answered from any chat.
     */
    fun isShownInChat(
        conversationId: String?,
        foreground: Boolean = _foreground.value,
        chatPresented: Boolean = _chatPresented.value,
        presented: Collection<String?> = _presentedConversations.value.values,
    ): Boolean = foreground && chatPresented && (conversationId == null || conversationId in presented)

    /** Conversation the assistant panel shows over other apps, or null while the panel is closed. */
    val assistantConversations = MutableStateFlow<String?>(null)
    var assistantConversation: String?
        get() = assistantConversations.value
        set(value) { assistantConversations.value = value }

    /** Whether the user is looking at an answer in [conversationId], in the app or the assistant panel. */
    fun isConversationSeen(conversationId: String): Boolean =
        assistantConversation == conversationId || (
            isInForeground && isChatPresented &&
                _presentedConversations.value.values.let { it.isEmpty() || null in it || conversationId in it }
            )

    private val chatWindows = mutableSetOf<Any>()

    /** [window] tells two windows of NOIR apart. The chat is visible while one of them shows it. */
    @Synchronized
    fun setChatPresented(inThisWindow: Boolean, window: Any = this) {
        if (inThisWindow) chatWindows += window else chatWindows -= window
        val presented = chatWindows.isNotEmpty()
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
