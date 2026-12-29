package com.newoether.agora.ears

import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class EarsCarTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val before = EarsService.source
    private val state = MutableStateFlow(EarsState())
    private val ears = mockk<Ears>(relaxed = true) {
        every { name } returns "Juno"
        every { this@mockk.state } returns this@EarsCarTest.state
        every { preferences.settings } returns MutableStateFlow(EarsSettings())
    }

    @After
    fun back() { EarsService.source = before }

    @Test
    fun `one tap is offered if Android wants one`() {
        EarsCar.offer(app, "Juno")
        val notes = shadowOf(app.getSystemService(NotificationManager::class.java))
        val note = notes.allNotifications.single()
        assertEquals("Juno is ready", shadowOf(note).contentTitle)
        assertEquals(EarsService.START, shadowOf(note.contentIntent).savedIntent.action)
        EarsCar.withdraw(app)
        assertTrue(notes.allNotifications.isEmpty())
    }

    @Test
    fun `a device is gone only when its last connection is`() {
        assertTrue(EarsCar.changed("A", 1, true) && EarsCar.changed("A", 2, true))
        assertEquals(false, EarsCar.changed("A", 2, false))
        assertTrue(EarsCar.changed("A", 1, false))
        assertTrue("NOIR was not running when it came", EarsCar.changed("B", 1, false))
    }

    @Test
    fun `the notification shows what is going on and always has a stop`() {
        EarsService.source = { ears }
        state.value = EarsState(EarsState.Phase.LISTENING, eyes = true)
        val service = Robolectric.buildService(EarsService::class.java, Intent()).create().startCommand(0, 1)
        fun note() = shadowOf(service.get()).lastForegroundNotification
        assertEquals("Juno is listening and can see", shadowOf(note()).contentTitle)
        assertTrue(EarsService.running)
        state.value = state.value.copy(recording = true)
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals("Juno is recording", shadowOf(note()).contentTitle)
        assertEquals(listOf("Stop", "Save"), note().actions.map { it.title.toString() }.take(2))
        state.value = EarsState()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
        service.destroy()
        verify { ears.stop(any()) }
        assertEquals(false, EarsService.running)
    }

    @Test
    fun `a service with nothing to do still shows itself before it ends`() {
        EarsService.source = { null }
        val service = Robolectric.buildService(EarsService::class.java, Intent()).create().startCommand(0, 1)
        assertEquals("was shown", 7_361, shadowOf(service.get()).lastForegroundNotificationId)
        assertTrue(shadowOf(service.get()).isForegroundStopped && shadowOf(service.get()).isStoppedBySelf)
    }
}
