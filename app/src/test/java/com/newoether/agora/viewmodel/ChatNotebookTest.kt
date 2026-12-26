package com.newoether.agora.viewmodel

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.data.NotebookChoice
import com.newoether.agora.data.NotebookSettings
import com.newoether.agora.data.NotebookStore
import com.newoether.agora.data.local.ChatDatabase
import com.newoether.agora.data.local.ChatEntity
import com.newoether.agora.data.local.MessageEntity
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.MessageSegment
import com.newoether.agora.model.Participant
import com.newoether.agora.model.RunEndReason
import com.newoether.agora.model.RunStatus
import com.newoether.agora.data.local.RunEntity
import com.newoether.agora.tool.LookBackToolProvider
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ChatNotebookTest {
    private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), ChatDatabase::class.java).allowMainThreadQueries().build()
    private val conversations = ConversationRepository(database.chatDao(), database, scheduleMaintenance = {})
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val folder = Files.createTempDirectory("notebook").toFile()
    private val store = NotebookStore(PreferenceDataStoreFactory.create(scope = scope) { folder.resolve("test.preferences_pb") })
    private var next = 0
    private val ids: () -> String = { "%06x".format(++next) }

    @After fun close() { database.close(); scope.cancel(); folder.deleteRecursively() }

    private val answer = "We build a boat.\n\n${ChatNotebook.MARK}\n- fact: The hull is 5.2 m long\n- Person [abcdef]: Ada paints\n* task: buy glue\n- nonsense: no\n- fact: the hull IS 5.2 m long"
    private fun tool(name: String, args: String, result: String) = ChatMessage(id = "model_$name", text = "", participant = Participant.MODEL, segments = listOf(MessageSegment(type = "tool", toolName = name, toolArgs = args, toolResult = result)))

    @Test fun linesStayWordForWordOverManyCompactions() {
        val first = ChatNotebook.compacted(answer, emptyList(), listOf(tool("web_search", "{\"q\":\"glue\"}", "epoxy")), NotebookSettings(), 32_000, ids)
        assertEquals("We build a boat.", ChatNotebook.summary(first))
        val lines = ChatNotebook.read(first)
        assertEquals(listOf("fact" to "The hull is 5.2 m long", "person" to "Ada paints", "task" to "buy glue"), lines.map { it.kind to it.text })
        assertTrue("web_search {\"q\":\"glue\"} → epoxy" in first)

        val task = lines.last().id
        val second = ChatNotebook.compacted("Going on.\n${ChatNotebook.MARK}\n- gone [$task]\n- decision: Epoxy it is", lines, emptyList(), NotebookSettings(), 32_000, ids)
        assertEquals(listOf("The hull is 5.2 m long", "Ada paints", "Epoxy it is"), ChatNotebook.read(second).map { it.text })
        assertFalse(ChatNotebook.CALLS in second)
    }

    @Test fun whatTheUserWroteIsNeverDropped() {
        val mine = NotebookLine("aaaaaa", "fact", "My line", byUser = true)
        val many = List(200) { NotebookLine("%06x".format(it), "fact", "Line $it ${"x".repeat(300)}") }
        val text = ChatNotebook.compacted("Sum\n${ChatNotebook.MARK}\n- gone [aaaaaa]", listOf(mine) + many, emptyList(), NotebookSettings(), 4_000, ids)
        val kept = ChatNotebook.read(text)
        assertTrue(mine in kept)
        assertTrue("the newest line stays", many.last() in kept)
        assertTrue("it fits a small model", text.length < 3_000)
    }

    @Test fun editingLeavesEverythingElseAlone() {
        val text = ChatNotebook.compacted(answer, emptyList(), listOf(tool("a", "{}", "b")), NotebookSettings(), 32_000, ids) + "\n\n${ChatNotebook.RECENT}\nUSER: - [abcdef] fact: not a line"
        val only = listOf(NotebookLine("bbbbbb", "fact", "Changed", true))
        val changed = ChatNotebook.write(text, only)
        assertEquals(only, ChatNotebook.read(changed))
        assertEquals(ChatNotebook.summary(text), ChatNotebook.summary(changed))
        assertEquals(text.substringAfter(ChatNotebook.CALLS), changed.substringAfter(ChatNotebook.CALLS))
        val none = ChatNotebook.write(changed, emptyList())
        assertFalse(ChatNotebook.HEAD in none)
        assertEquals(only, ChatNotebook.read(ChatNotebook.write(none, only)))
        assertEquals(text.substringAfter(ChatNotebook.RECENT), ChatNotebook.write(none, only).substringAfter(ChatNotebook.RECENT))
    }

    private suspend fun row(id: String, parent: String?, text: String, who: Participant = Participant.USER, thoughts: String? = null, segments: List<MessageSegment>? = null) = conversations.upsertMessage(MessageEntity(
        id = id, conversationId = "chat", parentId = parent, text = text, participant = who, timestamp = 1_700_000_000_000L + next++, runId = "run", runSequence = next.toLong(),
        thoughts = thoughts, toolCallJson = segments?.let { Json.encodeToString(it) },
    ))

    private suspend fun talk() {
        database.chatDao().upsertConversation(ChatEntity("chat", "Chat"))
        database.chatDao().upsertConversation(ChatEntity("other", "Other"))
        database.chatDao().upsertRun(RunEntity(id = "run", conversationId = "chat", parentRunId = null, status = RunStatus.COMPLETED, activeSlot = null, startedAt = 1, lastCheckpointAt = 1, endedAt = 2, endReason = RunEndReason.MODEL_COMPLETED))
        row("user_first_0001", null, "The code of the door is 4711")
        row("model_first_0002", "user_first_0001", "Noted", Participant.MODEL, thoughts = "A number for a door")
        val text = ChatNotebook.compacted(answer, emptyList(), emptyList(), NotebookSettings(), 32_000, ids)
        row("compact_0003", "model_first_0002", text, Participant.MODEL, segments = listOf(MessageSegment(type = "answer", content = text)))
        row("user_second_0004", "compact_0003", "And now?")
    }

    @Test fun theAiFindsWhatWasSummedUp() = runBlocking {
        talk()
        val provider = LookBackToolProvider(conversations)
        val context = GenerationContext(conversationId = "chat", lookBack = NotebookSettings())
        assertEquals(1, provider.definitions(context).size)
        assertTrue(provider.definitions(context.copy(lookBack = null)).isEmpty())
        suspend fun ask(arguments: String, ctx: GenerationContext = context) = provider.execute("look_back", arguments, ctx)
        assertTrue("4711" in ask("""{"what":"messages","query":"door CODE"}"""))
        assertTrue("A number for a door" in ask("""{"what":"thinking"}"""))
        assertTrue("switched off" in ask("""{"what":"thinking"}""", context.copy(lookBack = NotebookSettings(thinking = 0))))
        assertTrue("Ada paints" in ask("""{"what":"notebook"}"""))
        assertEquals("The code of the door is 4711", ask("""{"what":"message","id":"user_first_0001"}"""))
        assertTrue("another chat stays closed", ask("""{"what":"message","id":"user_first_0001"}""", context.copy(conversationId = "other")).startsWith("Error"))
        assertTrue(ask("""{"what":"everything"}""").startsWith("Error"))
        assertTrue(ask("not json").startsWith("Error"))
    }

    @Test fun theToolComesWithTheFirstCompactionAndTheChoiceOfTheChat() = runBlocking {
        talk()
        assertNotNull(lookBack(store, conversations, "chat"))
        assertNull(lookBack(store, conversations, "other"))
        store.choose("chat", NotebookChoice(on = false))
        assertNull(lookBack(store, conversations, "chat"))
        store.change { it.copy(shortenResults = true) }
        assertNotNull("shortened results can be opened", lookBack(store, conversations, "other"))
    }

    @Test fun theUserCorrectsTheNotebook() = runBlocking {
        talk()
        assertNull(readNotebook(conversations, "other"))
        assertEquals(3, readNotebook(conversations, "chat")!!.size)
        assertTrue(changeNotebook(conversations, "chat") { lines -> lines.drop(1) + NotebookLine("cccccc", "file", "plan.pdf", true) })
        assertEquals(listOf("Ada paints", "buy glue", "plan.pdf"), readNotebook(conversations, "chat")!!.map { it.text })
        val row = conversations.getMessage("compact_0003")!!
        val segment = Json.decodeFromString<List<MessageSegment>>(row.toolCallJson!!).single()
        assertEquals("both copies of the text change", row.text, segment.content)
        assertFalse(changeNotebook(conversations, "other") { it })
    }

    @Test fun oldResultsAreShortenedInSteps() {
        fun talk(turns: Int) = (0 until turns).flatMap { listOf(
            ChatMessage(id = "user_$it", text = "q$it", participant = Participant.USER),
            ChatMessage(id = "result_$it", text = "r".repeat(5_000), participant = Participant.USER, runId = "run"),
        ) }
        fun short(turns: Int) = talk(turns).withShortResults(true).count { it.text.length in 2..4_999 && it.id.startsWith("result_") }
        val all = talk(9)
        assertTrue(all.withShortResults(false) === all)
        assertEquals(listOf(0, 0, 4, 4, 4, 4, 8), listOf(3, 6, 7, 8, 9, 10, 11).map(::short))
        assertTrue("look_back" in talk(7).withShortResults(true)[1].text)
    }

    @Test fun earlyIsBeforeTheUsualBorder() {
        assertEquals(listOf(75, 65, 50), listOf(90, 80, 55).map(EarlyCompaction::threshold))
    }
}
