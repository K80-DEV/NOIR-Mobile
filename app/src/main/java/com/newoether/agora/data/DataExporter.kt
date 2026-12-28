package com.newoether.agora.data

import android.content.Context
import android.net.Uri
import com.newoether.agora.automation.LoopPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.format.DateTimeFormatter
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream

class DataExporter(
    private val context: Context,
    private val settingsManager: SettingsManager,
    private val memoryManager: MemoryManager,
    private val skillManager: SkillManager,
) {
    companion object {
        private const val SNAPSHOT_PREFIX = "agora-export-snapshot-"
        private const val SNAPSHOT_SUFFIX = ".jsonl"
        private const val STALE_SPOOL_AGE_MS = 60 * 60 * 1000L
        private const val SNAPSHOT_CONVERSATION = "C"
        private const val SNAPSHOT_RUN = "R"
        private const val SNAPSHOT_MESSAGE = "M"
        private const val SNAPSHOT_TASK = "T"
        private const val SNAPSHOT_LOOP = "L"
        private const val OUTPUT_BUFFER_BYTES = 256 * 1024
    }

    enum class ExportCategory(val manifestKey: String) {
        CONVERSATIONS("conversations"),
        MEMORIES("memories"),
        SYSTEM_PROMPTS("system_prompts"),
        SETTINGS("settings"),
        API_KEYS("api_keys"),
        SANDBOX("sandbox"),
        MEETINGS("meetings");

        companion object {
            fun fromManifestKey(key: String): ExportCategory? =
                entries.find { it.manifestKey == key }
        }
    }

    @Serializable
    internal data class ExportManifest(
        @SerialName("agora_export_version") val version: Int,
        @SerialName("app_version") val appVersion: String,
        @SerialName("exported_at") val exportedAt: String,
        val categories: List<String>,
        @SerialName("has_api_keys") val hasApiKeys: Boolean = false,
        // No serializer default: absence deliberately means "untrusted" to the reader.
        @SerialName("incremental_baseline") val incrementalBaseline: Int,
    )

    @Serializable
    internal data class ExportChatEntity(
        val id: String,
        val title: String,
        val lastUpdated: Long,
        val createdAt: Long? = null,
        val dataChangedAt: Long = 0L,
        val isPinned: Boolean = false,
        val parentConversationId: String? = null,
        val subagentResultJson: String? = null,
        val subagentResultId: String? = null,
        val subagentResultStatus: String? = null,
        val subagentDeliveredResultId: String? = null,
        val todoJson: String? = null,
        val goalJson: String? = null,
        val selectedBranchesJson: String? = null,
        val systemPromptId: String? = null,
        val modelId: String? = null,
        val taskId: String? = null,
        val origin: String = "user",
        val graduated: Boolean = false,
        val selectedRunBranchesJson: String? = null,
        val draftText: String = "",
        val draftAttachments: String? = null,
        val conversationSettings: ConversationSettings? = null,
    )

    @Serializable
    private data class ExportRunEntity(
        val id: String,
        val conversationId: String,
        val parentRunId: String? = null,
        val status: String,
        val startedAt: Long,
        val lastCheckpointAt: Long,
        val stopRequestedAt: Long? = null,
        val endedAt: Long? = null,
        val endReason: String? = null,
        val currentPass: Int = 0,
        val legacyAmbiguous: Boolean = false,
    )

    @Serializable
    private data class ExportTaskEntity(
        val id: String,
        val name: String,
        val prompt: String,
        val systemPrompt: String? = null,
        val systemPromptId: String? = null,
        val modelId: String? = null,
        val cronExpr: String,
        /** One-shot fire instant; null for a recurring (cron) task. */
        val runAt: Long? = null,
        val createdAt: Long,
        val lastRunAt: Long? = null,
        val backupModels: String? = null,
    )

    @Serializable
    private data class ExportLoopEntity(
        val conversationId: String,
        val intervalMs: Long,
        val prompt: String? = null,
        val cycleCount: Int = 0,
        /** New v2 archives always emit the bounded default for legacy null values. */
        val maxCycles: Int? = LoopPolicy.DEFAULT_MAX_CYCLES,
    )

    data class ExportResult(
        val imagesExported: Int = 0,
        val missingResourceCount: Int = 0,
        val baselineAccepted: Boolean = false,
        val reusedConversations: Int = 0,
        val totalConversations: Int = 0,
        /** The sandbox was selected, but a command was still running in it. */
        val sandboxBusy: Boolean = false,
    )

    /** Captured JSONL spool file plus the byte-slice index describing its layout. */
    internal class ExportedSpool(
        val file: File,
        val index: ExportSpoolIndex,
        /** Conversations whose baseline item is copied as is; the spool holds only their header. */
        val reusedConversationIds: Set<String>,
        val settingsDigests: Map<String, String>,
    ) {
        fun delete() {
            file.delete()
        }
    }

    /** Drops spools a killed export left behind; anything over an hour old is orphaned. */
    private fun deleteStaleSpools() {
        val cutoff = System.currentTimeMillis() - STALE_SPOOL_AGE_MS
        context.cacheDir.listFiles { file -> file.isFile &&
            (file.name.startsWith(SNAPSHOT_PREFIX) || file.name.startsWith(ScratchOutput.SCRATCH_PREFIX)) && file.lastModified() < cutoff }
            ?.forEach { runCatching { it.delete() } }
    }

    /** Encodes the records next to the thread that reads the database, and writes them in the order of [add]. */
    private class RecordEncoding(
        private val writer: ExportSpoolWriter,
        private val conversationSettings: Map<String, ConversationSettings>,
    ) : java.io.Closeable {
        private class Encoded(val writes: List<ExportSpoolWriter.() -> Unit>) : java.io.Closeable {
            override fun close() = Unit
        }

        private val workers = ExportWorkers<Encoded>(threads = 2) { batch -> batch.writes.forEach { writer.it() } }
        private var batch = mutableListOf<SnapshotRecord>()
        private var characters = 0

        fun add(record: SnapshotRecord) {
            batch += record
            if (record is SnapshotRecord.Message) {
                characters += record.entity.run { text.length + (thoughts?.length ?: 0) + (toolCallJson?.length ?: 0) }
            }
            if (batch.size >= BATCH_RECORDS || characters >= BATCH_CHARACTERS) send()
        }

        private fun send() {
            val records = batch
            batch = mutableListOf()
            characters = 0
            workers.add { Encoded(records.map(::encode)) }
        }

        fun finish() {
            send()
            workers.finish()
        }

        override fun close() = workers.close()

        private fun encoded(write: ExportSpoolWriter.(String) -> Unit, json: String): ExportSpoolWriter.() -> Unit = { write(json) }

        private fun encode(record: SnapshotRecord): ExportSpoolWriter.() -> Unit {
        return when (record) {
            is SnapshotRecord.Conversation -> {
                val conversation = record.entity
                encoded(
                    { writeConversation(conversation.id, conversation.dataChangedAt, it) },
                    Json.encodeToString(
                        ExportChatEntity(
                            id = conversation.id,
                            title = conversation.title,
                            lastUpdated = conversation.lastUpdated,
                            createdAt = conversation.createdAt,
                            dataChangedAt = conversation.dataChangedAt,
                            isPinned = conversation.isPinned,
                            parentConversationId = conversation.parentConversationId,
                            subagentResultJson = conversation.subagentResultJson,
                            subagentResultId = conversation.subagentResultId,
                            subagentResultStatus = conversation.subagentResultStatus,
                            subagentDeliveredResultId = conversation.subagentDeliveredResultId,
                            todoJson = conversation.todoJson,
                            goalJson = conversation.goalJson,
                            selectedBranchesJson = conversation.selectedBranchesJson,
                            systemPromptId = conversation.systemPromptId,
                            modelId = conversation.modelId,
                            taskId = conversation.taskId,
                            origin = conversation.origin,
                            graduated = conversation.graduated,
                            selectedRunBranchesJson = conversation.selectedRunBranchesJson,
                            draftText = conversation.draftText,
                            draftAttachments = conversation.draftAttachments,
                            conversationSettings = conversationSettings[conversation.id],
                        ),
                    ),
                )
            }
            is SnapshotRecord.Run -> {
                val run = record.entity
                encoded(ExportSpoolWriter::writeRun,
                    Json.encodeToString(
                        ExportRunEntity(
                            id = run.id,
                            conversationId = run.conversationId,
                            parentRunId = run.parentRunId,
                            status = run.status.name,
                            startedAt = run.startedAt,
                            lastCheckpointAt = run.lastCheckpointAt,
                            stopRequestedAt = run.stopRequestedAt,
                            endedAt = run.endedAt,
                            endReason = run.endReason?.name,
                            currentPass = run.currentPass,
                            legacyAmbiguous = run.legacyAmbiguous,
                        ),
                    ),
                )
            }
            is SnapshotRecord.Message -> {
                val message = record.entity
                encoded(ExportSpoolWriter::writeMessage,
                    Json.encodeToString(
                        NativeExportMessageEntity(
                            id = message.id,
                            conversationId = message.conversationId,
                            parentId = message.parentId,
                            text = message.text,
                            images = message.images,
                            thoughts = message.thoughts,
                            thoughtTitle = message.thoughtTitle,
                            tokenCount = message.tokenCount,
                            inputTokenCount = message.inputTokenCount,
                            cachedInputTokenCount = message.cachedInputTokenCount,
                            cacheWriteInputTokenCount = message.cacheWriteInputTokenCount,
                            uncachedInputTokenCount = message.uncachedInputTokenCount,
                            outputTokenCount = message.outputTokenCount,
                            reasoningTokenCount = message.reasoningTokenCount,
                            generationDurationMs = message.generationDurationMs,
                            responseDetailsJson = message.responseDetailsJson,
                            status = message.status.name,
                            participant = message.participant.name,
                            timestamp = message.timestamp,
                            thoughtTimeMs = message.thoughtTimeMs,
                            modelName = message.modelName,
                            toolCallJson = message.toolCallJson,
                            attachmentMeta = message.attachmentMeta,
                            runId = message.runId,
                            runSequence = message.runSequence,
                            consumedAtPass = message.consumedAtPass,
                            sourceJson = message.sourceJson,
                            planSnapshotJson = message.planSnapshotJson,
                        ),
                    ),
                )
            }
            is SnapshotRecord.Loop -> {
                val sanitized = sanitizeImportedLoop(record.entity)
                encoded(ExportSpoolWriter::writeLoop,
                    Json.encodeToString(
                        ExportLoopEntity(
                            conversationId = sanitized.conversationId,
                            intervalMs = sanitized.intervalMs,
                            prompt = sanitized.prompt,
                            cycleCount = sanitized.cycleCount,
                            maxCycles = sanitized.maxCycles,
                        ),
                    ),
                )
            }
            is SnapshotRecord.Task -> {
                val task = record.entity
                encoded(ExportSpoolWriter::writeTask,
                    Json.encodeToString(
                        ExportTaskEntity(
                            id = task.id,
                            name = task.name,
                            prompt = task.prompt,
                            systemPrompt = task.systemPrompt,
                            systemPromptId = task.systemPromptId,
                            modelId = task.modelId,
                            cronExpr = task.cronExpr,
                            runAt = task.runAt,
                            createdAt = task.createdAt,
                            lastRunAt = task.lastRunAt,
                            backupModels = task.backupModels,
                        ),
                    ),
                )
            }
        }
        }

        private companion object {
            const val BATCH_RECORDS = 64
            const val BATCH_CHARACTERS = 512 * 1024
        }
    }

    private suspend fun captureConversationSnapshot(
        conversationSettings: Map<String, ConversationSettings>,
        baseline: NativeBackupV5Baseline?,
        onlyConversation: String? = null,
    ): ExportedSpool {
        // Use the exact DataStore values being exported, independent of the Room watermark.
        val digests = conversationSettings.mapValues { (_, value) ->
            val bytes = Json.encodeToString(value).toByteArray()
            java.security.MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
        }
        val spool = File.createTempFile(SNAPSHOT_PREFIX, SNAPSHOT_SUFFIX, context.cacheDir)
        val reused = mutableSetOf<String>()
        try {
            val index = ExportSpoolWriter(spool).use { writer ->
                val encoding = RecordEncoding(writer, conversationSettings)
                encoding.use {
                // A conversation whose intact baseline item matches its dataChangedAt is copied from
                // the baseline, so its runs, messages and loops are not read from the database.
                ConversationExportSnapshotReader(context).readSnapshot(
                    onlyConversation = onlyConversation,
                    includeBody = { conversation ->
                        val reuse = baseline?.canReuse(
                            conversation.id, conversation.dataChangedAt, digests[conversation.id],
                        ) == true
                        if (reuse) reused += conversation.id
                        !reuse
                    },
                ) { record ->
                    encoding.add(record)
                }
                encoding.finish()
                }
                writer.finish()
            }
            return ExportedSpool(spool, index, reused, digests)
        } catch (error: Throwable) {
            spool.delete()
            throw error
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    suspend fun export(
        uri: Uri,
        categories: Set<ExportCategory>,
        includeApiKeys: Boolean,
        baselineFile: File? = null,
        onlyConversation: String? = null,
        password: String? = null,
        onProgress: (Float) -> Unit = {}
    ): ExportResult = withContext(Dispatchers.IO) {
        val appInfo = context.packageManager.getPackageInfo(context.packageName, 0)
        val appVersion = appInfo.versionName ?: "unknown"
        val exportedAt = DateTimeFormatter.ISO_INSTANT.format(Instant.now())

        val manifest = ExportManifest(
            version = NativeBackupFormat.CURRENT_VERSION,
            appVersion = appVersion,
            exportedAt = exportedAt,
            categories = categories.map { it.manifestKey },
            hasApiKeys = includeApiKeys && categories.contains(ExportCategory.API_KEYS),
            incrementalBaseline = NativeBackupFormat.INCREMENTAL_BASELINE_REVISION,
        )

        var imagesExportedTotal = 0
        var missingResourceCount = 0
        val baseline = if (ExportCategory.CONVERSATIONS in categories) {
            NativeBackupV5Baseline.openOrNull(baselineFile, password)
        } else {
            null
        }
        // A killed export leaves its JSONL spool in cacheDir; clear the orphaned ones first.
        deleteStaleSpools()
        val conversationSpool = try {
            if (ExportCategory.CONVERSATIONS in categories) {
                captureConversationSnapshot(settingsManager.conversationSettings.first(), baseline, onlyConversation)
            } else {
                null
            }
        } catch (error: Throwable) {
            baseline?.close()
            throw error
        }
        // Each non-conversation category and the manifest count as one unit; conversations count
        // one unit per conversation because they dominate export time.
        val conversationUnits = conversationSpool?.index?.conversations?.size?.coerceAtLeast(1) ?: 0
        // The sandbox is usually larger than everything else.
        val sandboxUnits = if (ExportCategory.SANDBOX in categories) maxOf(10, conversationUnits) else 0
        val totalUnits = (categories - ExportCategory.CONVERSATIONS).size + 1 + conversationUnits + sandboxUnits
        var completed = 0
        fun advance(units: Int = 1) {
            completed += units
            onProgress((completed.toFloat() / totalUnits).coerceAtMost(1f))
        }
        fun step() = advance()
        onProgress(0f)
        var sandboxBusy = false
        try {
            // Over a longer file, "w" alone would leave its old end behind the new backup.
            val rawOutput = runCatching { context.contentResolver.openOutputStream(uri, "wt") }.getOrNull()
                ?: context.contentResolver.openOutputStream(uri) ?: throw IOException("Could not open the selected backup destination")
            rawOutput.use { raw ->
                val encrypted = password?.let { EncryptingOutputStream(raw, it) }
                val zip = ZipArchiveOutputStream(BufferedOutputStream(encrypted ?: raw, OUTPUT_BUFFER_BYTES))

                // Manifest
                zip.putArchiveEntry(ZipArchiveEntry(NativeBackupFormat.MANIFEST_ENTRY))
                Json.encodeToStream(manifest, zip)
                zip.closeArchiveEntry()
                step()

                // Conversations
                if (conversationSpool != null) {
                    val archiveResult = ConversationArchiveWriter(
                        context = context,
                        zip = zip,
                        spool = conversationSpool,
                        baseline = baseline,
                        onConversationWritten = { advance() },
                    ).write()
                    imagesExportedTotal += archiveResult.imagesExported
                    missingResourceCount += archiveResult.missingResourceCount
                    if (conversationSpool.index.conversations.isEmpty()) advance()
                }

            // Memories
            if (ExportCategory.MEMORIES in categories) {
                writeMemories(zip, memoryManager, skillManager)
                step()
            }

            // System Prompts
            if (ExportCategory.SYSTEM_PROMPTS in categories) {
                val prompts = settingsManager.systemPrompts.first()
                zip.putArchiveEntry(ZipArchiveEntry(NativeBackupFormat.SYSTEM_PROMPTS_ENTRY))
                Json.encodeToStream(prompts, zip)
                zip.closeArchiveEntry()
                step()
            }

            // Settings
            if (ExportCategory.SETTINGS in categories) {
                val fontFile = settingsManager.customFontPath.first()
                    .takeIf(String::isNotBlank)
                    ?.let(::File)
                    ?.takeIf(File::isFile)
                if (fontFile != null) {
                    zip.putArchiveEntry(ZipArchiveEntry(NativeBackupFormat.CUSTOM_FONT_ENTRY))
                    fontFile.inputStream().use { it.copyTo(zip) }
                    zip.closeArchiveEntry()
                }
                val settings = PortableSettingsArchive.toJsonObject(
                    sm = settingsManager,
                    customFontIncluded = fontFile != null,
                )
                zip.putArchiveEntry(ZipArchiveEntry(NativeBackupFormat.SETTINGS_ENTRY))
                Json.encodeToStream(settings, zip)
                zip.closeArchiveEntry()
                writeLocalModels(zip, context, settingsManager)
                step()
            }

            // API Keys (opt-in)
            if (includeApiKeys && ExportCategory.API_KEYS in categories) {
                val keys = NativeBackupSecretsPolicy.capture(settingsManager)
                zip.putArchiveEntry(ZipArchiveEntry(NativeBackupFormat.SECRETS_ENTRY))
                Json.encodeToStream(keys, zip)
                zip.closeArchiveEntry()
                step()
            }

            if (ExportCategory.MEETINGS in categories) {
                MeetingsBackup(context).export(zip) { onProgress((completed + it) / totalUnits) }
                step()
            }

            if (ExportCategory.SANDBOX in categories) {
                val unreadable = LocalSandbox(context).export(zip) { onProgress((completed + sandboxUnits * it) / totalUnits) }
                if (unreadable == null) sandboxBusy = true else missingResourceCount += unreadable
                advance(sandboxUnits + 1)
            }

                zip.finish()
                zip.flush()
                encrypted?.finish()
            }

            onProgress(1f)
            ExportResult(
                imagesExported = imagesExportedTotal,
                missingResourceCount = missingResourceCount,
                baselineAccepted = baseline != null,
                reusedConversations = conversationSpool?.reusedConversationIds?.size ?: 0,
                totalConversations = conversationSpool?.index?.conversations?.size ?: 0,
                sandboxBusy = sandboxBusy,
            )
        } finally {
            baseline?.close()
            conversationSpool?.delete()
        }
    }
}
