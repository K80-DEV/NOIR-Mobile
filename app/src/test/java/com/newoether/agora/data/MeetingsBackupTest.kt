package com.newoether.agora.data

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.data.DataExporter.ExportCategory
import com.newoether.agora.data.DataImporter.ImportStrategy
import com.newoether.agora.meeting.Meeting
import com.newoether.agora.meeting.MeetingFiles
import com.newoether.agora.meeting.MeetingState
import com.newoether.agora.meeting.newMeetingId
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
class MeetingsBackupTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val root = File(context.filesDir, "meetings")
    private val exporter = DataExporter(context, mockk(), mockk(), mockk())
    private val settings = mockk<SettingsManager>().also { every { it.systemPrompts } returns MutableStateFlow(emptyList()) }
    private val importer = DataImporter(context, mockk(), mockk(), settings, mockk(), mockk(), mockk())

    private fun files() = MeetingFiles(root)
    private fun meeting(title: String, sound: String? = "sound of $title", state: MeetingState = MeetingState.DONE, changed: Long = 1_700_000_000_000): String = newMeetingId().also { id ->
        val files = files()
        files.save(Meeting(id, title, created = 5, state = state))
        sound?.let { files.compressed(id).writeText(it) }
        files.prints(id, mapOf(1 to floatArrayOf(1f)))
        File(root, "$id/meeting.json").setLastModified(changed)
    }
    private fun retitle(id: String, title: String, changed: Long) {
        files().change(id) { it.copy(title = title) }
        File(root, "$id/meeting.json").setLastModified(changed)
    }
    private fun export(): Uri = runBlocking {
        val file = File(context.cacheDir, "meetings.agora").apply { delete() }
        val progress = mutableListOf<Float>()
        exporter.export(Uri.fromFile(file), setOf(ExportCategory.MEETINGS), false) { progress += it }
        assertEquals(progress.sorted(), progress)
        Uri.fromFile(file)
    }
    private fun import(backup: Uri, how: ImportStrategy) = runBlocking { importer.import(backup, mapOf(ExportCategory.MEETINGS to how)) }

    @Test fun meetingsComeBackWithTheirSound() = runBlocking {
        val first = meeting("Plan")
        val silent = meeting("Only text", sound = null)
        val backup = export()
        assertEquals(2, importer.preview(backup).meetingCount)
        root.deleteRecursively()
        assertNull(import(backup, ImportStrategy.SKIP).meetingsImported)
        assertFalse(root.exists())
        val result = import(backup, ImportStrategy.MERGE)
        assertEquals(emptyList<String>(), result.errors)
        assertEquals(2, result.meetingsImported)
        assertEquals("sound of Plan", files().sound(first)!!.readText())
        assertEquals("Only text", files().find(silent)!!.title)
        assertNull(files().sound(silent))
        assertTrue("how voices sound stays on the phone", files().prints(first).isEmpty())
        assertFalse(File(context.filesDir, "meetings-restore").exists())
    }

    @Test fun aMergeKeepsTheNewerVersionAndAReplaceTakesTheBackup() {
        val here = meeting("Changed here"); val there = meeting("Changed there")
        retitle(there, "Newer in the backup", 1_700_000_900_000)
        files().sound(there)!!.delete()
        val backup = export()
        retitle(here, "Newer on the phone", 1_700_000_900_000)
        retitle(there, "Old", 1_700_000_000_000)
        files().compressed(there).writeText("still here")
        val extra = meeting("Only here")
        assertEquals(1, import(backup, ImportStrategy.MERGE).meetingsImported)
        assertEquals("Newer on the phone", files().find(here)!!.title)
        assertEquals("Newer in the backup", files().find(there)!!.title)
        assertEquals("the recording is not lost", "still here", files().sound(there)!!.readText())
        assertEquals(0, import(backup, ImportStrategy.MERGE).meetingsImported)
        import(backup, ImportStrategy.REPLACE)
        assertEquals("Changed here", files().find(here)!!.title)
        assertNull(files().find(extra))
        assertNull(files().sound(there))
    }
}
