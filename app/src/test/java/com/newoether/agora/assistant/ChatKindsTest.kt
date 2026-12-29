package com.newoether.agora.assistant

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.data.PromptItemType
import com.newoether.agora.data.PromptTemplateItem
import com.newoether.agora.data.SystemPromptEntry
import com.newoether.agora.data.local.ChatDatabase
import com.newoether.agora.data.local.ChatEntity
import com.newoether.agora.data.local.ChatKind
import com.newoether.agora.data.local.MessageEntity
import com.newoether.agora.data.local.RunEntity
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.model.MessageStatus
import com.newoether.agora.model.Participant
import com.newoether.agora.model.RunEndReason
import com.newoether.agora.model.RunStatus
import com.newoether.agora.tool.RagToolProvider
import com.newoether.agora.tool.wantedKinds
import com.newoether.agora.viewmodel.GenerationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ChatKindsTest {
    private val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Application>(), ChatDatabase::class.java)
        .allowMainThreadQueries().build()
    private val dao = database.chatKindDao()
    private var clock = 1_000_000_000_000L
    private var stored: String? = null
    private fun kinds() = ChatKinds(dao, CoroutineScope(Dispatchers.Default), { stored }, { stored = it }, { clock })
    private val kinds = kinds()

    @After fun close() = database.close()

    private fun entry(on: Boolean, at: Long) = JsonArray(listOf(JsonPrimitive(on), JsonPrimitive(at)))

    private suspend fun chat(id: String, text: String, age: Long = 0, pinned: Boolean = false) {
        val at = clock - TimeUnit.DAYS.toMillis(age)
        val chats = database.chatDao()
        chats.upsertConversation(ChatEntity(id = id, title = "Title $id", lastUpdated = at, isPinned = pinned))
        chats.insertRun(RunEntity(id = "run_$id", conversationId = id, parentRunId = null, activeSlot = null, status = RunStatus.COMPLETED, startedAt = at, lastCheckpointAt = at, endedAt = at, endReason = RunEndReason.MODEL_COMPLETED))
        chats.insertMessage(MessageEntity(id = "m_$id", conversationId = id, parentId = null, runId = "run_$id", text = text, participant = Participant.USER, status = MessageStatus.SUCCESS, timestamp = at))
    }

    @Test fun aChatOfTheAssistantBecomesAnOrdinaryOneOnceTheUserWritesInIt() = runBlocking {
        kinds.prompt = { "short" }
        kinds.sending("a", isNew = true, byAssistant = true)
        kinds.sending("b", isNew = true, byAssistant = false)
        assertEquals("short" to null, kinds.promptFor("a") to kinds.promptFor("b"))
        kinds.sending("a", isNew = false, byAssistant = true)
        assertTrue(kinds.isAssistant("a"))
        kinds.sending("a", isNew = false, byAssistant = false)
        assertNull(kinds.promptFor("a"))
        // The panel goes on with it, but it stays where the user looks for it.
        kinds.sending("a", isNew = false, byAssistant = true)
        assertFalse(kinds.isAssistant("a"))
        kinds.move(listOf("a", "b"), true)
        assertTrue(kinds.isAssistant("a") && kinds.isAssistant("b"))
    }

    @Test fun theServerDecidesAndNothingChangedMeanwhileIsLost() = runBlocking {
        kinds.move(listOf("a", "b", "c"), true)
        val sent = mutableListOf<NoirKinds>()
        kinds.sync("me", mapOf("c" to "C")) { new ->
            sent += new
            clock += 10
            kinds.move(listOf("b"), false)
            NoirKinds(new.kinds + ("a" to entry(false, 5)) + ("web" to entry(true, 6)) + ("odd" to JsonArray(emptyList())), listOf(30, 7))
        }
        assertEquals(setOf("a", "b", "C"), sent.single().kinds.keys)
        assertNull(sent.single().days)
        assertEquals(mapOf("a" to false, "b" to false, "c" to true, "web" to true), dao.all().associate { it.conversationId to it.assistant })
        assertEquals(30, kinds.keep.value.days)
        // Only what is new goes out the next time, also after a restart, and everything again to another account.
        val again = kinds()
        assertEquals(30, again.keep.value.days)
        again.sync("me", emptyMap()) { sent += it; NoirKinds(it.kinds, listOf(30, 7)) }
        assertEquals(setOf("b"), sent.last().kinds.keys)
        again.setKeep(90)
        again.sync("me", emptyMap()) { sent += it; NoirKinds(it.kinds, it.days) }
        assertEquals(emptySet<String>() to 90L, sent.last().kinds.keys to sent.last().days?.first())
        again.sync("other", emptyMap()) { sent += it; NoirKinds(it.kinds, it.days) }
        assertEquals(setOf("a", "b", "c", "web"), sent.last().kinds.keys)
        assertEquals(90L, sent.last().days?.first())
    }

    @Test fun oldOnesGoOnlyWhenAskedAndPinnedOnesStay() = runBlocking {
        for ((id, age) in mapOf("old" to 40L, "edge" to 30L, "new" to 1L, "ordinary" to 400L)) chat(id, "x", age)
        chat("pinned", "x", 400, pinned = true)
        kinds.move(listOf("old", "edge", "new", "pinned"), true)
        assertEquals(emptyList<ChatEntity>(), kinds.old(connected = false))
        kinds.setKeep(29)
        assertEquals(setOf("old", "edge"), kinds.old(connected = false).map { it.id }.toSet())
        assertEquals(setOf("old"), kinds.old(connected = true).map { it.id }.toSet())
        assertFalse(kinds.isAssistant("pinned"))
    }

    @Test fun aBackupBringsThemBackWithoutUndoingNewerMoves() = runBlocking {
        kinds.move(listOf("a", "b"), true)
        val saved = kinds.saved()
        clock += 5
        kinds.move(listOf("a"), false)
        dao.put(listOf(ChatKind("b", false, 1)))
        kinds.restore(saved)
        assertEquals(false to true, kinds.isAssistant("a") to kinds.isAssistant("b"))
    }

    @Test fun theAgentChoosesWhichKindToSearch() = runBlocking {
        val repository = ConversationRepository(database.chatDao(), database, scheduleMaintenance = {})
        val tools = RagToolProvider(repository)
        chat("project", "the blue lamp of the plan")
        chat("quick", "turn off the lamp")
        suspend fun call(tool: String, args: String, chat: String? = null): JsonObject =
            Json.parseToJsonElement(tools.execute(tool, args, GenerationContext(accessPastConversations = true, conversationId = chat))).jsonObject
        assertNull(call("conversation_list", "{}")["kind"])
        kinds.move(listOf("quick"), true)
        for ((tool, list, key) in listOf(Triple("conversation_search", "results", "conversation_id"), Triple("conversation_list", "conversations", "id"))) {
            suspend fun found(more: String = "", chat: String? = null) =
                call(tool, """{"query":"lamp"$more}""", chat)[list]!!.jsonArray.map { it.jsonObject.getValue("kind").jsonPrimitive.content to it.jsonObject.getValue(key).jsonPrimitive.content }
            val chats = listOf("chats" to "project")
            val assistant = listOf("assistant" to "quick")
            assertEquals(chats, found())
            assertEquals(assistant, found(chat = "quick"))
            assertEquals(assistant, found(""","kind":"voice assistant""""))
            assertEquals(chats, found(""","kind":"chats"""", chat = "quick"))
            assertEquals(chats + assistant, found(""","kind":"both""""))
        }
        assertEquals("2", call("conversation_list", """{"kind":"both"}""").getValue("total").jsonPrimitive.content)
        assertTrue("kind=assistant" in call("conversation_search", """{"query":"turn off"}""").getValue("hint").jsonPrimitive.content)
        // One chat by its id is found whatever it is.
        assertEquals("1", call("conversation_search", """{"query":"lamp","conversation_id":"quick"}""").getValue("count").jsonPrimitive.content)
    }

    @Test fun theWordsForAKindNeedNotBeExact() {
        assertEquals(listOf(false), wantedKinds("  Project Chats", inAssistantChat = true))
        assertEquals(listOf(true), wantedKinds("phone", inAssistantChat = false))
        for (both in listOf("all", "chats and assistant", "assistant and chats", "Everything")) assertEquals(both, listOf(false, true), wantedKinds(both, false))
        assertEquals(listOf(true), wantedKinds(" ", inAssistantChat = true))
    }

    @Test fun theShortPromptKeepsWhatNoirFillsInAndKnowsWhenItIsOld() {
        fun item(type: PromptItemType, value: String) = PromptTemplateItem(type = type, value = value)
        val main = SystemPromptEntry(title = "Main", systemItems = listOf(item(PromptItemType.CUSTOM, "You are Nova."), item(PromptItemType.PREDEFINED, "active_memory"), item(PromptItemType.CUSTOM, "Be kind.")))
        assertEquals("You are Nova.\n\nBe kind.", AssistantPrompt.text(main))
        val items = AssistantPrompt.items(" Nova, kind. ", main)
        assertEquals(listOf("Nova, kind.\n", "active_memory"), items.map { it.value })
        val made = SystemPromptEntry(title = "Short", systemItems = items)
        val short = ShortPrompt(made.id, AssistantPrompt.mark(main), AssistantPrompt.mark(made))
        assertFalse(AssistantPrompt.outdated(short, main.copy(title = "Renamed")) || AssistantPrompt.changed(short, made))
        assertTrue(AssistantPrompt.outdated(short, main.copy(systemItems = main.systemItems.drop(1))))
        assertTrue(AssistantPrompt.changed(short, made.copy(systemItems = AssistantPrompt.items("Mine", main))))
    }
}
