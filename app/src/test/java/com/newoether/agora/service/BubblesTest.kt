package com.newoether.agora.service

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.content.pm.ShortcutManager
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.MainActivity
import io.mockk.every
import io.mockk.spyk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class BubblesTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val manager = app.getSystemService(NotificationManager::class.java)
    private fun shown(): List<Notification> = shadowOf(manager).allNotifications
    private fun answer(text: String = "It is done.") = NoirForegroundService.showTerminalNotification(app, text, "c1", isError = false)

    @Test fun onlyWithTheSwitch() {
        answer()
        assertNull(shown().single().bubbleMetadata)
        Bubbles.set(app, true)
        answer("Now in a bubble.")
        val one = shown().single()
        val bubble = one.bubbleMetadata!!
        assertFalse(bubble.autoExpandBubble)
        assertEquals("chat:c1", one.shortcutId)
        val target = shadowOf(bubble.intent).savedIntent
        assertEquals(BubbleActivity::class.java.name, target.component!!.className)
        assertEquals("c1", target.getStringExtra(MainActivity.EXTRA_CONVERSATION_ID))
        assertTrue("another window with its own chat", target.getBooleanExtra(MainActivity.EXTRA_SECOND_WINDOW, false))
        val shortcuts = app.getSystemService(ShortcutManager::class.java)
        val shortcut = shortcuts.dynamicShortcuts.single()
        assertEquals("chat:c1", shortcut.id)
        // Android does not publish a shortcut that is kept out of the launcher, and shows no bubble without it.
        assertFalse(shortcut.isExcludedFromSurfaces(android.content.pm.ShortcutInfo.SURFACE_LAUNCHER))
        assertEquals("from the launcher it opens in the app", MainActivity::class.java.name, shortcut.intent!!.component!!.className)
        Bubbles.set(app, false)
        answer()
        assertNull(shown().single().bubbleMetadata)
    }

    @Test fun readingInTheBubbleKeepsIt() {
        Bubbles.set(app, true)
        answer()
        Bubbles.opened("c1")
        NoirForegroundService.cancelTerminalNotification(app, "c1")
        assertEquals(1, shown().size)
        Bubbles.closed("c1")
        NoirForegroundService.cancelTerminalNotification(app, "c1")
        assertTrue(shown().isEmpty())
    }

    @Test fun openingTheChatKeepsABubbleThatIsClosed() {
        Bubbles.set(app, true)
        answer()
        shown().single().flags = shown().single().flags or Notification.FLAG_BUBBLE
        NoirForegroundService.cancelTerminalNotification(app, "c1")
        assertEquals(1, shown().size)
    }

    @Test fun onlyChosenChatsAreNotEnough() {
        var preference = NotificationManager.BUBBLE_PREFERENCE_NONE
        val asked = spyk(manager)
        every { asked.areBubblesEnabled() } returns true
        every { asked.bubblePreference } answers { preference }
        val phone = object : ContextWrapper(app) {
            override fun getApplicationContext() = this
            override fun getSystemService(name: String): Any? = if (name == NOTIFICATION_SERVICE) asked else super.getSystemService(name)
        }
        assertEquals(Bubbles.Allowed.NONE, Bubbles.allowed(phone))
        assertFalse(Bubbles.show(phone, "c1"))
        preference = NotificationManager.BUBBLE_PREFERENCE_SELECTED
        assertEquals(Bubbles.Allowed.SOME, Bubbles.allowed(phone))
        assertFalse(Bubbles.show(phone, "c1"))
        assertTrue(shown().isEmpty())
        preference = NotificationManager.BUBBLE_PREFERENCE_ALL
        assertTrue(Bubbles.show(phone, "c1"))
        assertEquals(1, shown().size)
    }

    @Test fun theMenuOpensItAtOnce() {
        NoirForegroundService.showBubble(app, "c1")
        val bubble = shown().single().bubbleMetadata!!
        assertTrue(bubble.autoExpandBubble && bubble.isNotificationSuppressed)
    }

    @Test fun androidMayPutItIntoABubble() {
        val info = app.packageManager.getActivityInfo(android.content.ComponentName(app, BubbleActivity::class.java), 0)
        assertFalse(info.exported)
        assertEquals(ActivityInfo.DOCUMENT_LAUNCH_ALWAYS, info.documentLaunchMode)
    }

    @Test @Config(sdk = [29]) fun notBeforeAndroid11() {
        Bubbles.set(app, true)
        assertFalse(Bubbles.isOn(app))
        answer()
        assertEquals(1, shown().size)
    }
}
