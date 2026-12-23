package com.newoether.agora.data

import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.database.sqlite.SQLiteOutOfMemoryException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ImportFirstErrorTest {
    private suspend fun failWith(first: Throwable?, second: Throwable?): Throwable? = runCatching {
        keepingFirstError { inside ->
            try {
                inside { first?.let { throw it }; "done" }
            } finally {
                second?.let { throw it }
            }
        }
    }.exceptionOrNull()

    @Test fun theReasonIsNotHiddenByTheFailedRollback() = runBlocking {
        val full = SQLiteFullException("database or disk is full")
        val rollback = SQLiteException("cannot rollback - no transaction is active")
        assertSame(full, failWith(full, rollback))
        assertEquals(listOf<Throwable>(rollback), full.suppressed.toList())
        assertSame(full, failWith(full, null))
        assertSame(rollback, failWith(null, rollback))
        assertEquals(null, failWith(null, null))
    }

    @Test fun theMessageSaysWhatIsMissing() {
        assertTrue("storage" in chatsNotImported(SQLiteFullException("x")))
        assertTrue("memory" in chatsNotImported(SQLiteOutOfMemoryException("x")))
        assertEquals("Conversations: Odd. The chats on this phone were not changed.", chatsNotImported(IllegalStateException("Odd.")))
    }
}
