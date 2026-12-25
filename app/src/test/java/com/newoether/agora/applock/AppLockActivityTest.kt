package com.newoether.agora.applock

import android.Manifest
import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** On Android 10, where the phone's own PIN screen does the asking. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class AppLockActivityTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val keyguard = shadowOf(context.getSystemService(KeyguardManager::class.java))
    private val lock = AppLock.get(context)

    @Before fun on() {
        keyguard.setIsDeviceSecure(true)
        keyguard.setIsKeyguardSecure(true)
        lock.change(AppLockSettings(enabled = true))
    }

    @After fun off() = lock.change(AppLockSettings())

    private fun start(intent: Intent) = Robolectric.buildActivity(AppLockActivity::class.java, intent).setup().get()

    private fun answer(activity: AppLockActivity, code: Int) {
        val question = shadowOf(activity).nextStartedActivityForResult
        assertNotNull("it asks by itself", question)
        shadowOf(activity).receiveResult(question.intent, code, null)
    }

    @Test fun onlyTheRightAnswerOpensNoir() {
        val activity = start(AppLockActivity.over(context))
        answer(activity, Activity.RESULT_CANCELED)
        assertTrue(lock.locked)
        assertFalse(activity.isFinishing)
        activity.onBackPressedDispatcher.onBackPressed()
        assertFalse("back does not lead to what is below", activity.isFinishing)

        val again = start(AppLockActivity.over(context))
        answer(again, Activity.RESULT_OK)
        assertFalse(lock.locked)
        assertTrue(again.isFinishing)
        // One that was still open below goes away by itself.
        assertTrue(start(AppLockActivity.over(context)).isFinishing)

        val refused = start(AppLockActivity.confirm(context))
        answer(refused, Activity.RESULT_CANCELED)
        assertTrue(refused.isFinishing)
        assertEquals(Activity.RESULT_CANCELED, shadowOf(refused).resultCode)
        val confirmed = start(AppLockActivity.confirm(context))
        answer(confirmed, Activity.RESULT_OK)
        assertEquals(Activity.RESULT_OK, shadowOf(confirmed).resultCode)
    }

    @Test fun withoutAScreenLockItDoesNotAskAndDoesNotOpen() {
        keyguard.setIsDeviceSecure(false)
        lock.change(AppLockSettings(enabled = true, minutes = 0))
        val activity = start(AppLockActivity.confirm(context))
        assertNull(shadowOf(activity).nextStartedActivityForResult)
        assertFalse(activity.isFinishing)
    }

    @Test fun androidLetsNoirAskForTheFingerprint() {
        val permissions = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions
        assertTrue(Manifest.permission.USE_BIOMETRIC in permissions.orEmpty())
    }
}
