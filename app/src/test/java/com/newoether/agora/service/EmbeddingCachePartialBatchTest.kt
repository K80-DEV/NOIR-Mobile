package com.newoether.agora.service

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker.Result
import androidx.work.ProgressUpdater
import androidx.work.WorkerParameters
import androidx.work.impl.utils.futures.SettableFuture
import com.newoether.agora.api.EmbeddingClient
import com.newoether.agora.data.EmbeddingModelConfig
import com.newoether.agora.data.EmbeddingModelType
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.data.local.ChatDatabase
import com.newoether.agora.data.local.ChatEntity
import com.newoether.agora.data.local.MessageEntity
import com.newoether.agora.data.local.RunEntity
import com.newoether.agora.data.local.SemanticIndexLedgerEntity
import com.newoether.agora.data.local.semanticSourceFingerprint
import com.newoether.agora.model.Participant
import com.newoether.agora.model.RunStatus
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class EmbeddingCachePartialBatchTest {
    private lateinit var database: ChatDatabase
    private val model = EmbeddingModelConfig(
        id = "model", name = "Test", type = EmbeddingModelType.REMOTE,
        remoteModelName = "test-model", remoteApiKey = "test-key",
        remoteBaseUrl = "https://embedding.invalid/v1", batchSize = 4,
    )
    private val settings = mockk<SettingsManager>()

    @Before
    fun setUp() = runBlocking {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Application>(), ChatDatabase::class.java,
        ).allowMainThreadQueries().build()
        every { settings.embeddingModels } returns flowOf(listOf(model))
        mockkObject(EmbeddingClient)
        database.chatDao().upsertConversation(ChatEntity(id = "root", title = "Root", lastUpdated = 1))
        database.chatDao().upsertRun(RunEntity(
            id = "run", conversationId = "root", parentRunId = null, status = RunStatus.ACTIVE,
            activeSlot = 1, startedAt = 1, lastCheckpointAt = 1,
        ))
        repeat(4) { index ->
            database.chatDao().insertMessage(MessageEntity(
                id = "message-$index", conversationId = "root", text = "Searchable source $index",
                participant = Participant.USER, timestamp = 1, runId = "run",
            ))
        }
        database.semanticIndexDao().admitModel(model.id, 1)
        Unit
    }

    @After
    fun tearDown() {
        unmockkObject(EmbeddingClient)
        database.close()
    }

    @Test
    fun invalidVectorsRemainPendingWhileLaterValidVectorCommitsAndReplayCompletes() = runBlocking {
        assertPartialBatchAndReplay(SemanticIndexLedgerEntity.STATE_NEEDS_RECONCILE)
    }

    @Test
    fun exactWorkRetainsFailedIdentitiesAndReplayDoesNotRegenerateCommittedVector() = runBlocking {
        val dao = database.semanticIndexDao()
        dao.getDirtyConversations(model.id, null, 10).forEach { owner ->
            assertTrue(dao.markConversationIndexed(model.id, owner.conversationId, owner.sourceRevision, 0))
        }
        assertTrue(dao.completeReconcile(model.id, 0, 2))
        repeat(4) { index ->
            dao.enqueueExactWork(model.id, "message-$index",
                semanticSourceFingerprint("Searchable source $index"), index + 3L)
        }
        assertPartialBatchAndReplay(SemanticIndexLedgerEntity.STATE_PENDING)
        assertEquals(0, dao.getWorkCountThroughRevision(model.id, Long.MAX_VALUE))
    }

    @Test
    fun twoLocalModelsFinishOneAfterTheOtherInsteadOfLoadingForEveryBatch() = runBlocking {
        val locals = listOf("a", "b").map {
            EmbeddingModelConfig(id = it, name = it, type = EmbeddingModelType.LOCAL, localFilePath = "/$it.gguf", batchSize = 1)
        }
        every { settings.embeddingModels } returns flowOf(locals)
        every { settings.activeEmbeddingModelId } returns flowOf("")
        locals.forEach { database.semanticIndexDao().admitModel(it.id, 1) }
        val used = java.util.Collections.synchronizedList(mutableListOf<String>())
        var embed: suspend (List<String>, String) -> List<FloatArray?> = { texts, path ->
            used += path
            delay(20)
            texts.map { floatArrayOf(1f, 0f) }
        }
        fun local() = worker().apply { localModelReady = { true }; embedLocally = { texts, path -> embed(texts, path) } }
        val results = locals.map { async(Dispatchers.IO) { local().cacheModel(it.id, database, settings) } }.awaitAll()
        assertTrue(results.all { it is Result.Success })
        assertEquals(8, used.size)
        assertEquals("each model loads once", 1, used.zipWithNext().count { (one, next) -> one != next })

        // Someone else has the turn until the time is up: nothing runs, and the work is planned again.
        database.chatDao().insertMessage(MessageEntity(id = "later", conversationId = "root", text = "Later text",
            participant = Participant.USER, timestamp = 2, runId = "run"))
        database.semanticIndexDao().requestReconcile("a", 3)
        database.semanticIndexDao().requestReconcile("b", 3)
        var again = 0
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val finish = kotlinx.coroutines.CompletableDeferred<Unit>()
        embed = { texts, path ->
            if (path == "/a.gguf") {
                started.complete(Unit)
                finish.await()
            }
            texts.map { floatArrayOf(1f, 0f) }
        }
        val first = async(Dispatchers.IO) { local().cacheModel("a", database, settings) }
        started.await()
        assertTrue(local().cacheModel("b", database, settings, { true }) { again++ } is Result.Success)
        assertEquals(1, again)
        finish.complete(Unit)
        assertTrue(first.await() is Result.Success)
        assertTrue(local().cacheModel("b", database, settings) is Result.Success)
    }

    @Test
    fun theActiveModelDoesNotWaitUntilAnotherLocalModelIsDone() = runBlocking {
        val locals = listOf("other", "active").map {
            EmbeddingModelConfig(id = it, name = it, type = EmbeddingModelType.LOCAL, localFilePath = "/$it.gguf", batchSize = 1)
        }
        every { settings.embeddingModels } returns flowOf(locals)
        every { settings.activeEmbeddingModelId } returns flowOf("active")
        locals.forEach { database.semanticIndexDao().admitModel(it.id, 1) }
        val used = java.util.Collections.synchronizedList(mutableListOf<String>())
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        fun local() = worker().apply {
            localModelReady = { true }
            embedLocally = { texts, path ->
                used += path
                started.complete(Unit)
                delay(400)
                texts.map { floatArrayOf(1f, 0f) }
            }
        }
        val other = async(Dispatchers.IO) { local().cacheModel("other", database, settings) }
        started.await()
        assertTrue(local().cacheModel("active", database, settings) is Result.Success)
        assertTrue("made way: $used", used.count { it == "/other.gguf" } in 1..3)
        assertEquals(4, used.count { it == "/active.gguf" })
        assertTrue("goes on later", other.await() is Result.Retry)
        assertTrue(local().cacheModel("other", database, settings) is Result.Success)
        assertEquals("nothing is computed twice", 8, used.size)
    }

    private suspend fun assertPartialBatchAndReplay(pendingState: String) {
        coEvery { EmbeddingClient.computeEmbeddings(any(), model.remoteApiKey, model.remoteModelName, model.remoteBaseUrl) } returns listOf(
            null, floatArrayOf(), floatArrayOf(Float.NaN, 1f), floatArrayOf(1f, 0f),
        )
        assertTrue(worker().cacheModel(model.id, database, settings) is Result.Retry)
        assertEquals(listOf("message-3"), database.chatDao()
            .getEmbeddingSearchPage(model.id, 0, 1, 4).map { it.messageId })
        assertEquals(pendingState, database.semanticIndexDao().getLedger(model.id)?.state)
        if (pendingState == SemanticIndexLedgerEntity.STATE_PENDING) {
            assertEquals(3, database.semanticIndexDao().getWorkCountThroughRevision(model.id, Long.MAX_VALUE))
        }

        coEvery { EmbeddingClient.computeEmbeddings(any(), model.remoteApiKey, model.remoteModelName, model.remoteBaseUrl) } answers {
            firstArg<List<String>>().map { floatArrayOf(0f, 1f) }
        }
        assertTrue(worker().cacheModel(model.id, database, settings) is Result.Success)
        assertEquals(4, database.chatDao().getEmbeddingCountByModel(model.id))
        assertEquals(SemanticIndexLedgerEntity.STATE_CURRENT,
            database.semanticIndexDao().getLedger(model.id)?.state)
        coVerify(exactly = 1) { EmbeddingClient.computeEmbeddings(match { it.size == 4 }, model.remoteApiKey,
            model.remoteModelName, model.remoteBaseUrl) }
        coVerify(exactly = 1) { EmbeddingClient.computeEmbeddings(match { it.size == 3 }, model.remoteApiKey,
            model.remoteModelName, model.remoteBaseUrl) }
    }

    private fun worker(): EmbeddingCacheWorker {
        val updater = mockk<ProgressUpdater>()
        every { updater.updateProgress(any(), any(), any()) } returns
            SettableFuture.create<Void>().apply { set(null) }
        val params = mockk<WorkerParameters>(relaxed = true)
        every { params.id } returns UUID.randomUUID()
        every { params.workerContext } returns Dispatchers.Unconfined
        every { params.progressUpdater } returns updater
        return EmbeddingCacheWorker(ApplicationProvider.getApplicationContext<Context>(), params)
    }
}
