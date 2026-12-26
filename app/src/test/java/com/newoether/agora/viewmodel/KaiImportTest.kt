package com.newoether.agora.viewmodel

import android.app.Application
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.R
import com.newoether.agora.data.ImportSource
import com.newoether.agora.data.KaiChatImporter
import com.newoether.agora.data.MemoryManager
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.data.SystemPromptEntry
import com.newoether.agora.data.local.ChatDatabase
import com.newoether.agora.data.local.MessageEntity
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.model.AttachmentMeta
import com.newoether.agora.model.Participant
import com.newoether.agora.service.ImportSession
import com.newoether.agora.ui.settings.datacontrol.KaiImportDialog
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class KaiImportTest {
    @get:Rule val compose = createComposeRule()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val database = Room.inMemoryDatabaseBuilder(app, ChatDatabase::class.java).allowMainThreadQueries().build()
    private val dao = database.chatDao()
    private val prompts = MutableStateFlow(listOf(SystemPromptEntry(id = "mine", title = "Mine", content = "Own")))
    private val settings = mockk<SettingsManager> {
        every { systemPrompts } returns prompts
        coEvery { saveSystemPrompts(any()) } answers { prompts.value = firstArg() }
    }
    private val memories = MemoryManager(app)
    private val import = KaiImport(
        app, ConversationRepository(dao, database, scheduleMaintenance = {}), settings, memories,
        CoroutineScope(Dispatchers.Unconfined), mockk<ImportSession>(relaxed = true), {}, {},
    )
    private val picture = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 1, 0)

    @After fun tearDown() = database.close()

    private fun b64(bytes: ByteArray) = Base64.getEncoder().encodeToString(bytes)

    private fun file(messages: String) = """{"version":1,"soul_text":" You are Kai. ","memory_enabled":true,
        "agent_memories":[{"key":"tea","content":"Likes tea","category":"SOMETHING_NEW"},{"key":"x"},7],
        "instance_settings":[{"instanceId":"openai","api_key":"sk-private"}],"email_passwords":{"a":"secret"},
        "conversations":[{"id":"c1","createdAt":1000,"updatedAt":9000,"title":"First\n chat","type":"chat","messages":[$messages]},
        {"id":"broken","messages":5},{"id":"empty","createdAt":1,"updatedAt":1,"messages":[]}]}"""

    private val first = """
        {"id":"m1","role":"user","content":"Look","attachments":[
          {"data":"${b64(picture)}","mimeType":"text/plain","fileName":"../../dot.txt"},
          {"data":"${b64("hello".toByteArray())}","mimeType":"text/plain","fileName":"note.txt"},
          {"data":"${b64(byteArrayOf(1, 0, 2))}","mimeType":"application/x"},{"data":"","mimeType":"image/png"}]},
        {"id":"m2","role":"assistant","content":"I should search","isThinking":true,"reasoningContent":"I should search"},
        {"id":"m3","role":"tool","content":"output"},
        {"id":"m4","role":"assistant","content":"A dot","reasoningContent":"One pixel"}"""

    private fun parse(messages: String) = KaiChatImporter().parse(file(messages).byteInputStream())!!

    private fun run(messages: String) = runBlocking { parse(messages).let { import.import(it.conversations, it.memories, it.soul) } }

    private fun chain(): List<MessageEntity> = runBlocking {
        dao.getMessagesByIds(listOf("m1", "m2", "m3", "m4", "m5", "m6", "m7", "own")).sortedBy { it.timestamp }
    }

    @Test fun chatsKeepFilesThoughtsAndOrder() {
        val text = run(first)
        assertTrue(text, text.startsWith(app.getString(R.string.kai_import_done, 1, 2)))
        val chat = runBlocking { dao.getConversation("c1") }!!
        assertEquals("First chat" to 9000L, chat.title to chat.lastUpdated)
        val (question, answer) = chain()
        assertEquals(listOf("m1", "m4"), listOf(question.id, answer.id))
        assertEquals("m1", answer.parentId)
        assertEquals(Participant.USER to Participant.MODEL, question.participant to answer.participant)
        assertEquals("I should search\n\nOne pixel", answer.thoughts)
        val items = Json.decodeFromString<AttachmentMeta>(question.attachmentMeta!!).items
        assertEquals(listOf("image", "file", "file", "image"), items.map { it.type })
        assertEquals(listOf("dot.txt", "note.txt", "file.bin", null), items.map { it.fileName })
        assertEquals(listOf(null, "hello", null, null), items.map { it.textContent })
        assertEquals("image/png" to 0, items[0].mimeType to items[0].imageIndex)
        assertTrue(items[3].unavailable)
        val saved = File(question.images.single())
        assertEquals(File(app.filesDir, "images"), saved.parentFile)
        assertArrayEquals(picture, saved.readBytes())
        assertEquals("${app.filesDir}", File(items[1].originalUri!!.removePrefix("file://")).parent)
    }

    @Test fun aSecondImportOnlyAddsWhatIsNew() {
        run(first)
        val files = File(app.filesDir, "images").list()!!.size
        assertEquals(app.getString(R.string.kai_import_nothing), run(first))
        assertEquals(files, File(app.filesDir, "images").list()!!.size)
        run("""$first,{"id":"m5","role":"user","content":"More"},{"id":"m6","role":"assistant","content":"Yes"}""")
        assertEquals(listOf("m1", "m4", "m5", "m6"), chain().map { it.id })
        assertEquals(listOf(null, "m1", "m4", "m5"), chain().map { it.parentId })
        // Kai has dropped everything that was imported before.
        run("""{"id":"m7","role":"user","content":"Later"}""")
        assertEquals("m6", chain().single { it.id == "m7" }.parentId)
        assertEquals("m7", chain().last().id)
    }

    @Test fun memoriesAndPromptAreAddedOnceAndReplaceNothing() {
        memories.createFile(ImportSource.KAI.memoryFile, "Mine")
        val text = run(first)
        assertTrue(text, app.getString(R.string.kai_import_memory_done, "kai-memories-2.md") in text)
        run(first)
        assertEquals("Mine", memories.readFile(ImportSource.KAI.memoryFile))
        assertEquals("# Memories from Kai\n\n## tea\n\nLikes tea\n", memories.readFile("kai-memories-2.md"))
        assertEquals(listOf("Mine", "Kai"), prompts.value.map { it.title })
        assertEquals("You are Kai.", prompts.value.last().systemItems.single().value)
        assertFalse(memories.listFiles().any { it.name == "kai-memories-3.md" })
    }

    @Test fun otherFilesAreRefused() {
        listOf("[]", "{}", "no json", """{"version":1}""", """{"conversations":[{"uuid":"c","chat_messages":[]}]}""").forEach {
            assertNull(it, KaiChatImporter().parse(it.byteInputStream()))
        }
    }

    @Test fun theDialogImportsOnlyWhatIsChosen() {
        val export = parse(first)
        var got: Triple<Int, Int, String>? = null
        compose.setContent { KaiImportDialog(export, ImportSource.KAI, {}) { chats, facts, soul -> got = Triple(chats.size, facts.size, soul) } }
        val button = compose.onNodeWithText(app.getString(R.string.import_button))
        compose.onNodeWithText(app.getString(R.string.kai_import_memories, 1)).performClick()
        button.performClick()
        compose.runOnIdle { assertEquals(Triple(1, 0, "You are Kai."), got) }
        compose.onNodeWithText("First chat").performClick()
        compose.onNodeWithText(app.getString(R.string.kai_import_prompt)).performClick()
        button.assertIsNotEnabled()
    }
}
