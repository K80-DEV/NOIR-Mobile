package com.newoether.agora.data

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.data.DataExporter.ExportCategory
import com.newoether.agora.data.DataImporter.ImportStrategy
import com.newoether.agora.viewmodel.ImportExportManager
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.apache.commons.compress.archivers.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class EncryptedExportTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val home = File(context.filesDir, "sandbox-home").apply { mkdirs() }
    private val settings = mockk<SettingsManager>(relaxed = true).also {
        every { it.systemPrompts } returns MutableStateFlow(emptyList())
        every { it.autoBackupEncrypted } returns MutableStateFlow(false)
        coEvery { it.autoBackupPassword() } returns null
    }
    private val importer = DataImporter(context, mockk(), mockk(), settings, mockk(), mockk(), mockk())

    private fun export(password: String?): Uri = runBlocking {
        File(home, "notes.md").writeText("very secret")
        val file = File(context.cacheDir, "backup.agora").apply { delete() }
        DataExporter(context, mockk(), mockk(), mockk())
            .export(Uri.fromFile(file), setOf(ExportCategory.SANDBOX), false, password = password)
        Uri.fromFile(file)
    }

    @Test fun aProtectedBackupComesBackOnlyWithItsPassword() = runBlocking {
        val backup = export("long password")
        val bytes = File(backup.path!!).readBytes()
        assertThrows(IOException::class.java) { ZipFile.builder().setFile(backup.path!!).get().close() }
        for (word in listOf("notes.md", "manifest", "PK\u0003\u0004")) {
            assertFalse(word, word in String(bytes, Charsets.ISO_8859_1))
        }
        home.deleteRecursively()
        assertFalse(assertThrows(BackupPasswordException::class.java) { runBlocking { importer.preview(backup) } }.wrong)
        assertTrue(assertThrows(BackupPasswordException::class.java) { runBlocking { importer.preview(backup, "wrong password") } }.wrong)
        assertNotNull(importer.preview(backup, "long password").sandboxBytes)
        val result = importer.import(backup, mapOf(ExportCategory.SANDBOX to ImportStrategy.REPLACE), password = "long password")
        assertEquals(emptyList<String>(), result.errors)
        assertEquals("very secret", File(home, "notes.md").readText())
    }

    private fun manager() = ImportExportManager(
        context as Application, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), settings, mockk(relaxed = true),
        mockk(relaxed = true), mockk(relaxed = true), CoroutineScope(Dispatchers.Unconfined), {}, {}, mockk(relaxed = true), {}, {},
        mockk(relaxed = true),
    )

    @Test fun theAppAsksUntilThePasswordIsRight() = runBlocking {
        val backup = export("long password")
        val manager = manager()
        withTimeout(20_000) {
            manager.previewImport(backup)
            assertEquals(ImportExportManager.PasswordRequest(backup, false), manager.passwordRequest.first { it != null })
            manager.previewImport(backup, "wrong password")
            assertEquals(true, manager.passwordRequest.first { it != null }!!.wrong)
            assertNull(manager.importPreview.value)
            manager.previewImport(backup, "long password")
            manager.importPreview.first { it != null }
            assertNull(manager.passwordRequest.value)
            home.deleteRecursively()
            manager.importData(backup, mapOf(ExportCategory.SANDBOX to ImportStrategy.REPLACE))
            while (!File(home, "notes.md").exists()) kotlinx.coroutines.delay(20)
        }
    }

    @Test fun itsOwnAutomaticBackupsOpenWithoutAsking() = runBlocking {
        coEvery { settings.autoBackupPassword() } returns "long password"
        val manager = manager()
        withTimeout(20_000) {
            manager.previewImport(export("long password"))
            manager.importPreview.first { it != null }
            assertNull(manager.passwordRequest.value)
            manager.previewImport(export("another password"))
            assertEquals(false, manager.passwordRequest.first { it != null }!!.wrong)
        }
    }

    @Test fun anOrdinaryBackupNeverNeedsOne() = runBlocking {
        val manager = manager()
        manager.previewImport(export(null))
        withTimeout(20_000) { manager.importPreview.first { it != null } }
        coVerify(exactly = 0) { settings.autoBackupPassword() }
    }

    @Test fun aLostPasswordStopsTheBackupInsteadOfWritingItOpenly() {
        val config = BackupSettingsSnapshot(true, 24, "memories", "x", true, 168, 0L)
        assertNull(config.password())
        // This test has no key store, like a phone that lost its key.
        assertThrows(IOException::class.java) { config.copy(storedPassword = "enc:v1:AAAA").password() }
    }

    @Test fun aPasswordThatThePhoneCannotProtectIsNotSaved() = runBlocking {
        val store = SettingsManager(context)
        assertFalse(store.saveAutoBackupPassword("long password"))
        assertFalse(store.autoBackupEncrypted.first())
        assertNull(store.autoBackupPassword())
    }
}
