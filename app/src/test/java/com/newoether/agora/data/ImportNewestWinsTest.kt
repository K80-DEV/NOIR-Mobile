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
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A merge brings everything up to date: of two versions, the one that was changed last stays. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class ImportNewestWinsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val memory = MemoryManager(context)
    private val skills = SkillManager(context)
    private lateinit var database: ChatDatabase
    private lateinit var importer: DataImporter

    @Before fun setUp() {
        runCatching { androidx.work.WorkManager.initialize(context, androidx.work.Configuration.Builder().build()) }
        listOf("imported_chats.json", "imported_library.json").forEach { File(context.noBackupFilesDir, it).delete() }
        memory.listFiles().forEach { memory.deleteFile(it.name) }
        skills.listFiles().forEach { skills.deleteFile(it.name) }
        memory.updateActiveMemory("", "replace")
        context.deleteDatabase(ChatDatabase.DB_NAME)
        database = ChatDatabase.build(context)
        val settings = mockk<ConversationSettingsTransferCoordinator>(relaxed = true)
        coEvery { settings.completeImport(any()) } returns true
        importer = DataImporter(context, database, database.chatDao(), SettingsManager(context), memory, skills, settings)
    }

    @After fun tearDown() = database.close()

    private fun zip(entries: Map<String, String>): Uri {
        val file = File.createTempFile("backup", ".agora", context.cacheDir)
        ZipOutputStream(file.outputStream()).use { zip ->
            (mapOf("manifest.json" to """{"agora_export_version":6,"categories":[],"incremental_baseline":2}""") + entries)
                .forEach { (name, text) -> zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry() }
        }
        return Uri.fromFile(file)
    }

    private suspend fun import(uri: Uri, category: ExportCategory, strategy: ImportStrategy = ImportStrategy.MERGE) =
        importer.import(uri, mapOf(category to strategy)).also { assertEquals(emptyList<String>(), it.errors) }

    private fun memories(texts: Map<String, String>, times: Map<String, Long>? = null, about: Map<String, String> = emptyMap()) = zip(
        texts.mapKeys { "memories/${it.key}" } +
            (if (about.isEmpty()) emptyMap() else mapOf("memories/memory_db/memory_meta.json" to Json.encodeToString(about))) +
            (times?.let { mapOf("memory_times.json" to Json.encodeToString(it.mapKeys { e -> "memories/${e.key}" })) }.orEmpty()),
    )

    @Test fun newestMemorySkillAndActiveMemoryStay() = runBlocking {
        memory.createFile("a", "old here", "old words"); memory.setChangedAt("a", 1_000_000)
        memory.createFile("b", "new here", "new words"); memory.setChangedAt("b", 3_000_000)
        memory.createFile("mine", "only here")
        skills.createFile("s", "old here"); skills.setChangedAt("s", 1_000_000)
        memory.updateActiveMemory("new here", "replace"); memory.setChangedAt(null, 3_000_000)
        val names = listOf("memory_db/a.md", "memory_db/b.md", "memory_db/c.md", "skill_db/s.md", "active_memory.md")
        val backup = memories(names.associateWith { "backup" }, names.associateWith { 2_000_000L },
            mapOf("a.md" to "backup words", "b.md" to "backup words", "c.md" to "backup words"))

        assertEquals(3, import(backup, ExportCategory.MEMORIES).memoriesImported)
        assertEquals(listOf("backup", "new here", "backup", "only here"), listOf("a", "b", "c", "mine").map(memory::readFile))
        assertEquals(listOf("backup words", "new words", "backup words"), listOf("a", "b", "c").map(memory::getDescription))
        assertEquals("backup", skills.readFile("s"))
        assertEquals("new here", memory.getActiveMemory())
        // The time of the change is kept, not the time of the import.
        assertEquals(2_000_000L, memory.changedAt("a"))
        assertEquals("nothing is left to do", 0, import(backup, ExportCategory.MEMORIES).memoriesImported)
    }

    @Test fun olderBackupNeverBringsBackAnOldVersion() = runBlocking {
        val name = "memory_db/a.md"
        import(memories(mapOf(name to "second"), mapOf(name to 2_000_000L)), ExportCategory.MEMORIES)
        import(memories(mapOf(name to "first"), mapOf(name to 1_000_000L)), ExportCategory.MEMORIES)
        assertEquals("second", memory.readFile("a"))
    }

    @Test fun backupWithoutTimesUpdatesOnlyWhatNobodyChangedHere() = runBlocking {
        val names = listOf("memory_db/a.md", "memory_db/b.md", "active_memory.md")
        memory.createFile("unknown", "here")
        import(memories(names.associateWith { "first" }), ExportCategory.MEMORIES)
        memory.editFile("b", "edited here")
        import(memories((names + "memory_db/unknown.md").associateWith { "second" }), ExportCategory.MEMORIES)
        assertEquals(listOf("second", "edited here", "here"), listOf("a", "b", "unknown").map(memory::readFile))
        assertEquals("second", memory.getActiveMemory())
    }

    @Test fun replaceTakesTheBackupEvenIfItIsOlder() = runBlocking {
        memory.createFile("a", "here"); memory.createFile("gone", "here"); memory.updateActiveMemory("here", "replace")
        val name = "memory_db/a.md"
        import(memories(mapOf(name to "backup"), mapOf(name to 1_000_000L), mapOf("a.md" to "words")), ExportCategory.MEMORIES,
            ImportStrategy.REPLACE)
        assertEquals(listOf("a.md"), memory.listFiles().map { it.name })
        assertEquals("backup" to "words", memory.readFile("a") to memory.getDescription("a"))
        assertEquals("" to 1_000_000L, memory.getActiveMemory() to memory.changedAt("a"))
    }

    @Test fun changingOnlyTheDescriptionCountsAsAChange() {
        memory.createFile("a", "text"); memory.setChangedAt("a", 1_000_000)
        memory.setDescription("a", "words")
        skills.createFile("s", "text"); skills.setChangedAt("s", 1_000_000)
        skills.editFile("s", description = "words")
        assertTrue(memory.changedAt("a") > 1_000_000 && skills.changedAt("s") > 1_000_000)
    }

    @Test fun exportWritesTheTimes() = runBlocking {
        memory.createFile("a", "text"); memory.setChangedAt("a", 1_000_000)
        skills.createFile("s", "text"); skills.setChangedAt("s", 2_000_000)
        val file = File.createTempFile("export", ".agora", context.cacheDir)
        DataExporter(context, SettingsManager(context), memory, skills).export(Uri.fromFile(file), setOf(ExportCategory.MEMORIES), false)
        val times = ZipFile(file).use { zip -> zip.getInputStream(zip.getEntry("memory_times.json")).readBytes().decodeToString() }
        assertEquals(mapOf("memories/memory_db/a.md" to 1_000_000L, "memories/skill_db/s.md" to 2_000_000L),
            Json.decodeFromString<Map<String, Long>>(times))
    }

    // --- system prompts ----------------------------------------------------------------------------------------
    private fun prompt(id: String, text: String, title: String = "Title $id") = SystemPromptEntry(id = id, title = title, content = text)
    private var remembered = emptyMap<String, ImportedLibrary.Known>()
    private fun merge(here: List<SystemPromptEntry>, vararg backup: SystemPromptEntry): List<SystemPromptEntry> {
        val plan = planSystemPrompts(backup.toList(), here, false, remembered)
        remembered = remembered + plan.known
        assertEquals("every prompt is found again", backup.size, backup.mapNotNull { plan.result.resolve(it.id) }.size)
        return plan.prompts
    }

    @Test fun promptsFromAgoraGetTheNamesOfNoir() = runBlocking {
        fun text(value: String) = PromptTemplateItem(type = PromptItemType.CUSTOM, value = value)
        fun variable(name: String) = PromptTemplateItem(type = PromptItemType.PREDEFINED, value = name)
        val agora = SystemPromptEntry(
            id = "from-agora", title = "My Agora prompt", content = "",
            systemItems = listOf(text("You run in Agora. "), variable(PredefinedVariables.ACTIVE_MEMORY), text("<agora_compact_control>x</agora_compact_control>")),
            userItems = listOf(text("<agora_user_message sent_date=\""), variable(PredefinedVariables.SENT_DATE), text("\">"),
                variable(PredefinedVariables.PROMPT), text("</agora_user_message>")),
        )
        for (strategy in listOf(ImportStrategy.REPLACE, ImportStrategy.MERGE)) {
            import(zip(mapOf(NativeBackupFormat.SYSTEM_PROMPTS_ENTRY to Json.encodeToString(listOf(agora)))),
                ExportCategory.SYSTEM_PROMPTS, strategy)
            val here = SettingsManager(context).systemPrompts.first().single { it.id == "from-agora" }
            assertEquals("My NOIR prompt", here.title)
            assertEquals(listOf("You run in NOIR. ", "active_memory", "<noir_compact_control>x</noir_compact_control>"), here.systemItems.map { it.value })
            assertEquals(listOf("<noir_user_message sent_date=\"", "sent_date", "\">", "prompt", "</noir_user_message>"), here.userItems.map { it.value })
        }
    }

    @Test fun promptThatChangedOnOneSideIsUpdatedWithoutACopy() {
        val first = merge(emptyList(), prompt("a", "1"), prompt("b", "1"))
        val edited = first.map { if (it.id == "b") it.copy(content = "here") else it }
        val second = merge(edited, prompt("a", "2", "New title"), prompt("b", "1"))
        assertEquals(listOf(prompt("a", "2", "New title"), prompt("b", "here")), second)
        assertEquals(second, merge(second, prompt("a", "2", "New title"), prompt("b", "1")))
    }

    @Test fun promptThatChangedOnBothSidesIsKeptTwiceAndTheCopyIsUpdatedLater() {
        val here = listOf(prompt("a", "here"))
        val both = merge(here, prompt("a", "1"))
        assertEquals(listOf("here", "1"), both.map { it.content })
        assertEquals(listOf("Title a", "Title a (imported)"), both.map { it.title })
        assertEquals("no second copy", both, merge(both, prompt("a", "1")))
        remembered = emptyMap()
        assertEquals("also if nothing is remembered", both, merge(both, prompt("a", "1")))
        val later = merge(both, prompt("a", "2"))
        assertEquals(listOf("here", "2"), later.map { it.content })
        assertEquals(both.map { it.id to it.title }, later.map { it.id to it.title })
    }

    // --- chats -------------------------------------------------------------------------------------------------
    private fun chat(at: Long, title: String, vararg texts: String): Uri {
        val messages = texts.mapIndexed { i, text ->
            """{"id":"m$i","conversationId":"c","parentId":${if (i == 0) "null" else "\"m${i - 1}\""},"text":"$text","images":[],"participant":"USER","timestamp":${i + 1}}"""
        }
        return zip(mapOf(
            NativeBackupFormat.conversationEntry("c") to
                """{"conversations":[{"id":"c","title":"$title","lastUpdated":$at}],"runs":[],"messages":[${messages.joinToString(",")}],"loops":[]}""",
            "conv/index.json" to
                """{"conversations":[{"id":"c","dataChangedAt":$at,"entry":"${NativeBackupFormat.conversationEntry("c")}","mediaEntries":[]}]}""",
            "conv/tasks.json" to """{"tasks":[]}""",
        ))
    }
    private suspend fun shown() = database.chatDao().let { dao ->
        dao.getConversation("c")!!.title to dao.getConversationMessagesFirstPage("c", 50).sortedBy { it.timestamp }.map { it.text }
    }
    private suspend fun rename(title: String, text: String) {
        val dao = database.chatDao()
        dao.upsertMessage(dao.getMessage("m0")!!.copy(text = text))
        dao.upsertConversation(dao.getConversation("c")!!.let { it.copy(title = title, dataChangedAt = it.dataChangedAt + 1000) })
    }

    @Test fun chatThatWentOnInTheBackupIsBroughtUpToDate() = runBlocking {
        import(chat(1_000_000, "Old", "draft"), ExportCategory.CONVERSATIONS)
        // Older than the import, but newer than what was imported.
        import(chat(2_000_000, "New", "final", "more"), ExportCategory.CONVERSATIONS)
        assertEquals("New" to listOf("final", "more"), shown())
        import(chat(1_500_000, "Older", "older", "older"), ExportCategory.CONVERSATIONS)
        assertEquals("an older backup changes nothing", "New" to listOf("final", "more"), shown())
    }

    @Test fun chatThatWasChangedLastHereKeepsItsVersionAndGetsNewMessages() = runBlocking {
        import(chat(1_000_000, "Old", "draft"), ExportCategory.CONVERSATIONS)
        rename("Mine", "my edit")
        import(chat(2_000_000, "Backup", "backup", "more"), ExportCategory.CONVERSATIONS)
        assertEquals("Mine" to listOf("my edit", "more"), shown())
        import(chat(System.currentTimeMillis() + 60_000, "Latest", "latest", "more"), ExportCategory.CONVERSATIONS)
        assertEquals("Latest" to listOf("latest", "more"), shown())
        assertNull(database.chatDao().getMessage("m2"))
    }
}
