package com.newoether.agora.service

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.R
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ImportSessionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var visible = true
    private var services = 0
    private val notifications get() = context.getSystemService(NotificationManager::class.java).activeNotifications.size

    @Before fun setUp() {
        context.getSharedPreferences("import_session", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @After fun tearDown() = scope.cancel()

    private fun session() = ImportSession(context, scope, { visible }, { services++ })
    private fun test(block: suspend () -> Unit) = runBlocking { withTimeout(20_000) { block() } }
    private suspend fun ImportSession.idle() = running.first { it == null }

    @Test fun oneImportAtATimeAndCancelEndsIt() = test {
        val session = session()
        val started = CompletableDeferred<Unit>()
        assertTrue(session.start(canCancel = true) { started.complete(Unit); awaitCancellation() })
        started.await()
        assertFalse(session.start(canCancel = true) {})
        assertEquals(1, services)
        session.cancel()
        session.idle()
        assertTrue(session.start(canCancel = false) {})
    }

    @Test fun nothingCancelsAnImportThatIsWriting() = test {
        val session = session()
        val writing = CompletableDeferred<Unit>()
        val go = CompletableDeferred<Unit>()
        var done = false
        session.start(canCancel = true) { session.beginWriting(); writing.complete(Unit); go.await(); done = true }
        writing.await()
        session.cancel()
        go.complete(Unit)
        session.idle()
        assertTrue(done)
    }

    @Test fun cancelThatComesFirstPreventsWriting() = test {
        val session = session()
        var wrote = false
        session.start(canCancel = true) { session.cancel(); session.beginWriting(); wrote = true }
        session.idle()
        assertFalse(wrote)
    }

    @Test fun nextStartTellsThatAndroidEndedTheImport() = test {
        val reading = CompletableDeferred<Unit>()
        session().start(canCancel = true) { reading.complete(Unit); awaitCancellation() }
        reading.await()
        val afterReading = session()
        assertEquals(context.getString(R.string.import_interrupted), afterReading.notice.value)
        assertNull("told once", session().notice.value)

        val writing = CompletableDeferred<Unit>()
        val second = session()
        second.start(canCancel = true) { second.beginWriting(); writing.complete(Unit); awaitCancellation() }
        writing.await()
        assertEquals(context.getString(R.string.import_interrupted_saving), session().notice.value)
    }

    @Test fun anExportCanBeHiddenAndSaysWhatItIs() = test {
        val session = session()
        val started = CompletableDeferred<Unit>()
        session.hidden.value = true
        assertTrue(session.start(canCancel = true, exporting = true) { started.complete(Unit); awaitCancellation() })
        started.await()
        assertFalse("a new one is shown first", session.hidden.value)
        assertTrue(session.running.value!!.exporting)
        assertFalse("an import has to wait", session.start(canCancel = true) {})
        val later = session()
        assertEquals(context.getString(R.string.export_interrupted), later.notice.value)
        assertEquals(R.string.data_export_title, later.noticeTitle)
        session.cancel()
        session.idle()
        assertTrue(session.start(canCancel = false) {})
        assertEquals(R.string.data_import_title, session.noticeTitle)
    }

    @Test fun finishedImportLeavesNoNotice() = test {
        val session = session()
        session.start(canCancel = true) { session.beginWriting() }
        session.idle()
        assertNull(session().notice.value)
    }

    @Test fun resultIsShownWhereTheUserIs() {
        val session = session()
        assertFalse("the screen shows it", session.report("done", screenAlive = true))
        assertNull(session.notice.value)
        assertEquals(0, notifications)

        visible = false
        assertTrue(session.report("failed", screenAlive = true))
        assertEquals("failed", session.notice.value)
        session.report("and a model", screenAlive = true)
        assertEquals("failed\n\nand a model", session.notice.value)
        assertEquals(1, notifications)
        session.dismissNotice()
        assertNull(session.notice.value)
        assertEquals(0, notifications)

        visible = true
        assertTrue("the first screen is gone, a new one is open", session.report("done", screenAlive = false))
        assertEquals("done", session.notice.value)
        assertEquals(0, notifications)
    }
}
