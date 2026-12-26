package com.newoether.agora.service

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppForegroundTrackerTest {
    private val first = Any()
    private val second = Any()

    @After
    fun tidy() = listOf(first, second).forEach(AppForegroundTracker::removePresentedConversation)

    @Test
    fun `both chats count as shown until one of them is closed`() {
        fun shown(id: String?) = AppForegroundTracker.isShownInChat(id, foreground = true, chatPresented = true)
        AppForegroundTracker.setPresentedConversation(first, "a")
        AppForegroundTracker.setPresentedConversation(second, "b")
        assertTrue(shown("a") && shown("b") && shown(null))
        assertFalse(shown("c"))
        AppForegroundTracker.removePresentedConversation(second)
        assertTrue(shown("a"))
        assertFalse(shown("b"))
        assertFalse(AppForegroundTracker.isShownInChat("a", foreground = false, chatPresented = true))
    }
}
