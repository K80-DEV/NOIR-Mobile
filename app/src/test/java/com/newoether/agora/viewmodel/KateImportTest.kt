package com.newoether.agora.viewmodel

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.R
import com.newoether.agora.data.ImportSource
import com.newoether.agora.data.KateChatImporter
import com.newoether.agora.data.MemoryManager
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.data.local.ChatDatabase
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.model.AttachmentMeta
import com.newoether.agora.model.Participant
import com.newoether.agora.service.ImportSession
import com.newoether.agora.ui.settings.datacontrol.KaiImportDialog
import io.mockk.mockk
import java.time.Instant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class KateImportTest {
    @get:Rule val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val database = Room.inMemoryDatabaseBuilder(app, ChatDatabase::class.java).allowMainThreadQueries().build()
    private val dao = database.chatDao()
    private val memories = MemoryManager(app)
    private val import = KaiImport(
        app, ConversationRepository(dao, database, scheduleMaintenance = {}), mockk<SettingsManager>(), memories,
        CoroutineScope(Dispatchers.Unconfined), mockk<ImportSession>(relaxed = true), {}, {}, ImportSource.KATE,
    )
    /** The sample that came with the format. */
    private val sample = javaClass.getResource("/kate_export.json")!!.readText()

    @After fun tearDown() = database.close()

    private fun parse(text: String) = KateChatImporter().parse(text.byteInputStream())
    private fun run(text: String) = runBlocking { parse(text)!!.let { import.import(it.conversations, it.memories, it.soul) } }
    private fun at(time: String) = Instant.parse("2026-01-15T$time:00Z").toEpochMilli()
    private fun chats() = runBlocking { dao.getAllConversationsList() }.associateBy { it.title }
    private fun messages(title: String) = runBlocking {
        dao.getMessagesByIds(parse(sample)!!.conversations.single { it.title == title }.messages.map { it.id })
    }.sortedBy { it.timestamp }

    @Test fun chatsKeepTimesOrderAndTheNamesOfMissingFiles() {
        val text = run(sample)
        assertTrue(text, text.startsWith(app.getString(R.string.kate_import_done, 2, 5)))
        assertEquals(setOf("Garden planning", "Example sketch"), chats().keys)
        assertEquals(at("10:02"), chats().getValue("Garden planning").lastUpdated)
        val garden = messages("Garden planning")
        assertEquals(listOf(at("10:00"), at("10:01"), at("10:02")), garden.map { it.timestamp })
        assertEquals(listOf(Participant.USER, Participant.MODEL, Participant.USER), garden.map { it.participant })
        assertEquals(listOf(null, garden[0].id, garden[1].id), garden.map { it.parentId })
        assertEquals("Thanks! \uD83C\uDF31", garden[2].text)
        val file = Json.decodeFromString<AttachmentMeta>(messages("Example sketch")[0].attachmentMeta!!).items.single()
        assertEquals(Triple("image", "example-image.png", true), Triple(file.type, file.fileName, file.unavailable))
    }

    @Test fun theOrderComesFromTheSequence() {
        val turned = sample.replace("\"sequence\": 1", "\"sequence\": 9")
        assertEquals("Prepare", parse(turned)!!.conversations.first().messages.first().content.take(7))
    }

    @Test fun aSecondImportOnlyAddsWhatIsNew() {
        run(sample)
        assertEquals(app.getString(R.string.kai_import_nothing), run(sample))
        val more = sample.replaceFirst("\"messages\": [", """"messages": [{"id":"new","sequence":4,"role":"assistant","created_at":"2026-01-15T10:05:00Z","text":"You're welcome"},""")
        val text = run(more)
        assertTrue(text, text.startsWith(app.getString(R.string.kate_import_done, 1, 1)))
        val new = runBlocking { dao.getMessagesByIds(listOf(parse(more)!!.conversations.first().messages.last().id)) }.single()
        assertEquals(messages("Garden planning").last().id to at("10:05"), new.parentId to new.timestamp)
        assertEquals(2, chats().size)
    }

    @Test fun notesAndPastTasksAreOneMemoryFile() {
        run(sample)
        assertEquals(
            "# Memories from Kate\n\n## Note\n\nExample preference: short bulleted checklists.\n\n## Past tasks\n\n" +
                "From the history of the other app. Nothing here is still to be done.\n\n- Make basil repotting checklist (completed, 2026-01-15)\n",
            memories.readFile("kate-memories.md"),
        )
        assertEquals(1, memories.listFiles().count { it.name.startsWith("kate-memories") })
    }

    @Test fun otherFilesAndUnknownVersionsAreRefused() {
        listOf("[]", "{}", "no json", sample.replace("\"schema_version\": 1", "\"schema_version\": 2"), sample.replace("assistant-portable-export", "other"),
            """{"format":"assistant-portable-export","schema_version":1}""", """{"version":1,"soul_text":"Kai"}""").forEach { assertNull(it, parse(it)) }
        assertNull(ImportSource.KAI.parse("""{"format":"assistant-portable-export","schema_version":1}""".byteInputStream()))
    }

    @Test fun oneDamagedEntryDoesNotStopTheOthers() {
        val found = parse("""{"format":"assistant-portable-export","schema_version":1,"memory_notes":[7,{"text":" "},{"text":"Tea"}],"historical_tasks":[3,{"state":"x"}],
            "conversations":[3,{"id":"a","messages":5},{"id":"b","created_at":"?","messages":[4,{"id":"s","role":"system","text":"no"},{"id":"m","role":"user","text":"Hi","created_at":"soon"}]}]}""")
        assertNotNull(found)
        assertEquals(1 to 1, found!!.conversations.single().shown to found.memories.size)
    }

    @Test fun theDialogSaysThatPastTasksDoNotRun() {
        val export = parse(sample)!!
        var got = 0
        compose.setContent { KaiImportDialog(export, ImportSource.KATE, {}) { chats, facts, _ -> got = chats.size * 10 + facts.size } }
        compose.onNodeWithText(app.getString(R.string.kate_import_info)).assertIsDisplayed()
        compose.onNodeWithText(app.getString(R.string.import_button)).performClick()
        compose.runOnIdle { assertEquals(22, got) }
    }
}
