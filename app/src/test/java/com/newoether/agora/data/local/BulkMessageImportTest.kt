package com.newoether.agora.data.local

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.model.Participant
import com.newoether.agora.model.RunStatus
import com.newoether.agora.model.RunEndReason
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28, 35], application = Application::class)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class BulkMessageImportTest {
    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun run(id: String, parent: String? = null, at: Long = 1) =
        RunEntity(
        id = id, conversationId = "c", parentRunId = parent, status = RunStatus.COMPLETED, activeSlot = null,
        startedAt = at, lastCheckpointAt = at, endedAt = at, endReason = RunEndReason.MODEL_COMPLETED,
    )

    private fun message(id: String, text: String, who: Participant = Participant.USER) =
        MessageEntity(id = id, conversationId = "c", text = text, participant = who, timestamp = 1, runId = "r")

    private fun <T> database(block: suspend (ChatDatabase) -> T): T = runBlocking {
        context.deleteDatabase(ChatDatabase.DB_NAME)
        val db = ChatDatabase.build(context)
        try {
            db.chatDao().upsertConversation(ChatEntity("c", "Chat"))
            db.chatDao().insertRun(run("r"))
            db.semanticIndexDao().insertLedger(SemanticIndexLedgerEntity("model", updatedAt = 1))
            block(db)
        } finally {
            db.close()
            context.deleteDatabase(ChatDatabase.DB_NAME)
        }
    }

    /** Everything that a message write touches, except for times and random tokens. */
    private fun ChatDatabase.dump(): Map<String, List<String>> = mapOf(
        "messages" to "SELECT id, text, participant, runId FROM messages ORDER BY id",
        "sources" to "SELECT messageId, conversationId, eligible, hex(sourcePrefix), sourceFingerprint, searchLength, historyEligible FROM semantic_sources ORDER BY messageId",
        "conversations" to "SELECT conversationId, sourceRevision, eligibleCount, cacheEligible FROM semantic_conversations",
        "counts" to "SELECT modelId, conversationId, cachedCount FROM semantic_model_conversations",
        "ledger" to "SELECT modelId, state, sourceRevision FROM semantic_index_ledger",
        "vectors" to "SELECT messageId, modelId FROM embeddings ORDER BY messageId",
        "attachments" to "SELECT kind, ownerId, dirty FROM attachment_reference_owners ORDER BY kind, ownerId",
    ).mapValues { (_, sql) ->
        openHelper.readableDatabase.query(sql).use { cursor ->
            buildList { while (cursor.moveToNext()) add((0 until cursor.columnCount).joinToString("|") { cursor.getString(it) ?: "null" }) }
        }
    }

    @Test fun `many messages at once leave the same data as one by one`() {
        val before = listOf(message("m1", "old"), message("m2", "same"), message("gone", "x"))
        val vectors = listOf("m1", "m2", "gone").map {
            EmbeddingEntity(messageId = it, modelId = "model", embedding = ByteArray(4), dimension = 1, chunkText = "t")
        }
        val incoming = listOf(message("m1", "changed"), message("m2", "same"), message("tool_1", "output"),
            message("empty", ""), message("system", "s", Participant.entries.first { it != Participant.USER && it != Participant.MODEL })) +
            (0 until 600).map { message("n$it", "text $it é😀", if (it % 2 == 0) Participant.USER else Participant.MODEL) } +
            message("n5", "twice in different batches") + message("n599", "twice in one batch")
        fun result(write: suspend ChatDao.(List<MessageEntity>) -> Unit) = database { db ->
            before.forEach { db.chatDao().upsertMessage(it) }
            vectors.forEach { db.chatDao().upsertEmbedding(it) }
            db.chatDao().write(incoming)
            db.dump()
        }
        val single = result { messages -> messages.forEach { upsertMessage(it) } }
        val bulk = result { upsertMessages(it) }
        single.forEach { (table, rows) -> assertEquals(table, rows, bulk[table]) }
        assertEquals(606, bulk.getValue("messages").size)
    }

    @Test fun `existing runs stay and a large merge does not hit the limit of old Android versions`() = database { db ->
        val dao = db.chatDao()
        dao.insertMissingRuns(listOf(run("r", at = 99)) + (0 until 1200).map { run("r$it", if (it == 0) "r" else "r${it - 1}") })
        assertEquals(1L, dao.getRun("r")?.startedAt)
        assertEquals("r1198", dao.getRun("r1199")?.parentRunId)
        dao.importRunGraph(emptyList(), (0 until 2500).map { message("m$it", "text") })
        assertTrue(dao.getMessage("m2499") != null)
    }

    private suspend fun ChatDatabase.longChat(turns: Int) {
        chatDao().insertMissingRuns((0 until turns).map { run("r$it", if (it == 0) "r" else "r${it - 1}") })
        chatDao().upsertMessages((0 until turns).map { message("m$it", "text").copy(runId = "r$it") })
    }

    /** SQLite stops after 1000 levels, and every turn of a chat is one level below the turn before it. */
    @Test fun `a chat of any length can be deleted`() {
        database { db ->
            db.longChat(3000)
            db.chatDao().deleteConversation("c")
            db.dump().filterKeys { it != "ledger" }.forEach { (table, rows) -> assertEquals(table, emptyList<String>(), rows) }
        }
        database { db ->
            db.longChat(3000)
            db.chatDao().deleteAllConversations()
            db.dump().filterKeys { it != "ledger" }.forEach { (table, rows) -> assertEquals(table, emptyList<String>(), rows) }
        }
        database { db ->
            db.longChat(3000)
            db.chatDao().deleteRun("r0")
            assertEquals(null, db.chatDao().getRun("r2999"))
            assertEquals(emptyList<String>(), db.dump().getValue("messages"))
        }
    }
}
