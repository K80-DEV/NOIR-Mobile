package com.newoether.agora.viewmodel

import android.app.Application
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.api.GenerationError
import com.newoether.agora.api.LlmProvider
import com.newoether.agora.api.ProviderConfig
import com.newoether.agora.api.StreamEvent
import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.api.ToolFunction
import com.newoether.agora.api.ToolParameters
import com.newoether.agora.data.ChatBackupSettings
import com.newoether.agora.data.ChatBackupStore
import com.newoether.agora.data.local.ChatDatabase
import com.newoether.agora.data.local.ChatEntity
import com.newoether.agora.data.local.MessageEntity
import com.newoether.agora.data.local.RunEntity
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.MessageStatus
import com.newoether.agora.model.Participant
import com.newoether.agora.model.RunEffect
import com.newoether.agora.model.RunStatus
import com.newoether.agora.tool.ToolProvider
import com.newoether.agora.util.Constants
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Backup models in the real generation loop, with a real database. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ChatBackupsRunTest {
    @get:Rule val folder = TemporaryFolder()

    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val database = Room.inMemoryDatabaseBuilder(app, ChatDatabase::class.java).allowMainThreadQueries().build()
    private val conversations = ConversationRepository(database.chatDao(), database, scheduleMaintenance = {})
    private var toolRuns = 0

    private val clock = object : ToolProvider {
        override fun definitions(ctx: GenerationContext) =
            listOf(ToolDefinition(function = ToolFunction("test_clock", "Tells the time", ToolParameters(properties = emptyMap()))))
        override fun handles(name: String) = name == "test_clock"
        override suspend fun execute(name: String, arguments: String, ctx: GenerationContext): String {
            toolRuns++
            return "It is noon"
        }
    }

    private class Service(override val name: String, val reply: suspend (Int) -> List<StreamEvent>) : LlmProvider {
        val requests = mutableListOf<Pair<List<ChatMessage>, ProviderConfig>>()
        override val defaultBaseUrl = ""
        override suspend fun fetchModels(apiKey: String, baseUrl: String?) = emptyList<String>()
        override fun generateResponse(messages: List<ChatMessage>, config: ProviderConfig): Flow<StreamEvent> = flow {
            requests += messages to config
            reply(requests.size).forEach { emit(it) }
        }
    }

    @After fun close() = database.close()

    private fun config(service: String) = GenerationConfig(
        providerName = service, modelId = "$service-model", apiKey = "key of $service", effectiveSystemPrompt = "Be kind",
        codeExecutionEnabled = false, googleSearchEnabled = false, thinkingEnabled = false, baseUrl = "https://$service.invalid",
    )

    private suspend fun run(chat: String, main: Service, backup: Service): MessageEntity {
        val run = "run-$chat"
        database.chatDao().upsertConversation(ChatEntity(chat, "Chat", modelId = "one:one-model"))
        conversations.createRunWithMessages(
            RunEntity(run, chat, null, RunStatus.ACTIVE, activeSlot = 1, startedAt = 1, lastCheckpointAt = 1),
            listOf(
                MessageEntity("u-$chat", chat, null, "What time is it?", participant = Participant.USER, timestamp = 1,
                    runId = run, runSequence = 0, consumedAtPass = 0),
                MessageEntity("m-$chat", chat, "u-$chat", "", participant = Participant.MODEL, timestamp = 2,
                    status = MessageStatus.SENDING, modelName = "one:one-model", runId = run, runSequence = 1),
            ),
            emptyMap(), null, touchConversationOnAdmission = false,
        )
        val manager = GenerationManager(app, conversations, mockk(relaxed = true), mockk(relaxed = true), app,
            additionalToolProviders = listOf(clock))
        manager.generate(
            conversationId = chat, modelMessageId = "m-$chat", startTime = 2, modelName = "one:one-model", runId = run,
            pass = 0, ownerToken = 1,
            config = config("one").copy(backups = ChatBackups(
                listOf(BackupModel("two:two-model", config("two"), false)), mapOf("two:two-model" to "Two"), 10, 5)),
            ctx = GenerationContext(conversationId = chat, foregroundServiceManagedExternally = true),
            providerInstances = mapOf("one" to main, "two" to backup), generationJob = null,
            callbacks = GenerationCallbacks(
                onStreamUpdate = {}, onLoadingChange = {}, onStreamClear = {}, isLatestPersist = { true },
                onProviderPassRequested = { RunEffect.StartProviderPass(it) },
                onProviderPassCompleted = { identity, result -> RunEffect.ProviderPassAccepted(identity, result) },
                onRunFinalizationRequested = { identity, status, reason, unread -> RunEffect.FinalizeRun(identity, status, reason, unread) },
                onRunFinalizationCompleted = { _, _ -> true },
            ),
        )
        return checkNotNull(conversations.getMessage("m-$chat"))
    }

    private val call = StreamEvent.ToolCallRequest("call_1", "test_clock", "{}")
    private val down = StreamEvent.Error(GenerationError.Api("503", null, "overloaded"))

    @Test
    fun `the backup finishes an answer that the own model began with a tool`() = runBlocking {
        val main = Service("one") { if (it == 1) listOf(call) else listOf(StreamEvent.TextChunk("It is"), down) }
        val backup = Service("two") { listOf(StreamEvent.TextChunk("Noon, says the clock")) }
        val answer = run("begun", main, backup)

        assertEquals(MessageStatus.SUCCESS, answer.status)
        assertEquals("Noon, says the clock", answer.text)
        assertEquals("two:two-model", answer.modelName)
        assertEquals("the tool did not run again", 1, toolRuns)
        assertEquals(2, main.requests.size)
        val (messages, config) = backup.requests.single()
        assertTrue(messages.any { "It is noon" in it.text || it.segments.orEmpty().any { part -> "It is noon" in part.toString() } })
        assertEquals("two-model", config.modelId)
        assertEquals("key of two", config.apiKey)
        assertEquals("Be kind", config.systemPrompt)
        assertEquals(listOf("test_clock"), config.tools?.map { it.function.name }?.filter { it == "test_clock" })
    }

    @Test
    fun `when nobody answers, the chat shows the error of the own model`() = runBlocking {
        val main = Service("one") { listOf(down) }
        val backup = Service("two") { listOf(StreamEvent.Error(GenerationError.Api("401", null, "bad key of two"))) }
        val answer = run("down", main, backup)
        assertEquals(MessageStatus.ERROR, answer.status)
        assertEquals("one request each, because neither failure can be waited out", 1 to 1, main.requests.size to backup.requests.size)
    }

    // --- Which models may stand in

    private fun store(vararg models: String): ChatBackupStore = runBlocking {
        val data: DataStore<Preferences> = PreferenceDataStoreFactory.create { folder.newFile("${System.nanoTime()}.preferences_pb").also { it.delete() } }
        ChatBackupStore(data).also { it.save(ChatBackupSettings(models.toList(), 25, 15)) }
    }

    private suspend fun captured(store: ChatBackupStore, main: String): GenerationAdmissionSnapshot {
        val fixture = RequestBuilderFixture(Constants.PROVIDER_OPENAI, false, chatBackups = store)
        every { fixture.providerRegistry.providerForModel(any()) } answers { firstArg<String>().substringBefore(':') }
        every { fixture.providerRegistry.isConfigured(any(), any()) } answers { firstArg<String>() != "NoKey" }
        every { fixture.providerRegistry.generationSnapshot() } returns mapOf("OpenAI" to mockk(), "Local" to mockk())
        every { fixture.settings.modelAliases } returns MutableStateFlow(mapOf("OpenAI:b" to "Bee"))
        return fixture.builder.captureAdmissionSnapshot("conversation", "run", main)
    }

    @Test
    fun `a run freezes the usable backups with their own settings and the prompt of the chat`() = runBlocking {
        val snapshot = captured(store("OpenAI:a", "NoKey:x", "OpenAI:b"), "OpenAI:a")
        val backups = checkNotNull(snapshot.config.backups)
        assertEquals(listOf("OpenAI:b"), backups.models.map(BackupModel::id))
        assertEquals("Bee", backups.names["OpenAI:b"])
        assertEquals(25 to 15, backups.retryCalls to backups.retryMinutes)
        val own = backups.models.single().config
        assertEquals(snapshot.config.promptTemplate, own.promptTemplate)
        assertNotNull(own.requestResolver)
        assertEquals("summaries have them too", backups, snapshot.automaticCompact.generationConfig.backups)
    }

    @Test
    fun `a local chat only leaves the phone when that is allowed`() = runBlocking {
        val store = store("OpenAI:b")
        assertNull(captured(store, "Local:a").config.backups)
        store.allowCloud(true)
        assertEquals(1, captured(store, "Local:a").config.backups?.models?.size)
        assertTrue(store.cloudAllowed.first())
    }
}
