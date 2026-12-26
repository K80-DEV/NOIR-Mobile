package com.newoether.agora.viewmodel

import android.app.Application
import android.net.Uri
import android.provider.OpenableColumns
import com.newoether.agora.R
import com.newoether.agora.data.ImportSource
import com.newoether.agora.data.KaiChatImporter
import com.newoether.agora.data.MemoryManager
import com.newoether.agora.data.PromptItemType
import com.newoether.agora.data.PromptTemplateItem
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.data.SystemPromptEntry
import com.newoether.agora.data.local.ChatEntity
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.service.ImportSession
import com.newoether.agora.util.SnackbarEvent
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Imports the export of Kai 9000 or of another [ImportSource]. It only ever adds: nothing that is already here is deleted or overwritten. */
internal class KaiImport(
    private val app: Application,
    private val conversations: ConversationRepository,
    private val settings: SettingsManager,
    private val memories: MemoryManager,
    private val scope: CoroutineScope,
    private val session: ImportSession,
    private val emitSnackbar: suspend (SnackbarEvent) -> Unit,
    private val onDataChanged: suspend () -> Unit,
    val source: ImportSource = ImportSource.KAI,
) {
    private val _preview = MutableStateFlow<KaiChatImporter.KaiExport?>(null)
    val preview: StateFlow<KaiChatImporter.KaiExport?> = _preview.asStateFlow()

    fun close() { _preview.value = null }

    fun open(uri: Uri) {
        scope.launch(Dispatchers.IO) {
            val problem = try {
                val size = app.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
                    ?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null } ?: 0L
                if (size > MAX_BYTES) app.getString(R.string.import_file_too_large, size / (1024 * 1024))
                else {
                    val input = app.contentResolver.openInputStream(uri)
                    _preview.value = input?.buffered()?.use(source.parse)
                    if (input == null) app.getString(R.string.could_not_read_file)
                    else if (_preview.value == null) app.getString(source.invalid) else null
                }
            } catch (e: OutOfMemoryError) {
                app.getString(R.string.import_out_of_memory)
            } catch (e: Exception) {
                app.getString(R.string.could_not_read_file)
            }
            problem?.let { emitSnackbar(SnackbarEvent(it)) }
        }
    }

    fun start(chats: List<KaiChatImporter.KaiConversation>, facts: List<KaiChatImporter.KaiMemory>, soul: String) {
        session.start(canCancel = false) {
            val text = try {
                import(chats, facts, soul).also { onDataChanged() }
            } catch (e: OutOfMemoryError) {
                app.getString(R.string.import_out_of_memory)
            } catch (e: Exception) {
                app.getString(R.string.import_failed, e.localizedMessage ?: "")
            }
            if (!session.report(text, scope.isActive)) emitSnackbar(SnackbarEvent(text))
        }
    }

    internal suspend fun import(
        chats: List<KaiChatImporter.KaiConversation>,
        facts: List<KaiChatImporter.KaiMemory>,
        soul: String,
    ): String {
        val known = conversations.getAllConversationsList().mapTo(mutableSetOf()) { it.id }
        val here = conversations.findExistingMessageIds(chats.flatMap { chat -> chat.messages.map { it.id } }).toSet()
        val tails = chats.filter { it.id in known }.mapNotNull { chat ->
            conversations.getLastMessageForConversation(chat.id)?.let { chat.id to KaiChatImporter.Tail(it.id, it.timestamp) }
        }.toMap()
        session.progress(0.2f)
        val written = mutableListOf<File>()
        val added: Int
        val changed: Int
        try {
            val data = KaiChatImporter().toImportFormat(chats, app.filesDir, here, tails, written)
            session.progress(0.5f)
            val graph = planImportedLegacyMessages(data.messages.filterNot { it.id in here })
            added = graph.messages.size
            changed = graph.messages.distinctBy { it.conversationId }.size
            conversations.importExternalConversationGraph(
                conversations = data.conversations.filterNot { it.id in known }
                    .map { ChatEntity(it.id, it.title, it.lastUpdated, dataChangedAt = 0L) },
                runs = graph.runs,
                messages = graph.messages,
                replace = false,
            )
        } catch (e: Throwable) {
            written.forEach(File::delete)
            throw e
        }
        session.progress(0.9f)
        val memoryFile = facts.takeIf { it.isNotEmpty() }?.let { addMemories(KaiChatImporter.memoryText(it, source.label)) }
        val promptAdded = soul.isNotBlank() && addPrompt(soul)
        return listOfNotNull(
            if (added > 0) app.getString(source.done, changed, added) else null,
            memoryFile?.let { app.getString(R.string.kai_import_memory_done, it) },
            if (promptAdded) app.getString(R.string.kai_import_prompt_done) else null,
        ).ifEmpty { listOf(app.getString(R.string.kai_import_nothing)) }.joinToString(" ")
    }

    /** The new file, or null when one with this text is already here. */
    private fun addMemories(text: String): String? {
        val names = memories.listFiles().map { it.name }
        val base = source.memoryFile.removeSuffix(".md")
        if (names.any { it.startsWith(base) && memories.readFile(it) == text }) return null
        val name = generateSequence(1) { it + 1 }.map { if (it == 1) "$base.md" else "$base-$it.md" }
            .first { name -> names.none { it.equals(name, ignoreCase = true) } }
        memories.createFile(name, text, "Memories from ${source.label}")
        return name
    }

    private suspend fun addPrompt(soul: String): Boolean {
        val id = UUID.nameUUIDFromBytes("kai:$soul".toByteArray()).toString()
        val prompts = settings.systemPrompts.first()
        if (prompts.any { it.id == id }) return false
        settings.saveSystemPrompts(prompts + SystemPromptEntry(
            id = id, title = "Kai", systemItems = listOf(PromptTemplateItem(type = PromptItemType.CUSTOM, value = soul)),
        ))
        return true
    }

    private companion object {
        const val MAX_BYTES = 256L * 1024 * 1024
    }
}
