package com.newoether.agora.service

import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class StayAwhileTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private fun pass(ms: Long) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    @After fun tearDown() { AppForegroundTracker.setInForeground(false); pass(NoirForegroundService.HANDOVER_MS) }

    @Test fun inTheBackgroundTheServiceStaysForWhatFollows() {
        AppForegroundTracker.setInForeground(false)
        assertTrue(NoirForegroundService.acquire(context, "answer"))
        NoirForegroundService.release("answer")
        assertTrue(NoirForegroundService.isWorking)
        pass(NoirForegroundService.HANDOVER_MS / 2)
        assertTrue(NoirForegroundService.acquire(context, "compact"))
        pass(NoirForegroundService.HANDOVER_MS)
        assertTrue(NoirForegroundService.isWorking)
        NoirForegroundService.release("compact")
        pass(NoirForegroundService.HANDOVER_MS - 1_000)
        assertTrue(NoirForegroundService.isWorking)
        pass(1_000)
        assertFalse(NoirForegroundService.isWorking)
    }

    @Test fun withTheAppOnScreenItEndsAtOnce() {
        AppForegroundTracker.setInForeground(true)
        assertTrue(NoirForegroundService.acquire(context, "answer"))
        NoirForegroundService.release("answer")
        assertFalse(NoirForegroundService.isWorking)
    }
}
