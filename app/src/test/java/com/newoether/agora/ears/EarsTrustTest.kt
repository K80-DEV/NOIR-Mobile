package com.newoether.agora.ears

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.di.AppContainer
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [34])
class EarsTrustTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val scope = CoroutineScope(Job() + StandardTestDispatcher())
    private val container = mockk<AppContainer>(relaxed = true) { every { assistantChat.conversationId } returns "chat" }
    private val ears = Ears(container, app, scope)
    private val guard = shadowOf(app.getSystemService(KeyguardManager::class.java))

    private fun lock(on: Boolean) { guard.setIsDeviceSecure(true); guard.setKeyguardLocked(on); guard.setIsDeviceLocked(on) }

    @After
    fun end() = scope.cancel()

    @Test
    fun `a locked phone wants one fingerprint, and it ends with the listening`() {
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        lock(true)
        ears.trust()
        assertFalse("nothing listens, so there is nothing to trust", ears.state.value.trusted)
        assertNull(ears.start(ears = false, eyes = true))
        assertFalse(ears.mayAnswer())
        ears.trust()
        assertTrue(ears.state.value.trusted && ears.mayAnswer())
        assertNotNull("never by voice", ears.refuses("chat", ToolNeed.UNLOCKED))
        assertNull(ears.refuses("chat", ToolNeed.TRUST))
        assertNull(ears.refuses("chat", ToolNeed.NOTHING))
        assertNull("other chats are not affected", ears.refuses("another", ToolNeed.UNLOCKED))
        lock(false)
        assertNull(ears.refuses("chat", ToolNeed.UNLOCKED))
        lock(true)
        ears.stop()
        assertNull(ears.start(ears = false, eyes = true))
        assertFalse(ears.state.value.trusted || ears.mayAnswer())
    }

    @Test
    fun `changing what it does gives no new limit`() {
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        assertNull(ears.start(minutes = 0, ears = false, eyes = true, car = "A"))
        assertNull(ears.start(ears = false, eyes = true))
        assertEquals(0L, ears.state.value.until)
        assertNull(ears.start(minutes = 5, ears = false, eyes = true))
        assertTrue(ears.state.value.until > 0)
    }

    @Test
    fun `another device takes over from the one that left`() = runBlocking {
        val now = CoroutineScope(Job() + kotlinx.coroutines.Dispatchers.Unconfined)
        try {
            shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
            com.newoether.agora.data.AgentName.current = null
            every { container.settingsManager } returns com.newoether.agora.data.SettingsManager(app)
            val ears = Ears(container, app, now)
            ears.preferences.car("A", "Car")
            ears.preferences.car("B", "Headset")
            kotlinx.coroutines.withTimeout(5_000) { while (ears.preferences.settings.value.cars.size < 2) kotlinx.coroutines.delay(20) }
            assertNull(ears.start(minutes = 0, ears = false, eyes = true, car = "A"))
            ears.arrived("B")
            assertEquals("A is still there", "A", ears.state.value.car)
            ears.left("A")
            ears.arrived("B")
            assertEquals("B", ears.state.value.car)
            ears.preferences.agree("example")
            assertTrue("at once", ears.preferences.agrees("example"))
        } finally {
            now.cancel()
        }
    }

    @Test
    fun `without a permission nothing starts`() = runBlocking {
        assertEquals(com.newoether.agora.R.string.ears_need_camera, ears.start(ears = false, eyes = true))
        assertEquals(com.newoether.agora.R.string.ears_need_microphone, ears.order(Order.EARS))
        assertFalse(ears.state.value.on)
        assertEquals(com.newoether.agora.R.string.ears_no_recording, ears.order(Order.DELETE))
    }
}
