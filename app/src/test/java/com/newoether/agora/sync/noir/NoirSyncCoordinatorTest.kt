package com.newoether.agora.sync.noir

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.work.WorkManager
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.data.local.ChatDatabase
import com.newoether.agora.data.local.ChatEntity
import com.newoether.agora.data.local.MessageEntity
import com.newoether.agora.data.local.RunEntity
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.data.repository.ConversationSettingsTransferCoordinator
import com.newoether.agora.model.AttachmentItem
import com.newoether.agora.model.AttachmentMeta
import com.newoether.agora.model.Participant
import com.newoether.agora.model.RunEndReason
import com.newoether.agora.model.RunStatus
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class NoirSyncCoordinatorTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var database: ChatDatabase
    private lateinit var sync: NoirSyncCoordinator
    private val server = FakeNoir()

    @Before fun setUp() {
        mockkObject(WorkManager.Companion)
        @Suppress("DEPRECATION")
        every { WorkManager.getInstance() } returns mockk(relaxed = true)
        context.deleteDatabase(ChatDatabase.DB_NAME)
        context.getSharedPreferences("noir_sync_links", Context.MODE_PRIVATE).edit().clear().commit()
        database = ChatDatabase.build(context)
        val settings = mockk<SettingsManager> {
            every { conversationSettings } returns flowOf(emptyMap())
            every { activeEmbeddingModelId } returns flowOf("")
            every { embeddingModels } returns flowOf(emptyList())
        }
        val transfers = mockk<ConversationSettingsTransferCoordinator>(relaxed = true)
        val repository = ConversationRepository(database.chatDao(), database, scheduleMaintenance = {})
        sync = NoirSyncCoordinator(context, repository, settings, mockk(), mockk(), transfers, mockk())
    }

    @After fun tearDown() {
        unmockkObject(WorkManager.Companion)
        database.close()
        context.deleteDatabase(ChatDatabase.DB_NAME)
    }

    @Test fun oneSidedChangesTravelInBothDirections() = runBlocking {
        createChat()
        assertEquals(1, sync.syncLocal(server.api, ACCOUNT, CHAT))
        assertEquals(0, sync.syncLocal(server.api, ACCOUNT, CHAT))
        server.rename("Original", "From NOIR")
        assertEquals(1, sync.syncLocal(server.api, ACCOUNT, CHAT))
        assertEquals("From NOIR", title())
        assertEquals(listOf("Question", "Answer"), database.chatDao().getMessagesForRuns(listOf("run")).map { it.text })
        rename("From phone")
        assertEquals(1, sync.syncLocal(server.api, ACCOUNT, CHAT))
        assertTrue(server.contains("From phone"))
    }

    @Test fun theListKnowsWhichChatsAreSynced() = runBlocking {
        suspend fun status() = sync.status(ACCOUNT).first()[CHAT]
        createChat()
        assertEquals(NoirChatStatus.PHONE_ONLY, status())
        sync.syncLocal(server.api, ACCOUNT, CHAT)
        assertEquals(NoirChatStatus.SYNCED, status())
        rename("From phone")
        assertEquals(NoirChatStatus.WAITING, status())
        sync.syncLocal(server.api, ACCOUNT, CHAT)
        assertEquals(NoirChatStatus.SYNCED, status())
        sync.unlink(ACCOUNT, CHAT)
        assertEquals(NoirChatStatus.PHONE_ONLY, status())
        assertTrue(sync.status("someone else").first().values.all { it == NoirChatStatus.PHONE_ONLY })
    }

    @Test fun conflictKeepsBothCopiesUntilThePhoneVersionIsChosen() = runBlocking {
        makeConflict()
        assertEquals("Phone edit", title())
        assertTrue(server.contains("NOIR edit"))
        assertEquals(1, sync.resolve(server.api, ACCOUNT, CHAT, NoirKeep.PHONE))
        assertTrue(server.contains("Phone edit"))
        assertEquals("Phone edit", title())
        assertEquals(0, sync.syncLocal(server.api, ACCOUNT, CHAT))
    }

    @Test fun conflictCanBeResolvedWithTheNoirVersion() = runBlocking {
        makeConflict()
        assertEquals(1, sync.resolve(server.api, ACCOUNT, CHAT, NoirKeep.NOIR))
        assertEquals("NOIR edit", title())
        assertTrue(server.contains("NOIR edit"))
        assertEquals(0, sync.syncLocal(server.api, ACCOUNT, CHAT))
    }

    @Test fun unlinkingAllowsADeletedPhoneCopyToBeAddedAgain() = runBlocking {
        createChat()
        sync.syncLocal(server.api, ACCOUNT, CHAT)
        database.chatDao().deleteConversation(CHAT)
        expectReview { sync.syncRemote(server.api, ACCOUNT, CHAT) }
        assertNull(database.chatDao().getConversation(CHAT))
        sync.unlink(ACCOUNT, CHAT)
        assertEquals(1, sync.syncRemote(server.api, ACCOUNT, CHAT))
        assertEquals("Original", title())
    }

    @Test fun unlinkingAllowsADeletedServerCopyToBeSentAgain() = runBlocking {
        createChat()
        sync.syncLocal(server.api, ACCOUNT, CHAT)
        server.manifest = null
        expectReview { sync.syncLocal(server.api, ACCOUNT, CHAT) }
        assertNull(server.manifest)
        sync.unlink(ACCOUNT, CHAT)
        assertEquals(1, sync.syncLocal(server.api, ACCOUNT, CHAT))
        assertTrue(server.contains("Original"))
    }

    @Test fun chatsWithoutALinkCanBeMatchedAgain() = runBlocking {
        createChat()
        sync.syncLocal(server.api, ACCOUNT, CHAT)
        sync.unlink(ACCOUNT, CHAT)
        expectReview { sync.syncLocal(server.api, ACCOUNT, CHAT) }
        assertEquals(1, sync.resolve(server.api, ACCOUNT, CHAT, NoirKeep.PHONE))
        assertEquals(0, sync.syncLocal(server.api, ACCOUNT, CHAT))
    }

    @Test fun aLongChatContinuesAfterAnInterruptionAndThenSendsOnlyNewPieces() = runBlocking {
        createChat()
        val dao = database.chatDao()
        repeat(3000) { index -> addMessage("%05d".format(index), "Message $index " + "text ".repeat(300)) }
        server.failAfter = 5
        try {
            sync.syncLocal(server.api, ACCOUNT, CHAT)
            fail("The connection should have failed")
        } catch (expected: java.io.IOException) {
            assertNull(server.manifest)
        }
        server.failAfter = Int.MAX_VALUE
        assertEquals(1, sync.syncLocal(server.api, ACCOUNT, CHAT))
        val full = server.pieces.size
        assertEquals("Pieces sent before the interruption are not sent again", full, server.stored)
        assertTrue("The chat travels in many pieces", full > 20)

        addMessage("99999", "One more message")
        rename("Original")
        server.stored = 0
        assertEquals(1, sync.syncLocal(server.api, ACCOUNT, CHAT))
        assertTrue("Sent ${server.stored} of $full pieces", server.stored <= 5)

        dao.deleteConversation(CHAT)
        sync.unlink(ACCOUNT, CHAT)
        assertEquals(1, sync.syncRemote(server.api, ACCOUNT, CHAT))
        assertEquals(3003, dao.getMessagesForRuns(listOf("run")).size)
    }

    @Test fun aDraftDoesNotCauseASyncAndSurvivesAnUpdateFromNoir() = runBlocking {
        createChat()
        sync.syncLocal(server.api, ACCOUNT, CHAT)
        val dao = database.chatDao()
        dao.updateDraft(CHAT, "Unsent words", null, System.currentTimeMillis())
        assertEquals(0, sync.syncLocal(server.api, ACCOUNT, CHAT))
        server.rename("Original", "From NOIR")
        assertEquals(1, sync.syncLocal(server.api, ACCOUNT, CHAT))
        assertEquals("From NOIR", title())
        assertEquals("Unsent words", dao.getConversation(CHAT)?.draftText)
        assertEquals(0, sync.syncLocal(server.api, ACCOUNT, CHAT))
    }

    @Test fun attachedFilesOfAnyTypeTravelInBothDirections() = runBlocking {
        val bytes = ByteArray(1_500_000) { (it * 31 + it / 977).toByte() }
        createChat()
        attach(File(context.filesDir, "att_report.pdf").apply { writeBytes(bytes) })
        assertEquals(1, sync.syncLocal(server.api, ACCOUNT, CHAT))
        assertTrue(checkNotNull(server.manifest).members.any { it.name.startsWith("media/files/") })

        database.chatDao().deleteConversation(CHAT)
        sync.unlink(ACCOUNT, CHAT)
        assertEquals(1, sync.syncRemote(server.api, ACCOUNT, CHAT))
        val item = attachment()
        assertEquals("report.pdf", item.fileName)
        assertFalse(item.unavailable)
        assertNull(item.archiveEntry)
        assertArrayEquals(bytes, File(checkNotNull(item.originalUri).removePrefix("file://")).readBytes())

        rename("Changed on the phone")
        assertEquals(1, sync.syncLocal(server.api, ACCOUNT, CHAT))
        assertTrue(server.contains("Changed on the phone"))
        server.rename("Changed on the phone", "From NOIR")
        assertEquals(1, sync.syncLocal(server.api, ACCOUNT, CHAT))
        assertEquals("From NOIR", title())
    }

    @Test fun aMissingFileStopsTheUploadAndIsRepairedFromNoir() = runBlocking {
        createChat()
        attach(File(context.filesDir, "att_report.pdf").apply { writeBytes(byteArrayOf(1, 0, 2)) })
        sync.syncLocal(server.api, ACCOUNT, CHAT)
        val kept = server.manifest
        attach(null)
        rename("Changed on the phone")
        try {
            sync.syncLocal(server.api, ACCOUNT, CHAT)
            fail("An incomplete chat must not replace the complete one")
        } catch (expected: IllegalStateException) {
            assertEquals(kept, server.manifest)
        }
        assertEquals(1, sync.resolve(server.api, ACCOUNT, CHAT, NoirKeep.NOIR))
        assertFalse(attachment().unavailable)
        rename("Changed again")
        assertEquals(1, sync.syncLocal(server.api, ACCOUNT, CHAT))
    }

    @Test fun aFullSyncStopsOnlyWhenTheConnectionIsReallyGone() = runBlocking {
        createChat()
        val chats = listOf("a", "b", "c", "d")
        chats.forEach { database.chatDao().upsertConversation(ChatEntity(it, it, lastUpdated = 1L, dataChangedAt = 1L)) }
        var asked = 0
        var status: Int? = null
        coEvery { server.api.archiveState(match { it in chats }) } answers {
            asked++
            throw status?.let { NoirHttpException(it, "no") } ?: java.io.IOException("broken")
        }
        // One chat breaks off, and the server is there: the others go on, and the broken ones are named.
        try {
            sync.syncAll(server.api, ACCOUNT, chats + CHAT, withLibrary = false)
            fail("Four chats did not sync")
        } catch (_: NoirReviewException) {
            assertEquals(4, asked)
            assertTrue(server.manifest != null)
        }
        // The connection is gone after the list was read. Nobody waits for every other chat.
        asked = 0
        var lists = 0
        coEvery { server.api.list(any()) } answers {
            if (++lists > 1) throw java.io.IOException("offline")
            NoirPage(ACCOUNT, emptyList())
        }
        val gone = runCatching { sync.syncAll(server.api, ACCOUNT, chats, withLibrary = false) }.exceptionOrNull()
        assertEquals("offline", gone?.message)
        assertEquals(1, asked)
        // The session ended in the middle.
        asked = 0
        lists = 0
        status = 401
        val ended = runCatching { sync.syncAll(server.api, ACCOUNT, chats, withLibrary = false) }.exceptionOrNull()
        assertEquals(401, (ended as? NoirHttpException)?.status)
        assertEquals(1, asked)
    }

    /** Attaches [file] to the question, or marks its file as missing like version 2 did. */
    private suspend fun attach(file: File?) {
        val item = AttachmentItem(originalUri = file?.let { "file://" + it.path }, type = "file", fileName = "report.pdf",
            mimeType = "application/pdf", unavailable = file == null)
        val question = database.chatDao().getMessagesForRuns(listOf("run")).first { it.id == "question" }
        database.chatDao().upsertMessage(question.copy(attachmentMeta = Json.encodeToString(AttachmentMeta(listOf(item)))))
    }

    private suspend fun attachment() = Json.decodeFromString<AttachmentMeta>(checkNotNull(
        database.chatDao().getMessagesForRuns(listOf("run")).first { it.id == "question" }.attachmentMeta)).items.single()

    private suspend fun addMessage(id: String, text: String) = database.chatDao().upsertMessage(
        MessageEntity(id = id, conversationId = CHAT, parentId = "answer", text = text, participant = Participant.MODEL,
            timestamp = 3L, runId = "run", runSequence = 2L + id.toLong()),
    )

    private suspend fun makeConflict() {
        createChat()
        sync.syncLocal(server.api, ACCOUNT, CHAT)
        rename("Phone edit")
        server.rename("Original", "NOIR edit")
        expectReview { sync.syncLocal(server.api, ACCOUNT, CHAT) }
    }

    private suspend fun expectReview(block: suspend () -> Unit) {
        try {
            block()
        } catch (review: NoirReviewException) {
            assertEquals(setOf(CHAT), review.chats)
            return
        }
        fail("Sync should have stopped for review")
    }

    private suspend fun createChat() {
        val dao = database.chatDao()
        dao.upsertConversation(ChatEntity(CHAT, "Original", lastUpdated = 1L, dataChangedAt = 1L))
        dao.insertRun(RunEntity(id = "run", conversationId = CHAT, parentRunId = null, status = RunStatus.COMPLETED,
            activeSlot = null, currentPass = 0, startedAt = 1L, lastCheckpointAt = 2L, endedAt = 2L,
            endReason = RunEndReason.MODEL_COMPLETED))
        dao.upsertMessage(MessageEntity(id = "question", conversationId = CHAT, text = "Question",
            participant = Participant.USER, timestamp = 1L, runId = "run", runSequence = 0L, consumedAtPass = 0))
        dao.upsertMessage(MessageEntity(id = "answer", conversationId = CHAT, parentId = "question", text = "Answer",
            participant = Participant.MODEL, timestamp = 2L, runId = "run", runSequence = 1L))
    }

    private suspend fun title() = database.chatDao().getConversation(CHAT)?.title

    private suspend fun rename(title: String) {
        val chat = checkNotNull(database.chatDao().getConversation(CHAT))
        database.chatDao().upsertConversation(chat.copy(title = title, dataChangedAt = chat.dataChangedAt + 1))
    }

    /** Holds one chat as pieces and follows the server's rules for revisions and conflicts. */
    private class FakeNoir {
        var manifest: NoirManifest? = null
        val pieces = mutableMapOf<String, ByteArray>()
        var stored = 0
        var failAfter = Int.MAX_VALUE
        private var revision = 0
        private var operation: String? = null

        val api = mockk<NoirSyncApi> {
            coEvery { archiveState(CHAT) } answers {
                manifest?.let { NoirArchiveRevision("r$revision", operation) }
            }
            coEvery { list(any()) } answers {
                NoirPage(ACCOUNT, listOfNotNull(manifest?.let { NoirConversation(CHAT, "", "r$revision") }))
            }
            coEvery { missingPieces(any()) } answers { firstArg<Collection<String>>().filterNot { it in pieces }.toSet() }
            coEvery { storePieces(any()) } answers {
                val input = java.io.DataInputStream(firstArg<ByteArray>().inputStream())
                while (input.available() > 0) {
                    if (stored >= failAfter) throw java.io.IOException("connection lost")
                    val packed = ByteArray(input.readInt()).also(input::readFully)
                    put(java.util.zip.InflaterInputStream(packed.inputStream()).readBytes())
                    stored++
                }
            }
            coEvery { fetchPieces(any()) } answers {
                val output = ByteArrayOutputStream()
                firstArg<List<String>>().forEach { NoirPieces.writeFrame(output, pieces.getValue(it)) }
                output.toByteArray()
            }
            coEvery { manifest(CHAT, any()) } answers { "r$revision" to checkNotNull(manifest) }
            coEvery { commit(CHAT, any(), any(), any()) } answers {
                val base = secondArg<String?>()
                if (base != manifest?.let { "r$revision" }) throw NoirHttpException(412, "conflict")
                manifest = arg(3)
                operation = thirdArg()
                NoirArchiveRevision("r${++revision}")
            }
        }

        private fun put(bytes: ByteArray) = NoirPieces.hash(bytes).also { pieces[it] = bytes }

        private fun read(member: NoirMember) =
            member.list().fold(ByteArray(0)) { all, piece -> all + pieces.getValue(piece.hash) }.decodeToString()

        fun contains(text: String) = checkNotNull(manifest).members.any { text in read(it) }

        fun rename(from: String, to: String) {
            manifest = NoirManifest(checkNotNull(manifest).members.map { member ->
                val bytes = read(member).replace(from, to).encodeToByteArray()
                NoirMember(member.name, bytes.toList().chunked(NoirPieces.PIECE).map {
                    val part = it.toByteArray()
                    listOf(JsonPrimitive(put(part)), JsonPrimitive(part.size))
                })
            })
            operation = null
            revision++
        }
    }

    private companion object {
        const val ACCOUNT = "account"
        const val CHAT = "chat"
    }
}
