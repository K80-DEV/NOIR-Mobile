package com.newoether.agora.applock

import android.app.Activity
import android.app.Application
import android.app.Dialog
import android.app.KeyguardManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AppLockTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val stored = context.getSharedPreferences("test_lock", Context.MODE_PRIVATE)
    private var time = 1_000_000L
    private fun lock(minutes: Int = 1, enabled: Boolean = true) =
        AppLock(stored) { time }.apply { change(AppLockSettings(enabled, minutes)) }

    @Test fun offMeansNever() {
        val lock = lock(enabled = false)
        assertFalse(lock.shown())
        lock.hidden()
        time += 10_000_000
        assertFalse(lock.locked)
    }

    @Test fun aNewStartIsLockedAndTheTimeCountsFromLeaving() {
        val lock = lock(minutes = 5)
        assertTrue(lock.shown())
        lock.hidden()
        lock.unlock()
        assertFalse(lock.shown())
        time += 60 * 60_000L                    // in use for an hour
        assertFalse(lock.locked)
        lock.hidden()
        time += 5 * 60_000L - 1
        assertFalse(lock.locked)
        time += 1
        assertTrue(lock.shown())
        time -= 60_000                          // it stays locked, whatever happens next
        assertTrue(lock.locked)
        assertTrue(AppLock(stored) { time }.locked)
    }

    @Test fun atOnceStillAllowsTheWayBackFromTheQuestionAndTurningThePhone() {
        val lock = lock(minutes = 0)
        lock.shown()
        lock.hidden()
        lock.unlock()
        time += 1_000
        assertFalse(lock.shown())
        lock.hidden()
        time += 500
        assertFalse(lock.shown())
        lock.hidden()
        time += 3_000
        assertTrue(lock.shown())
    }

    @Test fun twoScreensAreOneApp() {
        val lock = lock(minutes = 0).apply { unlock() }
        lock.shown()
        lock.shown()
        lock.hidden()
        time += 60_000
        assertFalse(lock.locked)
        lock.hidden()
        time += 60_000
        assertTrue(lock.locked)
    }

    @Test fun aLockedScreenIsCoveredWithItsDialogs() {
        val lock = lock()
        val guard = AppLockGuard(lock)
        val controller = Robolectric.buildActivity(Activity::class.java).setup()
        val activity = controller.get()
        val dialog = Dialog(activity).apply { show() }
        guard.onActivityStarted(activity)
        assertEquals(AppLockActivity::class.java.name, shadowOf(activity).nextStartedActivity.component!!.className)
        assertEquals(0f, activity.window.decorView.alpha)
        assertEquals(0f, dialog.window!!.decorView.alpha)
        guard.onActivityStopped(activity)
        lock.unlock()
        guard.onActivityStarted(activity)
        assertNull(shadowOf(activity).nextStartedActivity)
        assertEquals(1f, activity.window.decorView.alpha)
        assertEquals(1f, dialog.window!!.decorView.alpha)
        // Covered as soon as it is left, before anybody knows how long.
        guard.onActivityStopped(activity)
        assertEquals(0f, activity.window.decorView.alpha)
        dialog.dismiss()
    }

    @Test fun withoutTheLockNothingChanges() {
        val guard = AppLockGuard(lock(enabled = false))
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        guard.onActivityStarted(activity)
        guard.onActivityStopped(activity)
        assertNull(shadowOf(activity).nextStartedActivity)
        assertEquals(1f, activity.window.decorView.alpha)
    }

    @Test fun withoutAScreenLockItStaysClosed() {
        shadowOf(context.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(false)
        assertFalse(AppLock.available(context))
        assertTrue(lock().locked)
        shadowOf(context.getSystemService(KeyguardManager::class.java)).setIsDeviceSecure(true)
        assertTrue(AppLock.available(context))
    }
}
