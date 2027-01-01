package com.newoether.agora.data

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BackupStatusTest {
    @get:Rule val folder = TemporaryFolder()
    private val hour = 3600_000L
    private val day = 24 * hour

    @Test fun `a failure is told once and not every hour`() = runTest {
        val store = SettingsBackupPreferenceStore(PreferenceDataStoreFactory.create(scope = backgroundScope) { File(folder.root, "a.preferences_pb") })
        assertEquals(BackupStatus(), store.status.first())
        store.saveLastBackupTimestamp(day)
        assertTrue(store.saveFailure(BackupTrouble.FOLDER, 2 * day))
        assertFalse(store.saveFailure(BackupTrouble.FOLDER, 2 * day + hour))
        assertEquals(BackupStatus(day, 2 * day, BackupTrouble.FOLDER), store.status.first())
        assertTrue("another reason", store.saveFailure(BackupTrouble.SPACE, 2 * day + 2 * hour))
        assertEquals("it still began then", 2 * day, store.status.first().failingSince)
        assertFalse(store.saveFailure(BackupTrouble.SPACE, 5 * day))
        assertTrue("three days later", store.saveFailure(BackupTrouble.SPACE, 5 * day + 2 * hour))
        store.saveLastBackupTimestamp(6 * day)
        assertEquals(BackupStatus(6 * day), store.status.first())
        assertTrue("a new one", store.saveFailure(BackupTrouble.SPACE, 6 * day + 1))
    }

    @Test fun `the reason is found behind other errors`() {
        assertEquals(BackupTrouble.SPACE, AutoBackupManager.troubleOf(IOException("x", IOException("write failed: ENOSPC (No space left on device)"))))
        assertEquals(BackupTrouble.PASSWORD, AutoBackupManager.troubleOf(BackupFailed(BackupTrouble.PASSWORD, IOException("no"))))
        assertEquals(BackupTrouble.OTHER, AutoBackupManager.troubleOf(IllegalStateException()))
    }
}
