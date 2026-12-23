package com.newoether.agora.service

import android.app.Notification
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ImportServiceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test fun serviceShowsProgressCancelsAndEndsWithTheImport() = runBlocking {
        val session = ImportSession.get(context)
        val started = CompletableDeferred<Unit>()
        assertTrue(session.start(canCancel = true) { session.progress(0.42f); started.complete(Unit); awaitCancellation() })
        started.await()
        assertEquals(ImportService::class.java.name, shadowOf(context as android.app.Application).nextStartedService.component?.className)

        val service = Robolectric.buildService(ImportService::class.java).create()
        val shown = shadowOf(service.get()).lastForegroundNotification
        assertEquals("42%", shown.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
        assertEquals(context.getString(R.string.cancel), shown.actions.single().title.toString())

        val cancel = shadowOf(shown.actions.single().actionIntent).savedIntent
        service.withIntent(Intent(cancel)).startCommand(0, 1)
        withTimeout(20_000) { session.running.first { it == null } }
        repeat(50) { ShadowLooper.idleMainLooper(100, java.util.concurrent.TimeUnit.MILLISECONDS) }
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
        service.destroy()
        assertNull(session.notice.value)
    }
}
