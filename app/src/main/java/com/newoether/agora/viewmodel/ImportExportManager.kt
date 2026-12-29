package com.newoether.agora.viewmodel

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import com.newoether.agora.R
import com.newoether.agora.automation.AutomationExecutionGate
import com.newoether.agora.data.ImportSource
import com.newoether.agora.data.cloud.CloudBackup
import com.newoether.agora.data.cloud.ServerBackup
import com.newoether.agora.data.ClaudeChatImporter
import com.newoether.agora.data.BackupPasswordException
import com.newoether.agora.data.DataExporter
import com.newoether.agora.data.DataImporter
import com.newoether.agora.data.GptChatImporter
import com.newoether.agora.data.LocalModelOffer
import com.newoether.agora.data.MemoryManager
import com.newoether.agora.data.SkillManager
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.data.local.ChatDao
import com.newoether.agora.data.local.ChatDatabase
import com.newoether.agora.data.local.ChatEntity
import com.newoether.agora.data.local.MessageEntity
import com.newoether.agora.data.local.RunEntity
import com.newoether.agora.data.local.migration.LegacyMessageRecord
import com.newoether.agora.data.local.migration.LegacyRunBackfillPlanner
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.data.repository.ConversationSettingsTransferCoordinator
import com.newoether.agora.model.MessageStatus
import com.newoether.agora.model.Participant
import com.newoether.agora.data.DataImporter.ImportStrategy
import com.newoether.agora.service.ImportSession
import com.newoether.agora.util.DebugLog
import com.newoether.agora.util.SnackbarEvent
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext

internal data class PlannedImportGraph(
    val runs: List<RunEntity>,
    val messages: List<MessageEntity>,
)

internal fun planImportedLegacyMessages(
    messages: List<ClaudeChatImporter.ImportMessageEntity>,
): PlannedImportGraph {
    val runs = mutableListOf<RunEntity>()
    val assignedMessages = mutableListOf<MessageEntity>()
    for ((conversationId, conversationMessages) in messages.groupBy { it.conversationId }) {
        val plan = LegacyRunBackfillPlanner.plan(
            conversationId,
            conversationMessages.map {
                LegacyMessageRecord(
                    id = it.id,
                    parentId = it.parentId,
                    participant = safeValueOf<Participant>(it.participant) ?: Participant.MODEL,
                    status = safeValueOf<MessageStatus>(it.status) ?: MessageStatus.SUCCESS,
                    timestamp = it.timestamp,
                )
            },
        )
        runs += plan.runs.map {
            RunEntity(
                id = it.id,
                conversationId = it.conversationId,
                parentRunId = it.parentRunId,
                status = it.status,
                activeSlot = null,
                startedAt = it.startedAt,
                lastCheckpointAt = it.endedAt,
                endedAt = it.endedAt,
                endReason = it.endReason,
                legacyAmbiguous = it.legacyAmbiguous,
            )
        }
        val assignments = plan.assignments.associateBy { it.messageId }
        assignedMessages += conversationMessages.map { message ->
            val assignment = assignments.getValue(message.id)
            MessageEntity(
                id = message.id,
                conversationId = message.conversationId,
                parentId = message.parentId,
                text = message.text,
                images = message.images,
                thoughts = message.thoughts,
                thoughtTitle = message.thoughtTitle,
                tokenCount = message.tokenCount,
                status = safeValueOf<MessageStatus>(message.status) ?: MessageStatus.SUCCESS,
                participant = safeValueOf<Participant>(message.participant) ?: Participant.MODEL,
                timestamp = message.timestamp,
                thoughtTimeMs = message.thoughtTimeMs,
                modelName = message.modelName,
                toolCallJson = message.toolCallJson,
                attachmentMeta = message.attachmentMeta,
                runId = assignment.runId,
                runSequence = assignment.runSequence,
                consumedAtPass = assignment.consumedAtPass,
            )
        }
    }
    return PlannedImportGraph(runs, assignedMessages)
}

private inline fun <reified T : Enum<T>> safeValueOf(name: String): T? =
    try { enumValueOf<T>(name) } catch (_: Exception) { null }

/**
 * Orchestrates data export and import (native backup, Claude, and GPT formats):
 * owns the progress / preview / result flows, runs the import/export coroutines,
 * and merges parsed conversations into the DB. Delegates parsing/serialization to
 * the [DataExporter] / [DataImporter] / [ClaudeChatImporter] / [GptChatImporter]
 * engines. Extracted out of [ChatViewModel] (Phase E5); the ViewModel keeps thin
 * delegating wrappers and supplies [onDataChanged] to refresh its own data counts.
 *
 * NOTE: [chatDao] and [settingsManager] are retained here (not replaced by repos) because the
 * importer performs bulk database writes and both import/export own portable settings transfer.
 * Export conversation reads use a dedicated snapshot database and never borrow these foreground
 * Room dependencies.
 * All other managers use repositories uniformly.
 */
class ImportExportManager internal constructor(
    private val app: Application,
    private val conversations: ConversationRepository,
    private val database: ChatDatabase,
    private val chatDao: ChatDao,
    private val settingsManager: SettingsManager,
    private val memoryManager: MemoryManager,
    private val skillManager: SkillManager,
    private val conversationSettingsTransfers: ConversationSettingsTransferCoordinator,
    private val scope: CoroutineScope,
    private val emitSnackbar: suspend (SnackbarEvent) -> Unit,
    private val onDataChanged: suspend () -> Unit,
    private val automationExecutionGate: AutomationExecutionGate,
    private val quiesceAutomation: suspend () -> Unit,
    private val resumeAutomationScheduling: () -> Unit,
    private val localModels: LocalModelRestore,
) {
    /** Imports and exports run here, so that they outlive the screen that started them. */
    internal val session: ImportSession get() = ImportSession.get(app)

    private val _importPreviewLoading = MutableStateFlow(false)
    val importPreviewLoading: StateFlow<Boolean> = _importPreviewLoading.asStateFlow()

    private val _importManifest = MutableStateFlow<DataImporter.ImportManifest?>(null)
    val importManifest: StateFlow<DataImporter.ImportManifest?> = _importManifest.asStateFlow()

    private val _importPreview = MutableStateFlow<DataImporter.ImportPreview?>(null)
    val importPreview: StateFlow<DataImporter.ImportPreview?> = _importPreview.asStateFlow()

    private val _localModelOffers = MutableStateFlow<List<LocalModelOffer>>(emptyList())
    internal val localModelOffers: StateFlow<List<LocalModelOffer>> = _localModelOffers.asStateFlow()

    @Volatile private var modelDownload: Job? = null

    // Claude import state
    private val _claudeImportPreview = MutableStateFlow<ClaudeChatImporter.ImportPreview?>(null)
    val claudeImportPreview: StateFlow<ClaudeChatImporter.ImportPreview?> = _claudeImportPreview.asStateFlow()

    private val _claudeImportResult = MutableStateFlow<ClaudeChatImporter.ImportResult?>(null)
    val claudeImportResult: StateFlow<ClaudeChatImporter.ImportResult?> = _claudeImportResult.asStateFlow()

    // What the preview read, so that the import does not read a large file again.
    @Volatile private var claudeParsed: Pair<Uri, ClaudeChatImporter.ClaudeConversations>? = null
    @Volatile private var gptParsed: Pair<Uri, List<GptChatImporter.GptConversation>>? = null

    internal val others = ImportSource.entries.map {
        KaiImport(app, conversations, settingsManager, memoryManager, scope, session, emitSnackbar, onDataChanged, it)
    }

    // GPT import state
    private val _gptImportPreview = MutableStateFlow<GptChatImporter.ImportPreview?>(null)
    val gptImportPreview: StateFlow<GptChatImporter.ImportPreview?> = _gptImportPreview.asStateFlow()

    private val _gptImportResult = MutableStateFlow<GptChatImporter.ImportResult?>(null)
    val gptImportResult: StateFlow<GptChatImporter.ImportResult?> = _gptImportResult.asStateFlow()

    /** A chosen backup that cannot be opened without its password. */
    data class PasswordRequest(val uri: Uri, val wrong: Boolean)

    private val _passwordRequest = MutableStateFlow<PasswordRequest?>(null)
    val passwordRequest: StateFlow<PasswordRequest?> = _passwordRequest.asStateFlow()

    /** Of the backup whose preview is shown, until it is imported. Only in memory. */
    @Volatile private var importPassword: Pair<Uri, String>? = null

    val backupsEncrypted get() = settingsManager.autoBackupEncrypted

    fun setBackupPassword(password: String?) {
        scope.launch(Dispatchers.IO) {
            if (!settingsManager.saveAutoBackupPassword(password)) {
                emitSnackbar(SnackbarEvent(app.getString(R.string.backup_password_not_saved)))
            }
        }
    }

    internal fun disconnect(cloud: CloudBackup) {
        scope.launch(Dispatchers.IO) {
            if (!cloud.disconnect()) emitSnackbar(SnackbarEvent(app.getString(R.string.cloud_password_stays)))
        }
    }

    /** Null if a password is needed that is not known. The one for automatic backups is tried by itself. */
    private suspend fun openPreview(importer: DataImporter, uri: Uri, password: String?): DataImporter.ImportPreview? {
        if (password == null) {
            try {
                return importer.preview(uri)
            } catch (_: BackupPasswordException) {
                // Next with a password.
            }
        }
        val attempt = password ?: runCatching { settingsManager.autoBackupPassword() }.getOrNull()
        if (attempt != null) {
            try {
                return importer.preview(uri, attempt).also { importPassword = uri to attempt }
            } catch (_: BackupPasswordException) {
                // Asked for below.
            }
        }
        _passwordRequest.value = PasswordRequest(uri, wrong = password != null)
        return null
    }

    fun exportData(uri: Uri, categories: Set<DataExporter.ExportCategory>, includeApiKeys: Boolean, password: String? = null) {
        val keepsAccess = keepAccess(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        val started = session.start(canCancel = true, exporting = true) {
            val job = currentCoroutineContext()
            try {
                val exporter = DataExporter(
                    app,
                    settingsManager,
                    memoryManager,
                    skillManager,
                )
                val result = exporter.export(uri, categories, includeApiKeys, password = password) { progress ->
                    job.ensureActive()
                    session.progress(progress)
                }
                report(
                    SnackbarEvent(
                        if (result.sandboxBusy) {
                            app.getString(R.string.backup_sandbox_busy)
                        } else if (result.missingResourceCount > 0) {
                            app.getString(
                                R.string.export_success_missing_resources,
                                result.missingResourceCount,
                            )
                        } else {
                            app.getString(R.string.export_success)
                        },
                    ),
                )
            } catch (cancelled: CancellationException) {
                deleteUnfinished(uri)
                withContext(NonCancellable) { report(SnackbarEvent(app.getString(R.string.export_cancelled))) }
                throw cancelled
            } catch (e: Exception) {
                deleteUnfinished(uri)
                report(SnackbarEvent(app.getString(R.string.export_failed, e.localizedMessage ?: "")), failure = true)
            } finally {
                if (keepsAccess) runCatching {
                    app.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                }
            }
        }
        if (!started && keepsAccess) runCatching {
            app.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        }
    }

    /** Half a backup looks like a whole one in the folder, but cannot be imported. */
    private fun deleteUnfinished(uri: Uri) {
        runCatching { DocumentsContract.deleteDocument(app.contentResolver, uri) }
            .onFailure { DebugLog.w("ImportExportManager", "The unfinished export could not be deleted", it) }
    }

    fun previewImport(uri: Uri, password: String? = null) {
        _importPreviewLoading.value = true
        clearImportState()
        scope.launch(Dispatchers.IO) {
            try {
                val importer = DataImporter(
                    app,
                    database,
                    chatDao,
                    settingsManager,
                    memoryManager,
                    skillManager,
                    conversationSettingsTransfers,
                )
                // One open answers both questions: is this a backup, and what does it hold.
                val preview = openPreview(importer, uri, password) ?: return@launch
                if (preview.manifest.version == 0) {
                    emitSnackbar(SnackbarEvent(app.getString(R.string.import_invalid_file)))
                    return@launch
                }
                if (!preview.hasImportableData) {
                    emitSnackbar(SnackbarEvent(app.getString(R.string.import_no_data)))
                    return@launch
                }
                _localModelOffers.value = localModels.offers(preview.localModels)
                _importManifest.value = preview.manifest
                _importPreview.value = preview
            } catch (e: Exception) {
                emitSnackbar(SnackbarEvent(app.getString(R.string.import_failed, e.localizedMessage ?: "")))
            } finally {
                _importPreviewLoading.value = false
            }
        }
    }

    fun clearImportState() {
        _importManifest.value = null
        _importPreview.value = null
        _localModelOffers.value = emptyList()
        _passwordRequest.value = null
        importPassword = null
    }

    /** Goes on with the import. A model that is not complete can be continued in the list of models. */
    fun skipModelDownloads() {
        modelDownload?.cancel()
    }

    /** Never fails: chats and settings must arrive also without the models. */
    private suspend fun downloadModels(offers: List<LocalModelOffer>): Pair<List<LocalModelOffer>, List<LocalModelOffer>> {
        val done = mutableListOf<LocalModelOffer>()
        if (offers.isEmpty()) return done to emptyList()
        val failed = AtomicReference(emptyList<LocalModelOffer>())
        supervisorScope {
            val job = launch(start = CoroutineStart.LAZY) {
                try {
                    failed.set(localModels.download(offers, { session.models(it) }, { done += it }))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    DebugLog.e("ImportExportManager", "Could not restore local models", e)
                    failed.set(offers - done.toSet())
                }
            }
            modelDownload = job
            job.join()
        }
        modelDownload = null
        session.models(null)
        return done to failed.get()
    }

    private fun retryModels(offers: List<LocalModelOffer>, select: Boolean) {
        session.start(canCancel = true) {
            val (done, failed) = downloadModels(offers)
            if (select) localModels.select(done)
            reportModels(done, failed, select)
        }
    }

    /** Android would otherwise take the file away when the window closes. True if this has to be undone. */
    private fun keepAccess(uri: Uri, mode: Int = Intent.FLAG_GRANT_READ_URI_PERMISSION): Boolean = runCatching {
        val writing = mode == Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        if (app.contentResolver.persistedUriPermissions.any { it.uri == uri && if (writing) it.isWritePermission else it.isReadPermission }) return false
        app.contentResolver.takePersistableUriPermission(uri, mode)
    }.isSuccess

    /** As a snackbar for a user who is looking, or else as a notification. A [failure] stays until the user closes it. */
    private suspend fun report(event: SnackbarEvent, failure: Boolean = false) {
        if (!session.report(event.message, screenAlive = scope.isActive && !failure)) emitSnackbar(event)
    }

    private suspend fun reportModels(done: List<LocalModelOffer>, failed: List<LocalModelOffer>, select: Boolean) {
        report(
            if (failed.isNotEmpty()) SnackbarEvent(
                app.getString(R.string.import_models_failed, failed.joinToString { it.saved.name }),
                app.getString(R.string.retry),
            ) { retryModels(failed, select) }
            else SnackbarEvent(app.getString(R.string.import_success, done.joinToString { it.saved.name })),
        )
    }

    /** Hard ceiling on import file size; beyond this we refuse rather than risk OOM. */
    private val maxImportBytes = 256L * 1024 * 1024

    /** Opens a readable stream for [uri], or throws with a localized message. */
    private fun openImportStream(uri: Uri): java.io.InputStream =
        app.contentResolver.openInputStream(uri)
            ?: throw java.io.IOException(app.getString(R.string.could_not_read_file))

    /**
     * Returns a localized error if [uri] exceeds [maxImportBytes], else null.
     * The size is read from provider metadata without opening the file.
     */
    private fun importSizeError(uri: Uri): String? {
        val size = app.contentResolver
            .query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)
            ?.use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L } ?: -1L
        return if (size > maxImportBytes) {
            app.getString(R.string.import_file_too_large, size / (1024 * 1024))
        } else null
    }

    fun previewClaudeChat(uri: Uri) {
        scope.launch(Dispatchers.IO) {
            try {
                importSizeError(uri)?.let {
                    emitSnackbar(SnackbarEvent(it)); _claudeImportPreview.value = null; return@launch
                }
                val importer = ClaudeChatImporter()
                val parseResult = importer.extractAndParse { openImportStream(uri) }
                if (parseResult.isSuccess) {
                    val parsed = parseResult.getOrThrow()
                    claudeParsed = uri to parsed
                    _claudeImportPreview.value = importer.preview(parsed)
                } else {
                    emitSnackbar(SnackbarEvent(parseResult.exceptionOrNull()?.localizedMessage ?: app.getString(R.string.parse_error)))
                    _claudeImportPreview.value = null
                }
            } catch (e: OutOfMemoryError) {
                emitSnackbar(SnackbarEvent(app.getString(R.string.import_out_of_memory)))
                _claudeImportPreview.value = null
            } catch (e: Exception) {
                emitSnackbar(SnackbarEvent(e.localizedMessage ?: app.getString(R.string.unknown_error)))
                _claudeImportPreview.value = null
            }
        }
    }

    /** [importing] when the import of the same file comes next. */
    fun clearClaudeImportState(importing: Boolean = false) {
        if (!importing) claudeParsed = null
        _claudeImportPreview.value = null
        _claudeImportResult.value = null
    }

    fun importClaudeChat(uri: Uri, strategy: ImportStrategy, selectedIds: Set<String>) {
        session.start(canCancel = false) {
            try {
                session.progress(0.2f)
                importSizeError(uri)?.let {
                    report(SnackbarEvent(app.getString(R.string.claude_import_error_detail, it)))
                    return@start
                }

                val importer = ClaudeChatImporter()
                val parseResult = claudeParsed?.takeIf { it.first == uri }?.let { Result.success(it.second) }
                    ?: importer.extractAndParse { openImportStream(uri) }
                claudeParsed = null
                if (parseResult.isFailure) {
                    report(SnackbarEvent(app.getString(R.string.claude_import_error_detail, parseResult.exceptionOrNull()?.localizedMessage ?: app.getString(R.string.parse_error))))
                    return@start
                }

                session.progress(0.4f)
                val parsed = parseResult.getOrThrow()
                val preview = importer.preview(parsed)
                val importData = importer.toImportFormat(parsed, selectedIds)

                if (preview.totalMessageCount == 0) {
                    report(SnackbarEvent(app.getString(R.string.claude_import_no_data)))
                    return@start
                }

                session.progress(0.6f)

                // Convert to Room entities
                val chatEntities = importData.conversations.map { ce ->
                    ChatEntity(ce.id, ce.title, ce.lastUpdated, dataChangedAt = 0L, selectedBranchesJson = ce.selectedBranchesJson, systemPromptId = ce.systemPromptId, modelId = ce.modelId)
                }
                if (strategy == ImportStrategy.REPLACE) {
                    val graph = planImportedLegacyMessages(importData.messages)
                    conversations.importExternalConversationGraph(
                        conversations = chatEntities,
                        runs = graph.runs,
                        messages = graph.messages,
                        replace = true,
                    )
                    session.progress(0.8f)
                    _claudeImportResult.value = ClaudeChatImporter.ImportResult(chatEntities.size, graph.messages.size)
                } else {
                    val existingConvIds = conversations.getAllConversationsList().map { it.id }.toSet()
                    val existingMsgIds = conversations.findExistingMessageIds(importData.messages.map { it.id }).toSet()
                    val newCh = chatEntities.filterNot { it.id in existingConvIds }
                    val newMessageDrafts = importData.messages.filterNot { it.id in existingMsgIds }
                    val graph = planImportedLegacyMessages(newMessageDrafts)
                    conversations.importExternalConversationGraph(
                        conversations = newCh,
                        runs = graph.runs,
                        messages = graph.messages,
                        replace = false,
                    )
                    session.progress(0.8f)
                    _claudeImportResult.value = ClaudeChatImporter.ImportResult(newCh.size, graph.messages.size)
                }
                onDataChanged()
                val total = _claudeImportResult.value?.conversationsImported ?: 0
                session.report(app.getString(R.string.import_success, "$total conversations"), scope.isActive, ownScreen = true)
            } catch (e: OutOfMemoryError) {
                report(SnackbarEvent(app.getString(R.string.import_out_of_memory)))
            } catch (e: Exception) {
                report(SnackbarEvent(app.getString(R.string.claude_import_error_detail, e.localizedMessage ?: "")))
            }
        }
    }

    fun previewGptChat(uri: Uri) {
        scope.launch(Dispatchers.IO) {
            try {
                importSizeError(uri)?.let {
                    emitSnackbar(SnackbarEvent(it)); _gptImportPreview.value = null; return@launch
                }
                val importer = GptChatImporter()
                val parseResult = importer.extractAndParse { openImportStream(uri) }
                if (parseResult.isSuccess) {
                    val parsed = parseResult.getOrThrow()
                    gptParsed = uri to parsed
                    _gptImportPreview.value = importer.preview(parsed)
                } else {
                    emitSnackbar(SnackbarEvent(parseResult.exceptionOrNull()?.localizedMessage ?: app.getString(R.string.parse_error)))
                    _gptImportPreview.value = null
                }
            } catch (e: OutOfMemoryError) {
                emitSnackbar(SnackbarEvent(app.getString(R.string.import_out_of_memory)))
                _gptImportPreview.value = null
            } catch (e: Exception) {
                emitSnackbar(SnackbarEvent(e.localizedMessage ?: app.getString(R.string.unknown_error)))
                _gptImportPreview.value = null
            }
        }
    }

    /** [importing] when the import of the same file comes next. */
    fun clearGptImportState(importing: Boolean = false) {
        if (!importing) gptParsed = null
        _gptImportPreview.value = null
        _gptImportResult.value = null
    }

    fun importGptChat(uri: Uri, strategy: ImportStrategy, selectedIds: Set<String>) {
        session.start(canCancel = false) {
            try {
                session.progress(0.2f)
                importSizeError(uri)?.let {
                    report(SnackbarEvent(app.getString(R.string.gpt_import_error_detail, it)))
                    return@start
                }

                val importer = GptChatImporter()
                val parseResult = gptParsed?.takeIf { it.first == uri }?.let { Result.success(it.second) }
                    ?: importer.extractAndParse { openImportStream(uri) }
                gptParsed = null
                if (parseResult.isFailure) {
                    report(SnackbarEvent(app.getString(R.string.gpt_import_error_detail, parseResult.exceptionOrNull()?.localizedMessage ?: app.getString(R.string.parse_error))))
                    return@start
                }

                session.progress(0.4f)
                val parsed = parseResult.getOrThrow()
                val preview = importer.preview(parsed)
                val importData = importer.toImportFormat(parsed, selectedIds)

                if (preview.totalMessageCount == 0) {
                    report(SnackbarEvent(app.getString(R.string.gpt_import_no_data)))
                    return@start
                }

                session.progress(0.6f)

                val chatEntities = importData.conversations.map { ce ->
                    ChatEntity(ce.id, ce.title, ce.lastUpdated, dataChangedAt = 0L, selectedBranchesJson = ce.selectedBranchesJson, systemPromptId = ce.systemPromptId, modelId = ce.modelId)
                }
                val thoughtsCount = importData.messages.count { it.thoughts != null && it.thoughts.isNotBlank() }
                if (strategy == ImportStrategy.REPLACE) {
                    val graph = planImportedLegacyMessages(importData.messages)
                    conversations.importExternalConversationGraph(
                        conversations = chatEntities,
                        runs = graph.runs,
                        messages = graph.messages,
                        replace = true,
                    )
                    session.progress(0.8f)
                    _gptImportResult.value = GptChatImporter.ImportResult(chatEntities.size, graph.messages.size, thoughtsCount)
                } else {
                    val existingConvIds = conversations.getAllConversationsList().map { it.id }.toSet()
                    val existingMsgIds = conversations.findExistingMessageIds(importData.messages.map { it.id }).toSet()
                    val newCh = chatEntities.filterNot { it.id in existingConvIds }
                    val newMessageDrafts = importData.messages.filterNot { it.id in existingMsgIds }
                    val newThoughtsCount = newMessageDrafts.count { it.thoughts != null && it.thoughts.isNotBlank() }
                    val graph = planImportedLegacyMessages(newMessageDrafts)
                    conversations.importExternalConversationGraph(
                        conversations = newCh,
                        runs = graph.runs,
                        messages = graph.messages,
                        replace = false,
                    )
                    session.progress(0.8f)
                    _gptImportResult.value = GptChatImporter.ImportResult(newCh.size, graph.messages.size, newThoughtsCount)
                }
                onDataChanged()
                val total = _gptImportResult.value?.conversationsImported ?: 0
                session.report(app.getString(R.string.import_success, "$total conversations"), scope.isActive, ownScreen = true)
            } catch (e: OutOfMemoryError) {
                report(SnackbarEvent(app.getString(R.string.import_out_of_memory)))
            } catch (e: Exception) {
                report(SnackbarEvent(app.getString(R.string.gpt_import_error_detail, e.localizedMessage ?: "")))
            }
        }
    }

    internal fun importData(
        uri: Uri,
        decisions: Map<DataExporter.ExportCategory, DataImporter.ImportStrategy>,
        models: List<LocalModelOffer> = emptyList(),
    ) {
        val offers = _localModelOffers.value
        val password = importPassword?.takeIf { it.first == uri }?.second
        importPassword = null
        val keepsAccess = keepAccess(uri)
        session.start(canCancel = true) {
            try {
                val importer = DataImporter(
                    app,
                    database,
                    chatDao,
                    settingsManager,
                    memoryManager,
                    skillManager,
                    conversationSettingsTransfers,
                )
                val (downloaded, failed) = downloadModels(models)
                suspend fun performImport() = importer.import(uri, decisions, session::beginWriting, password, session::progress)
                val importsConversationGraph = decisions[DataExporter.ExportCategory.CONVERSATIONS]
                    ?.let { it != DataImporter.ImportStrategy.SKIP } == true
                val result = if (importsConversationGraph) {
                    try {
                        automationExecutionGate.withExclusiveImport(
                            onQuiescing = quiesceAutomation,
                        ) { performImport() }
                    } finally {
                        resumeAutomationScheduling()
                    }
                } else {
                    performImport()
                }
                val select = (decisions[DataExporter.ExportCategory.SETTINGS] ?: ImportStrategy.SKIP) != ImportStrategy.SKIP
                if (select) localModels.select(downloaded + offers.filter { it.state == LocalModelOffer.State.ON_PHONE })
                _importManifest.value = null
                _importPreview.value = null
                onDataChanged()

                val parts = mutableListOf<String>()
                if (result.conversationsImported > 0) parts.add("${result.conversationsImported} conversations")
                if (result.conversationsUnchanged > 0) {
                    parts.add(app.getString(R.string.import_unchanged_chats, result.conversationsUnchanged))
                }
                if (result.tasksImported > 0) parts.add("${result.tasksImported} tasks")
                if (result.loopsImported > 0) parts.add("${result.loopsImported} loops")
                if (result.memoriesImported > 0) parts.add("${result.memoriesImported} memories")
                if (result.systemPromptsImported > 0) parts.add("${result.systemPromptsImported} prompts")
                if (result.settingsImported) parts.add("settings")
                if (result.apiKeysImported) parts.add("API keys")
                if (result.sandboxImported) parts.add("sandbox")
                result.meetingsImported?.let { parts.add("$it meetings") }
                parts += downloaded.map { it.saved.name }

                val summary = if (result.errors.isEmpty()) {
                    app.getString(R.string.import_success, parts.joinToString(", "))
                } else {
                    app.getString(R.string.import_failed,
                        "${result.errors.size} error(s): ${result.errors.first()}")
                }
                val warning = if (result.sandboxRefused == 0) "" else {
                    " " + app.getString(R.string.import_sandbox_changed, result.sandboxRefused)
                }
                report(SnackbarEvent(summary + warning), failure = result.errors.isNotEmpty())
                if (failed.isNotEmpty()) reportModels(downloaded, failed, select)
            } catch (cancelled: CancellationException) {
                // The job is gone, so the message needs one that still runs.
                withContext(NonCancellable) { report(SnackbarEvent(app.getString(R.string.import_cancelled))) }
                throw cancelled
            } catch (e: Exception) {
                report(SnackbarEvent(app.getString(R.string.import_failed, e.localizedMessage ?: "")), failure = true)
            } finally {
                // One from the NOIR server was only fetched for this.
                uri.path?.let { java.io.File(it) }?.takeIf { uri.scheme == "file" && it.parentFile == ServerBackup.folder(app) }?.delete()
                if (keepsAccess) runCatching {
                    app.contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            }
        }
    }
}
