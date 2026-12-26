package com.newoether.agora.data

import android.content.Context
import android.net.Uri
import com.newoether.agora.automation.LoopPolicy
import com.newoether.agora.data.local.ChatDao
import com.newoether.agora.data.local.ChatDatabase
import com.newoether.agora.data.local.ChatEntity
import com.newoether.agora.data.local.LoopEntity
import com.newoether.agora.data.local.deleteSemanticModel
import com.newoether.agora.data.local.invalidateSemanticModel
import com.newoether.agora.data.local.semanticModelSnapshot
import com.newoether.agora.data.local.TaskEntity
import com.newoether.agora.data.repository.ConversationSettingsTransferCoordinator
import com.newoether.agora.sandbox.SandboxBackup
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * Imported automations are content, not permission to spend tokens in the background. Preserve a
 * valid cron for the user to review, but always restore the task disabled with no armed epoch.
 */
internal fun sanitizeImportedTask(task: TaskEntity): TaskEntity {
    val cron = task.cronExpr.trim()
    return task.copy(
        name = task.name.trim(),
        prompt = task.prompt.trim(),
        cronExpr = cron,
        nextRunAt = 0L,
        enabled = false,
    )
}

/**
 * Converts legacy unbounded loops to the bounded default. Invalid cadence/cycle state is kept
 * visible for diagnostics where useful, but is always made inactive so it cannot be scheduled.
 */
internal fun sanitizeImportedLoop(loop: LoopEntity): LoopEntity {
    val importedMaxCycles = loop.maxCycles
    val maxCycles = importedMaxCycles
        ?.takeIf { it in LoopPolicy.MIN_MAX_CYCLES..LoopPolicy.MAX_MAX_CYCLES }
        ?: LoopPolicy.DEFAULT_MAX_CYCLES
    return loop.copy(
        prompt = LoopPolicy.normalizePrompt(loop.prompt),
        cycleCount = loop.cycleCount.coerceAtLeast(0),
        maxCycles = maxCycles,
        // Importing a backup never authorizes an automatic model call. Keep the state for review,
        // but require an explicit restart on this device.
        active = false,
        nextFireAt = 0L,
    )
}

/** Prevents a missing Task row from making an imported execution permanently unreachable. */
internal fun sanitizeImportedConversation(
    conversation: ChatEntity,
    availableTaskIds: Set<String>,
): ChatEntity {
    val withoutDeviceReadState = conversation.copy(hasUnreadGeneration = false)
    return if (
        withoutDeviceReadState.taskId != null &&
        withoutDeviceReadState.taskId !in availableTaskIds
    ) {
        withoutDeviceReadState.copy(taskId = null, origin = "user", graduated = true)
    } else {
        withoutDeviceReadState
    }
}

internal fun embeddingModelSemanticsChanged(
    before: EmbeddingModelConfig,
    after: EmbeddingModelConfig,
): Boolean = before.type != after.type || when (after.type) {
    EmbeddingModelType.REMOTE ->
        before.remoteModelName != after.remoteModelName ||
            before.remoteBaseUrl != after.remoteBaseUrl
    EmbeddingModelType.LOCAL -> before.localFilePath != after.localFilePath
}

private suspend fun retireLibraryGrants(context: Context, categories: IntRange) {
    val app = context.applicationContext as? com.newoether.agora.AgoraApplication ?: return
    val service = app.requireContainer().peerSync
    val pair = service.pairId ?: return
    for (kind in categories) service.libraries.invalidate(pair, kind)
}

class DataImporter(
    private val context: Context,
    private val database: ChatDatabase,
    private val chatDao: ChatDao,
    private val settingsManager: SettingsManager,
    private val memoryManager: MemoryManager,
    private val skillManager: SkillManager,
    private val conversationSettingsTransfers: ConversationSettingsTransferCoordinator,
) {
    enum class ImportStrategy { MERGE, REPLACE, SKIP }

    companion object {
        private const val MAX_CUSTOM_FONT_BYTES = 64L * 1024L * 1024L

        // Progress weights relative to one unit per lightweight category.
        private const val CONVERSATION_STAGE_UNITS = 3f
        private const val CONVERSATION_WRITE_UNITS = 6f
        private const val SANDBOX_STAGE_UNITS = 5f
        // Fraction of staging reached once conversation media has been restored.
        private const val STAGE_MEDIA_RESTORED = 0.7f
    }

    private val importJson = Json { ignoreUnknownKeys = true }
    private val conversationMediaRestorer = NativeConversationMediaRestorer(context, importJson)
    private val conversationGraphImporter = NativeConversationGraphImporter(
        database = database,
        chatDao = chatDao,
        importJson = importJson,
        mediaRestorer = conversationMediaRestorer,
        databaseCacheKib = { ImportDatabaseCache.kibFor(context) },
    )

    private suspend fun reconcileImportedEmbeddingModels(
        previousModels: List<EmbeddingModelConfig>,
    ) {
        val previousById = previousModels.associateBy(EmbeddingModelConfig::id)
        val importedModelIds = settingsManager.embeddingModels.first().map(EmbeddingModelConfig::id)
        val affectedModelIds = buildSet {
            addAll(previousById.keys)
            addAll(importedModelIds)
        }
        val updatedAt = System.currentTimeMillis()
        var invalidated = false
        affectedModelIds.forEach { modelId ->
            EmbeddingCacheLocks.forModel(modelId).withLock {
                val current = settingsManager.embeddingModels.first()
                    .firstOrNull { it.id == modelId }
                val previous = previousById[modelId]
                when {
                    current == null -> {
                        database.deleteSemanticModel(modelId)
                        invalidated = true
                    }
                    previous == null || embeddingModelSemanticsChanged(previous, current) -> {
                        database.invalidateSemanticModel(modelId, updatedAt)
                        invalidated = true
                    }
                }
            }
        }
        if (invalidated) com.newoether.agora.service.MaintenanceDebtWorker.schedule()
    }

    @Serializable
    data class ImportManifest(
        @SerialName("agora_export_version") val version: Int = 1,
        @SerialName("app_version") val appVersion: String = "",
        @SerialName("exported_at") val exportedAt: String = "",
        val categories: List<String> = emptyList(),
        @SerialName("has_api_keys") val hasApiKeys: Boolean = false,
        @SerialName("incremental_baseline") val incrementalBaseline: Int = 0,
    )

    data class ImportPreview(
        val manifest: ImportManifest,
        val conversationCount: Int = 0,
        val taskCount: Int = 0,
        val memoryCount: Int = 0,
        val systemPromptCount: Int = 0,
        val settingsPresent: Boolean = false,
        val apiKeysPresent: Boolean = false,
        val localModels: List<BackupLocalModel> = emptyList(),
        /** Size of the sandbox once it is unpacked, or null without one. */
        val sandboxBytes: Long? = null,
        val meetingCount: Int = 0,
    ) {
        val hasConversationGraph: Boolean
            get() = conversationCount > 0 || taskCount > 0
        val hasImportableData: Boolean
            get() = hasConversationGraph || memoryCount > 0 || systemPromptCount > 0 ||
                settingsPresent || apiKeysPresent || localModels.isNotEmpty() || sandboxBytes != null || meetingCount > 0
        val isSupportedVersion: Boolean
            get() = NativeBackupFormat.isSupported(manifest.version)
    }

    data class ImportResult(
        val conversationsImported: Int = 0,
        /** Left out because they are already here and did not change since the last import. */
        val conversationsUnchanged: Int = 0,
        val tasksImported: Int = 0,
        val loopsImported: Int = 0,
        val memoriesImported: Int = 0,
        val systemPromptsImported: Int = 0,
        val settingsImported: Boolean = false,
        val apiKeysImported: Boolean = false,
        val sandboxImported: Boolean = false,
        /** Files of the sandbox that were left out because they pointed outside of it. */
        val sandboxRefused: Int = 0,
        val meetingsImported: Int? = null,
        val errors: List<String> = emptyList()
    )

    /**
     * Reads what the import dialog shows without decompressing conversation content. A v5 archive
     * answers from its conversation index and task list; an older archive has only one
     * conversations.json, which is streamed once to count it. A missing or unreadable manifest
     * yields version 0.
     */
    suspend fun preview(uri: Uri, password: String? = null): ImportPreview {
        return withContext(Dispatchers.IO) {
            NativeBackupArchive.open(context, uri, password)?.use { preview(it) }
                ?: ImportPreview(ImportManifest(version = 0))
        }
    }
    internal fun preview(archive: NativeBackupArchive): ImportPreview {
        val empty = ImportPreview(ImportManifest(version = 0))
        val manifestJson = archive[NativeBackupFormat.MANIFEST_ENTRY]
            ?.decodeToString() ?: return empty
        val manifest = try {
            importJson.decodeFromString<ImportManifest>(manifestJson)
        } catch (_: Exception) {
            return empty
        }

        var conversationCount = 0
        var taskCount = 0
        var systemPromptCount = 0
        val memoryCount = archive.names().count { it.startsWith("memories/") }
        val settingsPresent = archive.has(NativeBackupFormat.SETTINGS_ENTRY)
        val apiKeysPresent = archive.has(NativeBackupFormat.SECRETS_ENTRY)

        try {
            if (manifest.version >= 5) {
                conversationCount = archive[NativeBackupFormat.CONVERSATION_INDEX_ENTRY]
                    ?.decodeToString()
                    ?.let { importJson.decodeFromString<NativeConversationIndex>(it) }
                    ?.conversations?.size ?: 0
                taskCount = archive.stream(NativeBackupFormat.TASKS_ENTRY)?.use {
                    conversationGraphImporter.countConversationGraph(it).tasks
                } ?: 0
            } else if (archive.has(NativeBackupFormat.CONVERSATIONS_ENTRY)) {
                val counts = archive.stream(NativeBackupFormat.CONVERSATIONS_ENTRY)!!.use {
                    conversationGraphImporter.countConversationGraph(it)
                }
                conversationCount = counts.conversations
                taskCount = counts.tasks
            }
        } catch (e: Exception) { DebugLog.e("DataImporter", "Failed to count conversation graph", e) }

        archive[NativeBackupFormat.SYSTEM_PROMPTS_ENTRY]?.let { json ->
            try {
                val data = importJson.decodeFromString<List<SystemPromptEntry>>(json.decodeToString())
                systemPromptCount = data.size
            } catch (e: Exception) { DebugLog.e("DataImporter", "Failed to parse system_prompts.json", e) }
        }

        return ImportPreview(
            manifest = manifest,
            conversationCount = conversationCount,
            taskCount = taskCount,
            memoryCount = memoryCount,
            systemPromptCount = systemPromptCount,
            settingsPresent = settingsPresent,
            apiKeysPresent = apiKeysPresent,
            localModels = readLocalModels(archive),
            sandboxBytes = SandboxBackup.index(archive)?.trees?.sumOf { it.bytes },
            meetingCount = MeetingsBackup.index(archive)?.meetings?.size ?: 0,
        )
    }

    /** Conversation inputs copied and verified ahead of the first write. */
    private class StagedConversationGraph(
        val graphSource: NativeConversationGraphSource,
        val media: NativeConversationMediaRestorer.RestoredMedia,
        val headers: NativeConversationGraphImporter.ConversationGraphHeaders,
    ) : java.io.Closeable {
        fun discardMedia() {
            media.createdFiles.forEach { runCatching { it.delete() } }
        }
        fun discard() {
            discardMedia()
            close()
        }
        override fun close() = graphSource.close()
    }
    /**
     * Copies conversation media with CRC checks, builds the graph source (v5 items are verified as
     * they are spooled) and reads the headers, which streams the whole graph and so verifies a
     * legacy conversations.json. Anything copied is deleted again if a step fails.
     */
    private suspend fun stageConversationGraph(
        archive: NativeBackupArchive,
        version: Int,
        strategy: ImportStrategy,
        prompts: PromptImportResult,
        unchanged: ImportedChats.Unchanged = ImportedChats.Unchanged(),
        onProgress: (Float) -> Unit = {},
    ): StagedConversationGraph {
        conversationSettingsTransfers.completePendingImport()
        var media: NativeConversationMediaRestorer.RestoredMedia? = null
        var graphSource: NativeConversationGraphSource? = null
        try {
            // Media is copied while the chats are unpacked. Both stop when one fails or the user cancels.
            val steps = StageProgress(archive, unchanged) { onProgress(STAGE_MEDIA_RESTORED * it) }
            coroutineScope {
                val stage = coroutineContext.job
                archive.checkpoint = { stage.ensureActive() }
                launch {
                    media = conversationMediaRestorer.restoreConversationMedia(archive, unchanged.media, steps::media)
                }
                launch {
                    graphSource = NativeConversationGraphSource.open(archive, version, context.cacheDir, unchanged.chats, steps::chat)
                }
            }
            val import = currentCoroutineContext().job
            archive.checkpoint = { import.ensureActive() }
            val restored = checkNotNull(media)
            val source = checkNotNull(graphSource)
            onProgress(STAGE_MEDIA_RESTORED)
            val headers = source.open(NativeConversationGraphSource.Part.HEADERS).use { stream ->
                // The parser closes what it reads, so it gets a view that leaves the stream open;
                // reading the rest afterwards verifies a legacy conversations.json.
                val parsed = conversationGraphImporter.readConversationGraphHeaders(
                    stream = object : java.io.FilterInputStream(stream) {
                        override fun close() = Unit
                    },
                    strategy = strategy,
                    restoredMedia = restored,
                    resolveSystemPromptId = prompts::resolve,
                )
                stream.readToEnd()
                parsed
            }
            onProgress(1f)
            return StagedConversationGraph(source, restored, headers)
        } catch (error: Throwable) {
            runCatching { graphSource?.close() }
            media?.createdFiles?.forEach { runCatching { it.delete() } }
            throw error
        }
    }

    private fun restoreCustomFont(
        archive: NativeBackupArchive,
        archiveVersion: Int,
    ): RestoredCustomFont? {
        val entry = if (archiveVersion >= 4) {
            NativeBackupFormat.CUSTOM_FONT_ENTRY.takeIf(archive::has)
        } else {
            archive.names().firstOrNull { path ->
                path.startsWith("custom_font/") && !path.removePrefix("custom_font/").contains('/')
            }
        } ?: return null
        val declaredSize = archive.size(entry)
        if (declaredSize > MAX_CUSTOM_FONT_BYTES) {
            throw IOException("Custom font exceeds the ${MAX_CUSTOM_FONT_BYTES / (1024 * 1024)} MB limit")
        }

        val temporary = File(context.filesDir, ".custom_font_import_${UUID.randomUUID()}.tmp")
        val target = File(context.filesDir, "custom_font_import_${UUID.randomUUID()}")
        try {
            archive.copyTo(
                name = entry,
                target = temporary,
                maxBytes = MAX_CUSTOM_FONT_BYTES,
            ) ?: return null
            val displayName = com.newoether.agora.util.readFontName(temporary)
            if (!temporary.renameTo(target)) {
                temporary.inputStream().use { input ->
                    NativeBackupArchive.copyStreamToFile(
                        input = input,
                        target = target,
                        declaredSize = temporary.length(),
                        maxBytes = MAX_CUSTOM_FONT_BYTES,
                        sourceName = "custom font",
                    )
                }
                temporary.delete()
            }
            return RestoredCustomFont(target.absolutePath, displayName)
        } catch (error: Exception) {
            temporary.delete()
            target.delete()
            throw error
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    suspend fun import(
        uri: Uri,
        decisions: Map<DataExporter.ExportCategory, DataImporter.ImportStrategy>,
        /** Called once everything was read and checked, before the first change to the user's data. */
        beforeWrite: () -> Unit = {},
        password: String? = null,
        onProgress: (Float) -> Unit = {}
    ): ImportResult {
        return withContext(Dispatchers.IO) {
            val archive = NativeBackupArchive.open(context, uri, password)
                ?: return@withContext ImportResult(errors = listOf("Could not open backup archive"))
            archive.use { opened ->
                val manifest = opened[NativeBackupFormat.MANIFEST_ENTRY]
                    ?.decodeToString()
                    ?.let { raw ->
                        runCatching { importJson.decodeFromString<ImportManifest>(raw) }.getOrNull()
                    }
                    ?: return@withContext ImportResult(
                        errors = listOf("${NativeBackupFormat.MANIFEST_ENTRY} is missing or invalid"),
                    )
                if (!NativeBackupFormat.isSupported(manifest.version)) {
                    return@withContext ImportResult(
                        errors = listOf(
                            "Unsupported backup version ${manifest.version}; this app supports " +
                                "${NativeBackupFormat.MIN_SUPPORTED_VERSION}–" +
                                "${NativeBackupFormat.CURRENT_VERSION}",
                        ),
                    )
                }

                if (decisions[DataExporter.ExportCategory.CONVERSATIONS] == ImportStrategy.REPLACE &&
                    opened.has(NativeBackupFormat.CHANGES_ONLY_ENTRY)
                ) {
                    return@withContext ImportResult(
                        errors = listOf("This backup has only chats that changed. Choose Merge, because Replace would delete the others."),
                    )
                }

                val errors = mutableListOf<String>()
                var conversationsImported = 0
                var tasksImported = 0
                var loopsImported = 0
                var memoriesImported = 0
                var systemPromptsImported = 0
                var settingsImported = false
                var apiKeysImported = false

                val activeCategories = decisions.filter { it.value != ImportStrategy.SKIP }.keys
                // Conversations dominate import time, so they carry more units than the other
                // categories, split between staging and writing.
                val conversationsActive = DataExporter.ExportCategory.CONVERSATIONS in activeCategories
                val sandboxDecision = decisions[DataExporter.ExportCategory.SANDBOX] ?: ImportStrategy.SKIP
                val sandboxIndex = SandboxBackup.index(opened).takeIf { sandboxDecision != ImportStrategy.SKIP }
                val replaceSandbox = sandboxDecision == ImportStrategy.REPLACE
                val meetingsDecision = decisions[DataExporter.ExportCategory.MEETINGS] ?: ImportStrategy.SKIP
                val meetingsIndex = MeetingsBackup.index(opened).takeIf { meetingsDecision != ImportStrategy.SKIP }
                val replaceMeetings = meetingsDecision == ImportStrategy.REPLACE
                val totalUnits = (activeCategories.size - if (conversationsActive) 1 else 0) +
                    (if (conversationsActive) CONVERSATION_STAGE_UNITS + CONVERSATION_WRITE_UNITS else 0f) +
                    if (sandboxIndex != null) SANDBOX_STAGE_UNITS else 0f
                var completed = 0f
                fun report(extra: Float = 0f) {
                    onProgress(((completed + extra) / totalUnits.coerceAtLeast(1f)).coerceIn(0f, 1f))
                }
                fun step(units: Float = 1f) {
                    completed += units
                    report()
                }
                report()

                val keysDecision = decisions[DataExporter.ExportCategory.API_KEYS]
                val promptsDecision = decisions[DataExporter.ExportCategory.SYSTEM_PROMPTS]
                val convDecision = decisions[DataExporter.ExportCategory.CONVERSATIONS]
                val memDecision = decisions[DataExporter.ExportCategory.MEMORIES]
                val settingsDecision = decisions[DataExporter.ExportCategory.SETTINGS]
                val allowLegacySecrets =
                    manifest.version < NativeBackupFormat.SEPARATE_SECRETS_SINCE_VERSION &&
                        keysDecision != null &&
                        keysDecision != ImportStrategy.SKIP

                val imported = ImportedChats(File(context.noBackupFilesDir, "imported_chats.json"))
                val tracked = manifest.incrementalBaseline == NativeBackupFormat.INCREMENTAL_BASELINE_REVISION
                val library = ImportedLibrary(File(context.noBackupFilesDir, "imported_library.json"))
                val merging = convDecision == ImportStrategy.MERGE && manifest.version >= 5
                val changedHere = if (merging) {
                    chatDao.getAllConversationsList().associate { it.id to it.dataChangedAt }
                } else emptyMap()
                val unchanged = if (merging) imported.unchanged(opened, tracked, changedHere) else ImportedChats.Unchanged()
                val newer = if (merging) imported.newer(opened, tracked, changedHere) else emptyMap()

                val sandbox = LocalSandbox(context)
                val meetings = meetingsIndex?.let { MeetingsBackup(context) }
                opened.preflightImportResources(
                    conversationsSelected = convDecision != null &&
                        convDecision != ImportStrategy.SKIP,
                    settingsSelected = settingsDecision != null &&
                        settingsDecision != ImportStrategy.SKIP,
                    archiveVersion = manifest.version,
                    destinationRoot = context.filesDir,
                    customFontLimitBytes = MAX_CUSTOM_FONT_BYTES,
                    skipped = unchanged.media + unchanged.chats.map(NativeBackupFormat::conversationEntry),
                    sandboxBytes = (sandboxIndex?.let { sandbox.bytesToUnpack(it, replaceSandbox) } ?: 0L) +
                        (meetings?.wanted(meetingsIndex, replaceMeetings)?.sumOf { it.bytes } ?: 0L),
                )

                val promptsSelected = promptsDecision != null && promptsDecision != ImportStrategy.SKIP
                // Prompts are planned before conversations/settings so every archived prompt
                // reference resolves after MERGE ID collision handling. They are saved only once the
                // conversation graph has been staged.
                val promptPlan = if (promptsSelected) {
                    try {
                        val bytes = checkNotNull(opened[NativeBackupFormat.SYSTEM_PROMPTS_ENTRY]) {
                            "${NativeBackupFormat.SYSTEM_PROMPTS_ENTRY} is missing"
                        }
                        planSystemPrompts(
                            imported = migrateSystemPromptsOnStartup(
                                importJson.decodeFromString<List<SystemPromptEntry>>(bytes.decodeToString()),
                                java.util.Locale.getDefault(),
                            ).map { it.withNoirNames() },
                            current = settingsManager.systemPrompts.first(),
                            replace = promptsDecision == ImportStrategy.REPLACE,
                            known = library.read(),
                        )
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        errors += "System prompts: ${error.localizedMessage ?: "Unknown error"}"
                        null
                    }
                } else {
                    null
                }
                val promptImport = promptPlan?.result ?: PromptImportResult(
                    availableIds = settingsManager.systemPrompts.first()
                        .mapTo(mutableSetOf()) { it.id },
                )
                // Every conversation input is staged before the first write, so a damaged archive
                // fails the whole import and leaves existing data untouched.
                val staged = if (convDecision != null && convDecision != ImportStrategy.SKIP) {
                    try {
                        stageConversationGraph(
                            archive = opened,
                            version = manifest.version,
                            strategy = convDecision,
                            prompts = promptImport,
                            unchanged = unchanged,
                            onProgress = { fraction -> report(CONVERSATION_STAGE_UNITS * fraction) },
                        ).also { completed += CONVERSATION_STAGE_UNITS }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        return@withContext ImportResult(
                            errors = errors + "Conversations: ${error.localizedMessage ?: "Unknown error"}",
                        )
                    }
                } else {
                    null
                }
                val stagedSandbox = try {
                    sandboxIndex?.let {
                        sandbox.stage(opened, it, replaceSandbox) { part -> report(SANDBOX_STAGE_UNITS * part) }
                    }.also { if (it != null) step(SANDBOX_STAGE_UNITS) }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    staged?.discard()
                    throw cancelled
                } catch (error: Exception) {
                    staged?.discard()
                    return@withContext ImportResult(errors = errors + "Sandbox: ${error.localizedMessage ?: "Unknown error"}")
                }
                val stagedMeetings = try {
                    meetings?.stage(opened, meetingsIndex, replaceMeetings) { report(it) }
                } catch (error: Throwable) {
                    staged?.discard()
                    stagedSandbox?.discard()
                    if (error is kotlinx.coroutines.CancellationException || error !is Exception) throw error
                    return@withContext ImportResult(errors = errors + "Meetings: ${error.localizedMessage ?: "Unknown error"}")
                }
                try {
                    beforeWrite()
                } catch (error: Throwable) {
                    staged?.discard()
                    stagedSandbox?.discard()
                    stagedMeetings?.discard()
                    throw error
                }
                if (promptPlan != null) {
                    try {
                        retireLibraryGrants(context, 1..1)
                        settingsManager.saveSystemPrompts(promptPlan.prompts)
                        library.add(promptPlan.known)
                        systemPromptsImported = promptPlan.result.importedCount
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        staged?.discard()
                        stagedSandbox?.discard()
                        stagedMeetings?.discard()
                        throw cancelled
                    } catch (error: Exception) {
                        // Staged conversations may reference the remapped prompt ids, so they cannot
                        // be written without the prompts.
                        staged?.discard()
                        stagedSandbox?.discard()
                        stagedMeetings?.discard()
                        return@withContext ImportResult(
                            errors = errors + "System prompts: ${error.localizedMessage ?: "Unknown error"}",
                        )
                    }
                }
                if (promptsSelected) step()
                var meetingsImported: Int? = null
                if (stagedMeetings != null) {
                    try {
                        meetingsImported = stagedMeetings.commit()
                    } catch (error: Exception) {
                        errors += "Meetings: ${error.localizedMessage ?: "Unknown error"}"
                    }
                    step()
                }
                var sandboxImported = false
                if (stagedSandbox != null) {
                    try {
                        sandbox.commit(stagedSandbox)
                        sandboxImported = true
                    } catch (error: Exception) {
                        errors += "Sandbox: ${error.localizedMessage ?: "Unknown error"}"
                    }
                    step()
                }
                if (staged != null) {
                    var graphCommitted = false
                    try {
                        val semanticSnapshot = semanticModelSnapshot(
                            activeModelId = settingsManager.activeEmbeddingModelId.first(),
                            configuredModelIds = settingsManager.embeddingModels.first().map { it.id },
                        )
                        val settingsTransferId = conversationGraphImporter.importConversationGraph(
                            graphSource = staged.graphSource,
                            strategy = checkNotNull(convDecision),
                            headers = staged.headers,
                            restoredMedia = staged.media,
                            archiveVersion = manifest.version,
                            semanticSnapshot = semanticSnapshot,
                            newer = newer,
                            onImported = { changedAt ->
                                if (manifest.version >= 5) runCatching { imported.remember(opened, tracked, changedAt) }
                                    .onFailure { DebugLog.w("DataImporter", "Could not remember the imported chats", it) }
                            },
                            onProgress = { fraction -> report(CONVERSATION_WRITE_UNITS * fraction) },
                        )
                        graphCommitted = true
                        conversationsImported = staged.headers.conversations.size
                        tasksImported = staged.headers.tasks.size
                        loopsImported = staged.headers.loops.size
                        try {
                            conversationSettingsTransfers.completeImport(settingsTransferId)
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            errors += "Conversation settings: " +
                                (error.localizedMessage ?: "Deferred until next startup")
                        }
                    } catch (cancelled: kotlinx.coroutines.CancellationException) {
                        if (!graphCommitted) staged.discardMedia()
                        throw cancelled
                    } catch (error: Exception) {
                        if (!graphCommitted) staged.discardMedia()
                        errors += if (graphCommitted) "Conversations: ${error.localizedMessage ?: "Unknown error"}"
                            else chatsNotImported(error)
                    } finally {
                        staged.close()
                    }
                    step(CONVERSATION_WRITE_UNITS)
                }
                if (memDecision != null && memDecision != ImportStrategy.SKIP) {
                    try {
                        memoriesImported = MemoryBackupRestore(memoryManager, skillManager, library)
                            .restore(opened, memDecision == ImportStrategy.REPLACE) { retireLibraryGrants(context, 2..4) }
                    } catch (error: Exception) {
                        errors += "Memories: ${error.localizedMessage ?: "Unknown error"}"
                    }
                    step()
                }

                if (settingsDecision != null && settingsDecision != ImportStrategy.SKIP) {
                    var restoredFont: RestoredCustomFont? = null
                    var fontApplied = false
                    val previousEmbeddingModels = settingsManager.embeddingModels.first()
                    try {
                        val settingsObject = opened[NativeBackupFormat.SETTINGS_ENTRY]
                            ?.decodeToString()
                            ?.let { Json.parseToJsonElement(it).jsonObject }
                            ?: error("${NativeBackupFormat.SETTINGS_ENTRY} is missing")
                        restoredFont = try {
                            restoreCustomFont(opened, manifest.version)
                        } catch (error: Exception) {
                            errors += "Settings: custom font skipped: " +
                                (error.localizedMessage ?: "invalid font file")
                            null
                        }
                        val warnings = PortableSettingsArchive.restoreFromJsonObject(
                            obj = settingsObject,
                            sm = settingsManager,
                            replace = settingsDecision == ImportStrategy.REPLACE,
                            allowLegacySecrets = allowLegacySecrets,
                            restoredCustomFont = restoredFont,
                            resolveSystemPromptId = promptImport::resolve,
                        )
                        warnings.forEach { errors += "Settings: $it" }
                        fontApplied = restoredFont != null && manifest.version >= 4

                        if (manifest.version < 4) {
                            if (restoredFont != null) {
                                settingsManager.saveCustomFontPath(restoredFont.path)
                                settingsManager.saveCustomFontName(restoredFont.displayName)
                                fontApplied = true
                            }
                            opened[NativeBackupFormat.LEGACY_EXTRA_SETTINGS_ENTRY]
                                ?.decodeToString()
                                ?.let { Json.parseToJsonElement(it).jsonObject }
                                ?.let { legacy ->
                                    ExportExtraSettings.restoreLegacyFromJsonObject(
                                        obj = legacy,
                                        sm = settingsManager,
                                        replace = settingsDecision == ImportStrategy.REPLACE,
                                        allowSecrets = allowLegacySecrets,
                                        allowedConversationIds =
                                            chatDao.getAllConversationIds().toSet(),
                                    )
                                }
                            if (
                                settingsManager.fontPreference.first() == "custom" &&
                                settingsManager.customFontPath.first()
                                    .takeIf(String::isNotBlank)
                                    ?.let(::File)
                                    ?.isFile != true
                            ) {
                                settingsManager.saveFontPreference("app_default")
                                settingsManager.saveCustomFontPath("")
                                settingsManager.saveCustomFontName("")
                            }
                        }
                        settingsImported = true
                    } catch (error: Exception) {
                        if (!fontApplied) restoredFont?.path?.let(::File)?.delete()
                        errors += "Settings: ${error.localizedMessage ?: "Unknown error"}"
                    } finally {
                        withContext(NonCancellable) {
                            runCatching {
                                reconcileImportedEmbeddingModels(previousEmbeddingModels)
                            }.exceptionOrNull()?.let { error ->
                                errors += "Settings index: " +
                                    (error.localizedMessage ?: "Could not refresh embeddings")
                            }
                        }
                    }
                    step()
                }

                if (keysDecision != null && keysDecision != ImportStrategy.SKIP) {
                    try {
                        val data = opened[NativeBackupFormat.SECRETS_ENTRY]
                            ?.decodeToString()
                            ?.let { importJson.decodeFromString<NativeBackupSecrets>(it) }
                            ?: error("${NativeBackupFormat.SECRETS_ENTRY} is missing")
                        NativeBackupSecretsPolicy.restore(
                            data = data,
                            sm = settingsManager,
                            replace = keysDecision == ImportStrategy.REPLACE,
                        ).forEach { errors += "API keys: $it" }
                        apiKeysImported = true
                    } catch (error: Exception) {
                        errors += "API keys: ${error.localizedMessage ?: "Unknown error"}"
                    }
                    step()
                }

                onProgress(1f)
                ImportResult(
                    conversationsImported = conversationsImported,
                    conversationsUnchanged = unchanged.chats.size,
                    tasksImported = tasksImported,
                    loopsImported = loopsImported,
                    memoriesImported = memoriesImported,
                    systemPromptsImported = systemPromptsImported,
                    settingsImported = settingsImported,
                    apiKeysImported = apiKeysImported,
                    sandboxImported = sandboxImported,
                    meetingsImported = meetingsImported,
                    sandboxRefused = if (sandboxImported) stagedSandbox?.refused ?: 0 else 0,
                    errors = errors,
                )
            }
        }
    }

}
