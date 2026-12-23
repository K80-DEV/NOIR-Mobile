package com.newoether.agora.data

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.data.DataExporter.ExportCategory
import com.newoether.agora.data.DataImporter.ImportStrategy
import com.newoether.agora.data.local.ChatDatabase
import com.newoether.agora.data.repository.ConversationSettingsTransferCoordinator
import io.mockk.coEvery
import io.mockk.mockk
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Merging a newer backup of the same phone reads only the chats that changed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ImportOnlyChangesTest {
    private class Chat(val id: String, val at: Long, val texts: List<String>, val image: ByteArray? = null)

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var database: ChatDatabase
    private lateinit var importer: DataImporter
    private val picture = kotlin.random.Random(1).nextBytes(300_000)

    @Before fun setUp() {
        runCatching { androidx.work.WorkManager.initialize(context, androidx.work.Configuration.Builder().build()) }
        File(context.noBackupFilesDir, "imported_chats.json").delete()
        context.deleteDatabase(ChatDatabase.DB_NAME)
        database = ChatDatabase.build(context)
        val settings = mockk<ConversationSettingsTransferCoordinator>(relaxed = true)
        coEvery { settings.completeImport(any()) } returns true
        importer = DataImporter(context, database, database.chatDao(), SettingsManager(context), MemoryManager(context),
            SkillManager(context), settings)
    }

    @After fun tearDown() = database.close()

    /** Like a real backup, media gets another random name every time. */
    private fun backup(vararg chats: Chat, tracked: Boolean = true, partial: Boolean = false): Uri {
        val file = File.createTempFile("backup", ".agora", context.cacheDir)
        ZipOutputStream(file.outputStream()).use { zip ->
            fun add(name: String, bytes: ByteArray) {
                zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
            }
            add("manifest.json", """{"agora_export_version":5,"categories":["conversations"],"incremental_baseline":${if (tracked) 2 else 1}}"""
                .toByteArray())
            val index = chats.map { chat ->
                val media = chat.image?.let { "media/images/${UUID.randomUUID()}.png" }
                if (media != null) add(media, chat.image)
                val messages = chat.texts.mapIndexed { i, text ->
                    val images = if (i == 0 && media != null) "\"$media\"" else ""
                    val parent = if (i == 0) "null" else "\"${chat.id}-m${i - 1}\""
                    """{"id":"${chat.id}-m$i","conversationId":"${chat.id}","parentId":$parent,"text":"$text","images":[$images],"participant":"USER","timestamp":${i + 1}}"""
                }
                add(NativeBackupFormat.conversationEntry(chat.id),
                    """{"conversations":[{"id":"${chat.id}","title":"${chat.id}","lastUpdated":1}],"runs":[],"messages":[${messages.joinToString(",")}],"loops":[]}"""
                        .toByteArray())
                val list = media?.let { "\"$it\"" }.orEmpty()
                """{"id":"${chat.id}","dataChangedAt":${chat.at},"entry":"${NativeBackupFormat.conversationEntry(chat.id)}","mediaEntries":[$list]}"""
            }
            add("conv/index.json", """{"conversations":[${index.joinToString(",")}]}""".toByteArray())
            if (partial) add("conv/changes_only.json", "{}".toByteArray())
            add("conv/tasks.json", """{"tasks":[]}""".toByteArray())
        }
        return Uri.fromFile(file)
    }

    private suspend fun import(uri: Uri, strategy: ImportStrategy = ImportStrategy.MERGE, beforeWrite: () -> Unit = {}) =
        importer.import(uri, mapOf(ExportCategory.CONVERSATIONS to strategy), beforeWrite)
            .also { assertEquals(emptyList<String>(), it.errors) }

    private fun images() = File(context.filesDir, "images").listFiles().orEmpty().filter { it.name.startsWith("img_import_") }.toSet()
    private suspend fun texts(id: String) = database.chatDao().getConversationMessagesFirstPage(id, 50).map { it.text }.toSet()

    @Test fun onlyChangedAndNewChatsAreRead() = runBlocking {
        val old = Chat("old", 5, listOf("a", "b"))
        val photo = Chat("photo", 6, listOf("look"), picture)
        val first = import(backup(old, photo, Chat("task", 7, listOf("one"))))
        assertEquals(3, first.conversationsImported)
        assertEquals(0, first.conversationsUnchanged)
        val before = images()
        val changedAt = database.chatDao().getConversation("task")!!.dataChangedAt
        assertTrue(changedAt > 0)

        val second = import(backup(old, photo, Chat("task", 8, listOf("one", "two")), Chat("new", 9, listOf("n"))))
        assertEquals(2, second.conversationsImported)
        assertEquals(2, second.conversationsUnchanged)
        assertEquals(setOf("one", "two"), texts("task"))
        assertEquals(setOf("n"), texts("new"))
        assertEquals(setOf("a", "b"), texts("old"))
        assertEquals(before, images())
        assertTrue("the next incremental backup must see the change", database.chatDao().getConversation("task")!!.dataChangedAt > changedAt)
    }

    @Test fun chatThatChangedOrDisappearedHereIsReadAgain() = runBlocking {
        val chats = arrayOf(Chat("a", 5, listOf("a")), Chat("b", 6, listOf("b")), Chat("c", 7, listOf("c")))
        import(backup(*chats))
        database.chatDao().touchConversationData("a", System.currentTimeMillis())
        database.chatDao().deleteConversation("b")
        val again = import(backup(*chats))
        assertEquals(2, again.conversationsImported)
        assertEquals(1, again.conversationsUnchanged)
        assertNotNull(database.chatDao().getConversation("b"))
        assertEquals(3, import(backup(*chats)).conversationsUnchanged)
    }

    @Test fun sameTimeButOtherContentIsReadAgain() = runBlocking {
        import(backup(Chat("text", 5, listOf("abc")), Chat("photo", 6, listOf("p"), picture)))
        val other = picture.copyOf().also { it[7] = 99 }
        val again = import(backup(Chat("text", 5, listOf("abd")), Chat("photo", 6, listOf("p"), other)))
        assertEquals(2, again.conversationsImported)
        assertEquals(0, again.conversationsUnchanged)
    }

    @Test fun mediaChatOfABackupWithoutReliableTimesIsReadAgain() = runBlocking {
        val chats = arrayOf(Chat("text", 5, listOf("abc")), Chat("photo", 6, listOf("p"), picture))
        import(backup(*chats, tracked = false))
        val again = import(backup(*chats, tracked = false))
        assertEquals(1, again.conversationsImported)
        assertEquals(1, again.conversationsUnchanged)
    }

    @Test fun replaceReadsEverything() = runBlocking {
        val chats = arrayOf(Chat("a", 5, listOf("a")), Chat("photo", 6, listOf("p"), picture))
        import(backup(*chats))
        val again = import(backup(*chats), ImportStrategy.REPLACE)
        assertEquals(2, again.conversationsImported)
        assertEquals(setOf("a"), texts("a"))
    }

    @Test fun backupOfOnlyTheChangesIsAddedAndNeverReplacesTheOthers() = runBlocking {
        import(backup(Chat("a", 5, listOf("a")), Chat("b", 6, listOf("b"))))
        val changes = backup(Chat("b", 7, listOf("b", "c")), partial = true)
        val refused = importer.import(changes, mapOf(ExportCategory.CONVERSATIONS to ImportStrategy.REPLACE))
        assertEquals(1, refused.errors.size)
        assertEquals(setOf("a"), texts("a"))
        assertEquals(1, import(changes).conversationsImported)
        assertEquals(setOf("a"), texts("a"))
        assertEquals(setOf("b", "c"), texts("b"))
    }

    @Test fun cancellingBeforeWritingLeavesNothingBehind() = runBlocking {
        val before = images()
        try {
            import(backup(Chat("photo", 6, listOf("p"), picture))) { throw CancellationException("cancelled") }
            fail("the import went on")
        } catch (_: CancellationException) {
        }
        assertNull(database.chatDao().getConversation("photo"))
        assertEquals(before, images())
    }

    @Test fun manySmallFilesArriveCompleteAndADamagedOneLeavesNothingBehind() = runBlocking {
        val before = images()
        val chats = Array(60) { n -> Chat("c$n", 5L + n, listOf("t"), ByteArray(2_000 + n) { (it + n).toByte() }) }
        val uri = backup(*chats)
        import(uri)
        val new = images() - before
        assertEquals(chats.map { it.image!!.toList() }.toSet(), new.map { it.readBytes().toList() }.toSet())

        val file = File(uri.path!!)
        val bytes = file.readBytes()
        val damaged = Chat("bad", 1, listOf("t"), picture)
        val other = File(backup(*chats.take(3).map { Chat("x" + it.id, it.at, it.texts, it.image) }.toTypedArray(), damaged).path!!)
        val raw = other.readBytes()
        val name = "media/images/".toByteArray()
        val at = raw.indices.last { i -> i + 40_000 < raw.size && name.indices.all { raw[i + it] == name[it] } }
        raw[at + 30_000] = (raw[at + 30_000] + 1).toByte()
        other.writeBytes(raw)
        val kept = images()
        val result = importer.import(Uri.fromFile(other), mapOf(ExportCategory.CONVERSATIONS to ImportStrategy.MERGE))
        assertEquals(1, result.errors.size)
        assertEquals(kept, images())
        assertNull(database.chatDao().getConversation("xc0"))
        assertTrue(bytes.isNotEmpty())
    }
}
