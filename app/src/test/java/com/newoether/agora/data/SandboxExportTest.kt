package com.newoether.agora.data

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.data.DataExporter.ExportCategory
import com.newoether.agora.data.DataImporter.ImportStrategy
import io.mockk.every
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SandboxExportTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val home = File(context.filesDir, "sandbox-home").apply { mkdirs() }
    private val exporter = DataExporter(context, mockk(), mockk(), mockk())
    private val settings = mockk<SettingsManager>().also {
        every { it.systemPrompts } returns MutableStateFlow(emptyList())
    }
    private val importer = DataImporter(context, mockk(), mockk(), settings, mockk(), mockk(), mockk())

    private fun export(vararg categories: ExportCategory) = runBlocking {
        val file = File(context.cacheDir, "sandbox.agora")
        file.delete()
        val progress = mutableListOf<Float>()
        exporter.export(Uri.fromFile(file), categories.toSet(), false) { progress += it }
        assertEquals(progress.sorted(), progress)
        assertEquals(1f, progress.last())
        Uri.fromFile(file)
    }

    @Test fun anExportOverALongerFileLeavesNothingOfIt() = runBlocking {
        File(home, "notes.md").writeText("hello")
        val file = File(context.cacheDir, "longer.noir").apply { writeBytes(ByteArray(300_000) { 1 }) }
        exporter.export(Uri.fromFile(file), setOf(ExportCategory.SANDBOX), false, password = "a long password") { }
        assertTrue("${file.length()}", file.length() < 100_000)
        assertEquals(5L, importer.preview(Uri.fromFile(file), "a long password").sandboxBytes)
    }

    @Test fun theBoxInAnExportBringsTheSandboxBack() = runBlocking {
        File(home, "notes.md").writeText("hello")
        val backup = export(ExportCategory.SANDBOX)
        val preview = importer.preview(backup)
        assertEquals(5L, preview.sandboxBytes)
        assertTrue(preview.hasImportableData)
        home.deleteRecursively()

        assertFalse(importer.import(backup, mapOf(ExportCategory.SANDBOX to ImportStrategy.SKIP)).sandboxImported)
        assertFalse(home.exists())
        val progress = mutableListOf<Float>()
        val result = importer.import(backup, mapOf(ExportCategory.SANDBOX to ImportStrategy.MERGE)) { progress += it }
        assertEquals(emptyList<String>(), result.errors)
        assertTrue(result.sandboxImported)
        assertEquals("hello", File(home, "notes.md").readText())
        assertEquals(progress.sorted(), progress)
    }

    @Test fun withoutTheBoxNothingOfItIsInTheBackup() = runBlocking {
        File(home, "secret").writeText("key")
        val file = File(export(ExportCategory.SANDBOX).path!!)
        assertTrue(NativeBackupArchive.open(file.copyTo(File(context.cacheDir, "copy"))).use { it.names() }.any { it.startsWith("sandbox/") })
        home.deleteRecursively()
        assertNull("an empty sandbox is not offered", importer.preview(export(ExportCategory.SANDBOX)).sandboxBytes)
    }

    @Test fun anImportThatIsCancelledBeforeItWritesChangesNothing() = runBlocking {
        File(home, "a").writeText("backup")
        val backup = export(ExportCategory.SANDBOX)
        File(home, "a").writeText("phone")
        runCatching {
            importer.import(backup, mapOf(ExportCategory.SANDBOX to ImportStrategy.REPLACE), beforeWrite = { error("cancelled") })
        }
        assertEquals("phone", File(home, "a").readText())
        assertFalse(File(context.filesDir, "sandbox-restore").exists())
    }
}
