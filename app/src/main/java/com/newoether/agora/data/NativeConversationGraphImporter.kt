package com.newoether.agora.data

import com.newoether.agora.data.NativeExportChatEntity as ExportChatEntity
import com.newoether.agora.data.NativeArchiveLoop as ExportLoopEntity
import com.newoether.agora.data.NativeArchiveRun as ExportRunEntity
import com.newoether.agora.data.NativeArchiveTask as ExportTaskEntity

import kotlinx.coroutines.ensureActive
import android.util.JsonReader
import com.newoether.agora.automation.LoopPolicy
import com.newoether.agora.data.DataImporter.ImportStrategy
import com.newoether.agora.data.NativeConversationMediaRestorer.RestoredMedia
import com.newoether.agora.data.local.ChatDao
import com.newoether.agora.data.local.ChatDatabase
import com.newoether.agora.data.local.ChatEntity
import com.newoether.agora.data.local.ConversationSettingsImportTransferEntity
import com.newoether.agora.data.local.LoopEntity
import com.newoether.agora.data.local.MaintenanceDebtEntity
import com.newoether.agora.data.local.MessageEntity
import com.newoether.agora.data.local.RunEntity
import com.newoether.agora.data.local.SemanticModelSnapshot
import com.newoether.agora.data.local.TaskEntity
import com.newoether.agora.data.local.withSemanticGraphMutation
import com.newoether.agora.data.local.migration.LegacyMessageRecord
import com.newoether.agora.data.local.migration.LegacyRunBackfillPlanner
import com.newoether.agora.data.local.migration.PlannedMessageAssignment
import com.newoether.agora.data.local.migration.RegenerationTreeRepairPlanner
import com.newoether.agora.data.local.migration.V17MessageRecord
import com.newoether.agora.data.local.migration.V17RunRecord
import com.newoether.agora.data.local.migration.regenerationInputFingerprint
import com.newoether.agora.model.MessageSource
import com.newoether.agora.model.MessageStatus
import com.newoether.agora.model.Participant
import com.newoether.agora.model.RunEndReason
import com.newoether.agora.service.MaintenanceDebtWorker
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.DecodeSequenceMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.decodeToSequence
import java.io.InputStream
import java.io.InputStreamReader
import java.util.UUID

internal fun decodeStoredSelections(raw: String?): Map<String?, String> {
    if (raw.isNullOrBlank()) return emptyMap()
    return runCatching {
        Json.decodeFromString<Map<String, String>>(raw)
            .mapKeys { if (it.key == "null") null else it.key }
    }.getOrDefault(emptyMap())
}

internal fun encodeStoredSelections(selections: Map<String?, String>): String =
    Json.encodeToString(selections.mapKeys { it.key ?: "null" })

internal class NativeConversationGraphImporter(
    private val database: ChatDatabase,
    private val chatDao: ChatDao,
    private val importJson: Json,
    private val mediaRestorer: NativeConversationMediaRestorer,
    private val scheduleMaintenance: () -> Unit = { MaintenanceDebtWorker.schedule() },
    /** Memory for the database while it writes, or 0 for what it has anyway. */
    private val databaseCacheKib: () -> Int = { 0 },
) {
    private companion object {
        const val IMPORT_MESSAGE_BATCH_SIZE = 64

        // Fractions of importConversationGraph reported through onProgress.
        const val PROGRESS_PLANNED = 0.2f
        const val PROGRESS_PREPARED = 0.45f
        const val PROGRESS_DELETED = 0.6f
        const val PROGRESS_WRITTEN = 0.95f
    }

    data class ConversationGraphCounts(
        val conversations: Int = 0,
        val tasks: Int = 0,
        val loops: Int = 0,
    )

    data class ConversationGraphHeaders(
        val tasks: List<TaskEntity>,
        val conversations: List<ChatEntity>,
        val runs: List<RunEntity>,
        val sourceRunIdsWereUnique: Boolean,
        val loops: List<LoopEntity>,
        val availableConversationIds: Set<String>,
        val conversationSettings: Map<String, ConversationSettings>,
    )

    private data class PlannedNativeRunGraph(
        val runs: List<RunEntity>,
        val assignments: Map<String, PlannedMessageAssignment>,
        val recoveredRunIds: Set<String> = emptySet(),
        val legacyRunSelections: Map<String, Map<String?, String>> = emptyMap(),
        val messageSelectionOverrides: Map<String, Map<String?, String>> = emptyMap(),
        val deletedMessageIds: Set<String> = emptySet(),
        val messageParentOverrides: Map<String, String> = emptyMap(),
    )

    private inline fun <reified T> JsonReader.readSerializableArray(): List<T> {
        val values = mutableListOf<T>()
        beginArray()
        while (hasNext()) {
            values.add(importJson.decodeFromJsonElement(importJson.readNativeGraphValue(this)))
        }
        endArray()
        return values
    }

    private fun countArray(reader: JsonReader): Int {
        var count = 0
        reader.beginArray()
        while (reader.hasNext()) {
            reader.skipValue()
            count++
        }
        reader.endArray()
        return count
    }

    /** Counts graph headers without deserializing the messages array. */
    fun countConversationGraph(stream: InputStream): ConversationGraphCounts {
        var conversations = 0
        var tasks = 0
        var loops = 0
        JsonReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "conversations" -> conversations = countArray(reader)
                    "tasks" -> tasks = countArray(reader)
                    "loops" -> loops = countArray(reader)
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
        }
        return ConversationGraphCounts(conversations, tasks, loops)
    }

    suspend fun readConversationGraphHeaders(
        stream: InputStream,
        strategy: ImportStrategy,
        restoredMedia: RestoredMedia,
        resolveSystemPromptId: (String?) -> String?,
    ): ConversationGraphHeaders {
        var rawConversations = emptyList<ExportChatEntity>()
        var rawRuns = emptyList<ExportRunEntity>()
        var rawTasks = emptyList<ExportTaskEntity>()
        var rawLoops = emptyList<ExportLoopEntity>()
        JsonReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
            reader.beginObject()
            while (reader.hasNext()) {
                when (reader.nextName()) {
                    "conversations" -> rawConversations = reader.readSerializableArray()
                    "runs" -> rawRuns = reader.readSerializableArray()
                    "tasks" -> rawTasks = reader.readSerializableArray()
                    "loops" -> rawLoops = reader.readSerializableArray()
                    else -> reader.skipValue()
                }
            }
            reader.endObject()
        }

        val tasks = rawTasks.map { task ->
            sanitizeImportedTask(TaskEntity(
                id = task.id,
                name = task.name,
                prompt = task.prompt,
                systemPrompt = task.systemPrompt,
                systemPromptId = resolveSystemPromptId(task.systemPromptId),
                modelId = task.modelId,
                cronExpr = task.cronExpr,
                runAt = task.runAt,
                nextRunAt = task.nextRunAt,
                enabled = task.enabled,
                createdAt = task.createdAt,
                lastRunAt = task.lastRunAt,
                backupModels = task.backupModels,
            ))
        }
        val availableTaskIds = if (strategy == ImportStrategy.MERGE) {
            chatDao.getAllTaskIds().toMutableSet()
        } else {
            mutableSetOf()
        }.apply { addAll(tasks.map { it.id }) }

        val earliestRunTimes = rawRuns.groupingBy { it.conversationId }
            .fold(Long.MAX_VALUE) { earliest, run -> minOf(earliest, run.startedAt) }
        val conversations = rawConversations.map { conversation ->
            sanitizeImportedConversation(
                ChatEntity(
                    id = conversation.id,
                    title = conversation.title,
                    lastUpdated = conversation.lastUpdated,
                    createdAt = conversation.createdAt ?: minOf(conversation.lastUpdated,
                        earliestRunTimes[conversation.id] ?: conversation.lastUpdated),
                    isPinned = conversation.isPinned,
                    parentConversationId = conversation.parentConversationId,
                    subagentResultJson = conversation.subagentResultJson,
                    subagentResultId = conversation.subagentResultId,
                    subagentResultStatus = conversation.subagentResultStatus,
                    // Restored work is dormant and must not trigger fresh paid generations.
                    subagentDeliveredResultId = conversation.subagentResultId,
                    goalJson = com.newoether.agora.model.PlanGoal.decode(conversation.goalJson)?.encode(),
                    todoJson = com.newoether.agora.model.ConversationTodo.encode(
                        com.newoether.agora.model.ConversationTodo.decode(conversation.todoJson),
                    ),
                    selectedBranchesJson = conversation.selectedBranchesJson,
                    systemPromptId = resolveSystemPromptId(conversation.systemPromptId),
                    modelId = conversation.modelId,
                    taskId = conversation.taskId,
                    origin = conversation.origin,
                    graduated = conversation.graduated,
                    draftText = conversation.draftText,
                    draftAttachments = mediaRestorer.restoreDraftAttachments(
                        conversation.draftAttachments,
                        restoredMedia,
                    ),
                    selectedRunBranchesJson = conversation.selectedRunBranchesJson,
                    // Unread is durable on one device, but it is not user content and must never
                    // become a false cross-device notification after restore.
                    hasUnreadGeneration = false,
                ),
                availableTaskIds,
            )
        }
        val availableConversationIds = if (strategy == ImportStrategy.MERGE) {
            chatDao.getAllConversationIds().toMutableSet()
        } else {
            mutableSetOf()
        }.apply { addAll(conversations.map { it.id }) }
        validateSubagentArchiveOwners(conversations, availableConversationIds, chatDao::getConversation)

        val availableRawRuns = rawRuns.filter {
            it.conversationId in availableConversationIds
        }
        val sourceRunIdsWereUnique =
            availableRawRuns.map { it.id }.distinct().size == availableRawRuns.size
        val runs = NativeRunArchivePolicy.orderByParent(
            availableRawRuns.map { NativeRunArchivePolicy.terminalize(it.toArchivedSnapshot()) }
        )

        val loops = rawLoops
            .filter { it.conversationId in availableConversationIds }
            .map { loop ->
                sanitizeImportedLoop(LoopEntity(
                    conversationId = loop.conversationId,
                    intervalMs = loop.intervalMs,
                    prompt = loop.prompt,
                    nextFireAt = loop.nextFireAt,
                    cycleCount = loop.cycleCount,
                    maxCycles = loop.maxCycles,
                    active = loop.active,
                    revision = loop.revision,
                ))
            }
        return ConversationGraphHeaders(
            tasks = tasks,
            conversations = conversations,
            runs = runs,
            sourceRunIdsWereUnique = sourceRunIdsWereUnique,
            loops = loops,
            availableConversationIds = availableConversationIds,
            conversationSettings = rawConversations.mapNotNull { conversation ->
                conversation.conversationSettings?.let { conversation.id to it }
            }.toMap(),
        )
    }

    private fun NativeExportMessageEntity.toMessageEntity(
        restoredMedia: RestoredMedia,
        assignment: PlannedMessageAssignment,
        recoveredRunIds: Set<String>,
        archiveVersion: Int,
    ): MessageEntity {
        val parsedParticipant = try {
            Participant.valueOf(participant)
        } catch (_: Exception) {
            Participant.MODEL
        }
        val parsedStatus = try {
            MessageStatus.valueOf(status)
        } catch (_: Exception) {
            MessageStatus.SUCCESS
        }
        val oldToNewImageIndex = mutableMapOf<Int, Int>()
        val legacyImagePaths = restoredMedia.legacyImagesByMessage[id].orEmpty().toSortedMap()
        val restoredImages = if (archiveVersion >= 4) {
            images.mapIndexed { index, entry ->
                oldToNewImageIndex[index] = index
                restoredMedia.archiveFiles[entry]?.absolutePath.orEmpty()
            }
        } else {
            legacyImagePaths.entries.mapIndexed { index, (oldIndex, path) ->
                oldToNewImageIndex[oldIndex] = index
                path
            }
        }
        return MessageEntity(
            id = id,
            conversationId = conversationId,
            parentId = parentId,
            text = text,
            images = restoredImages,
            thoughts = thoughts,
            thoughtTitle = thoughtTitle,
            tokenCount = tokenCount,
            inputTokenCount = inputTokenCount,
            cachedInputTokenCount = cachedInputTokenCount,
            cacheWriteInputTokenCount = cacheWriteInputTokenCount,
            uncachedInputTokenCount = uncachedInputTokenCount,
            outputTokenCount = outputTokenCount,
            reasoningTokenCount = reasoningTokenCount,
            generationDurationMs = generationDurationMs?.takeIf { it > 0 },
            responseDetailsJson = com.newoether.agora.model.ResponseDetails.decode(responseDetailsJson)?.encode(),
            status = if (
                assignment.runId in recoveredRunIds &&
                parsedParticipant == Participant.MODEL &&
                parsedStatus in setOf(
                    MessageStatus.SENDING,
                    MessageStatus.THINKING,
                    MessageStatus.TOOL_CALLING,
                    MessageStatus.TRANSCRIBING,
                )
            ) MessageStatus.STOPPED else parsedStatus,
            participant = parsedParticipant,
            timestamp = timestamp,
            thoughtTimeMs = thoughtTimeMs,
            modelName = modelName,
            toolCallJson = NativeBackupMediaPolicy.restoreToolImagePaths(
                raw = toolCallJson,
                archiveVersion = archiveVersion,
                restoredPathForArchiveEntry = { entry ->
                    restoredMedia.archiveFiles[entry]?.absolutePath
                },
            ),
            attachmentMeta = NativeBackupMediaPolicy.restoreAttachmentMeta(
                raw = attachmentMeta,
                archiveVersion = archiveVersion,
                oldToNewImageIndex = oldToNewImageIndex,
                legacyVideoUris = restoredMedia.legacyVideosByMessage[id].orEmpty(),
                restoredUriForArchiveEntry = { entry ->
                    restoredMedia.archiveFiles[entry]?.uri
                },
                restoredPathForArchiveEntry = { entry ->
                    restoredMedia.archiveFiles[entry]?.absolutePath
                },
                originalImageSources = images,
                legacyImagePaths = legacyImagePaths,
            ),
            runId = assignment.runId,
            runSequence = assignment.runSequence,
            consumedAtPass = assignment.consumedAtPass,
            sourceJson = MessageSource.sanitizeImported(sourceJson, parsedParticipant),
            planSnapshotJson = planSnapshotJson?.let {
                com.newoether.agora.model.PlanSnapshot.decode(it).encode()
            },
        )
    }

    /** Decodes one message after the other. The messages of a large backup do not fit into memory together. */
    private suspend fun <T> readMessages(
        graphSource: NativeConversationGraphSource,
        onRead: (Float) -> Unit = {},
        read: suspend (Sequence<NativeExportMessageEntity>) -> T,
    ): T {
        // With many messages this takes minutes, so it can be cancelled on the way.
        val import = kotlinx.coroutines.currentCoroutineContext()
        graphSource.openMessages { part -> import.ensureActive(); onRead(part) }?.let { stream ->
            return stream.use {
                @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
                read(importJson.decodeToSequence(it, DecodeSequenceMode.ARRAY_WRAPPED))
            }
        }
        // An older backup has everything in one file.
        val stream = graphSource.open(NativeConversationGraphSource.Part.MESSAGES)
        return JsonReader(InputStreamReader(stream, Charsets.UTF_8)).use { reader ->
            read(sequence {
                reader.beginObject()
                while (reader.hasNext()) {
                    if (reader.nextName() != "messages") {
                        reader.skipValue()
                        continue
                    }
                    reader.beginArray()
                    while (reader.hasNext()) yield(importJson.decodeFromJsonElement(importJson.readNativeGraphValue(reader)))
                    reader.endArray()
                }
                reader.endObject()
            })
        }
    }

    private suspend fun prepareMessagesFromGraph(
        messages: Sequence<NativeExportMessageEntity>,
        write: (MessageEntity) -> Unit,
        availableConversationIds: Set<String>,
        restoredMedia: RestoredMedia,
        assignments: Map<String, PlannedMessageAssignment>,
        recoveredRunIds: Set<String>,
        deletedMessageIds: Set<String>,
        messageParentOverrides: Map<String, String>,
        archiveVersion: Int,
    ) {
        for (exported in messages) {
            if (exported.conversationId in availableConversationIds) {
                if (exported.id in deletedMessageIds) continue
                var message = exported.toMessageEntity(
                        restoredMedia,
                        checkNotNull(assignments[exported.id]) {
                            "Message ${exported.id} has no planned Run assignment"
                        },
                        recoveredRunIds,
                        archiveVersion,
                    )
                messageParentOverrides[exported.id]?.let { repairedParentId ->
                    message = message.copy(parentId = repairedParentId)
                }
                kotlinx.coroutines.currentCoroutineContext().ensureActive()
                write(message)
            }
        }
    }

    private fun planNativeRunGraph(
        messages: Sequence<NativeExportMessageEntity>,
        headers: ConversationGraphHeaders,
    ): PlannedNativeRunGraph {
        val messagesByConversation = mutableMapOf<String, MutableList<LegacyMessageRecord>>()
        val repairMessagesByConversation =
            mutableMapOf<String, MutableList<V17MessageRecord>>()
        val archivedOwnership = mutableListOf<ArchivedMessageRunOwnership>()
        for (exported in messages) {
            if (exported.conversationId in headers.availableConversationIds) {
                val participant = try {
                    Participant.valueOf(exported.participant)
                } catch (_: Exception) {
                    Participant.MODEL
                }
                val status = try {
                    MessageStatus.valueOf(exported.status)
                } catch (_: Exception) {
                    MessageStatus.SUCCESS
                }
                archivedOwnership += ArchivedMessageRunOwnership(
                    messageId = exported.id,
                    conversationId = exported.conversationId,
                    runId = exported.runId,
                    runSequence = exported.runSequence,
                    consumedAtPass = exported.consumedAtPass,
                )
                messagesByConversation.getOrPut(exported.conversationId) { mutableListOf() }
                    .add(
                        LegacyMessageRecord(
                            id = exported.id,
                            parentId = exported.parentId,
                            participant = participant,
                            status = status,
                            timestamp = exported.timestamp,
                        )
                    )
                val runId = exported.runId
                val runSequence = exported.runSequence
                if (runId != null && runSequence != null) {
                    repairMessagesByConversation
                        .getOrPut(exported.conversationId) { mutableListOf() }
                        .add(
                            V17MessageRecord(
                                id = exported.id,
                                parentId = exported.parentId,
                                participant = participant,
                                timestamp = exported.timestamp,
                                runId = runId,
                                runSequence = runSequence,
                                inputFingerprint = if (participant == Participant.USER) {
                                    regenerationInputFingerprint(
                                        exported.text,
                                        exported.images.size,
                                        exported.attachmentMeta,
                                    )
                                } else {
                                    ""
                                },
                            )
                        )
                }
            }
        }

        val archiveOwnershipIsComplete = NativeRunArchivePolicy.hasCompleteOwnership(
            runs = headers.runs,
            ownership = archivedOwnership,
            sourceRunIdsWereUnique = headers.sourceRunIdsWereUnique,
        )
        if (archiveOwnershipIsComplete) {
            val runsByConversation = headers.runs.groupBy { it.conversationId }
            val conversationsById = headers.conversations.associateBy { it.id }
            val runParentUpdates = mutableMapOf<String, String>()
            val deletedMessageIds = mutableSetOf<String>()
            val messageParentOverrides = mutableMapOf<String, String>()
            val runSequenceOverrides = mutableMapOf<String, Long>()
            val messageSelectionOverrides =
                mutableMapOf<String, Map<String?, String>>()
            val runSelectionOverrides =
                mutableMapOf<String, Map<String?, String>>()

            for (conversationId in headers.availableConversationIds) {
                val conversation = conversationsById[conversationId] ?: continue
                val repair = RegenerationTreeRepairPlanner.plan(
                    runs = runsByConversation[conversationId].orEmpty().map {
                        V17RunRecord(it.id, it.parentRunId, it.startedAt)
                    },
                    messages = repairMessagesByConversation[conversationId].orEmpty(),
                    messageSelections = decodeStoredSelections(conversation.selectedBranchesJson),
                    runSelections = decodeStoredSelections(conversation.selectedRunBranchesJson),
                )
                if (repair.inferredRunIds.isEmpty()) continue
                runParentUpdates += repair.runParentUpdates
                deletedMessageIds += repair.deletedMessageIds
                messageParentOverrides += repair.messageParentUpdates
                runSequenceOverrides += repair.runSequenceUpdates
                messageSelectionOverrides[conversationId] = repair.messageSelections
                runSelectionOverrides[conversationId] = repair.runSelections
            }

            val repairedRuns = NativeRunArchivePolicy.orderByParent(
                headers.runs.map { run ->
                    runParentUpdates[run.id]?.let { parentRunId ->
                        run.copy(
                            parentRunId = parentRunId,
                            legacyAmbiguous = true,
                        )
                    } ?: run
                }
            )
            val assignments = archivedOwnership
                .asSequence()
                .filter { it.messageId !in deletedMessageIds }
                .associate { ownership ->
                ownership.messageId to PlannedMessageAssignment(
                    messageId = ownership.messageId,
                    runId = checkNotNull(ownership.runId),
                    runSequence = runSequenceOverrides[ownership.messageId]
                        ?: checkNotNull(ownership.runSequence),
                    consumedAtPass = ownership.consumedAtPass,
                )
            }
            return PlannedNativeRunGraph(
                runs = repairedRuns,
                assignments = assignments,
                recoveredRunIds = repairedRuns
                    .filter { it.endReason == RunEndReason.PROCESS_RECOVERED }
                    .mapTo(mutableSetOf()) { it.id },
                legacyRunSelections = runSelectionOverrides,
                messageSelectionOverrides = messageSelectionOverrides,
                deletedMessageIds = deletedMessageIds,
                messageParentOverrides = messageParentOverrides,
            )
        }

        val runs = mutableListOf<RunEntity>()
        val assignments = mutableMapOf<String, PlannedMessageAssignment>()
        val legacyRunSelections = mutableMapOf<String, Map<String?, String>>()
        val conversationsById = headers.conversations.associateBy { it.id }
        for (conversation in headers.conversations) {
            val conversationId = conversation.id
            val messages = messagesByConversation[conversationId].orEmpty()
            val plan = LegacyRunBackfillPlanner.plan(conversationId, messages)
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
            plan.assignments.forEach { assignments[it.messageId] = it }
            val messageSelections = conversationsById[conversationId]
                ?.selectedBranchesJson
                ?.let { raw ->
                    runCatching {
                        importJson.decodeFromString<Map<String, String>>(raw)
                            .mapKeys { if (it.key == "null") null else it.key }
                    }.getOrDefault(emptyMap())
                }
                .orEmpty()
            legacyRunSelections[conversationId] = LegacyRunBackfillPlanner.selectedRunBranches(
                messages,
                plan,
                messageSelections,
            )
        }
        return PlannedNativeRunGraph(
            runs = NativeRunArchivePolicy.orderByParent(runs),
            assignments = assignments,
            legacyRunSelections = legacyRunSelections,
        )
    }

    suspend fun importConversationGraph(
        graphSource: NativeConversationGraphSource,
        strategy: ImportStrategy,
        headers: ConversationGraphHeaders,
        restoredMedia: RestoredMedia,
        archiveVersion: Int,
        semanticSnapshot: SemanticModelSnapshot,
        syncTarget: Pair<String, Long?>? = null,
        /** Per chat that exists already: whether the backup (true) or this phone (false) has the newer version. */
        newer: Map<String, Boolean> = emptyMap(),
        /** Gets the time of change of each imported chat. */
        onImported: (Map<String, Long>) -> Unit = {},
        onProgress: (Float) -> Unit = {},
    ): String {
        val plannedRunGraph = readMessages(graphSource, { onProgress(PROGRESS_PLANNED * it) }) { messages ->
            planNativeRunGraph(messages, headers)
        }
        onProgress(PROGRESS_PLANNED)
        val importedConversationIds = headers.conversations.mapTo(mutableSetOf()) { it.id }
        val importedSettings = headers.conversationSettings.filterKeys { it in importedConversationIds && newer[it] != false }
        val settingsTransfer = ConversationSettingsImportTransferEntity(
            transferId = UUID.randomUUID().toString(),
            settingsJson = importJson.encodeToString(importedSettings),
            mode = if (strategy == ImportStrategy.REPLACE) {
                ConversationSettingsImportTransferEntity.MODE_REPLACE
            } else {
                ConversationSettingsImportTransferEntity.MODE_MERGE
            },
        )
        val conversations = headers.conversations.map { conversation ->
            conversation.copy(
                selectedBranchesJson = plannedRunGraph.messageSelectionOverrides[conversation.id]
                    ?.let(::encodeStoredSelections) ?: conversation.selectedBranchesJson,
                selectedRunBranchesJson = plannedRunGraph.legacyRunSelections[conversation.id]
                    ?.let(::encodeStoredSelections) ?: conversation.selectedRunBranchesJson,
            )
        }
        val changedAt = mutableMapOf<String, Long>()
        var preparedCount = 0
        graphSource.withPreparedMessages(
            prepare = { write ->
                readMessages(graphSource, { onProgress(PROGRESS_PLANNED + (PROGRESS_PREPARED - PROGRESS_PLANNED) * it) }) { messages ->
                    prepareMessagesFromGraph(
                        messages,
                        { message -> preparedCount++; write(message) },
                        headers.availableConversationIds, restoredMedia,
                        plannedRunGraph.assignments, plannedRunGraph.recoveredRunIds,
                        plannedRunGraph.deletedMessageIds, plannedRunGraph.messageParentOverrides,
                        archiveVersion,
                    )
                }
            },
        ) { prepared ->
            onProgress(PROGRESS_PREPARED)
            var writtenCount = 0
            val at = System.currentTimeMillis()
            var writingFrom = PROGRESS_PREPARED
            keepingFirstError { failing -> database.withSemanticGraphMutation(
                snapshot = semanticSnapshot,
                clearMessageIds = plannedRunGraph.assignments.keys,
                clearAllEmbeddings = strategy == ImportStrategy.REPLACE,
                updatedAt = at,
            ) { failing { ImportDatabaseCache.use(database, databaseCacheKib()) {
                if (strategy == ImportStrategy.REPLACE) {
                    val old = chatDao.countMessageRows()
                    var deleted = 0
                    while (chatDao.deleteSomeEmbeddingRows() > 0) kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    while (deleted < old) {
                        kotlinx.coroutines.currentCoroutineContext().ensureActive()
                        val count = chatDao.deleteSomeMessageRows()
                        if (count == 0) break
                        deleted += count
                        onProgress(PROGRESS_PREPARED + (PROGRESS_DELETED - PROGRESS_PREPARED) * (deleted.toFloat() / old).coerceAtMost(1f))
                    }
                    if (old > 0) writingFrom = PROGRESS_DELETED
                    chatDao.deleteAllLoops()
                    chatDao.deleteAllConversations()
                    chatDao.deleteAllTasks()
                }
                var draftOwner: ChatEntity? = null
                if (syncTarget != null) {
                    val (id, expected) = syncTarget
                    check(conversations.map { it.id } == listOf(id) && headers.tasks.isEmpty()) {
                        "NOIR returned a graph outside the linked conversation."
                    }
                    check(chatDao.getConversation(id)?.dataChangedAt == expected && chatDao.getLiveRun(id) == null) {
                        "The Android conversation changed while sync was preparing. Both copies were kept."
                    }
                    check(conversations.single().parentConversationId == null &&
                        plannedRunGraph.runs.all { it.conversationId == id } &&
                        headers.loops.all { it.conversationId == id }) {
                        "The NOIR archive refers to records outside the linked conversation."
                    }
                    check(plannedRunGraph.runs.none { run ->
                        chatDao.getRun(run.id)?.conversationId?.let { it != id } == true
                    }) { "A NOIR run ID belongs to another Android conversation." }
                    if (expected != null) {
                        check(chatDao.getSubagentIds(id).isEmpty()) { "This chat has local child conversations." }
                        draftOwner = chatDao.getConversation(id)
                        chatDao.deleteConversation(id)
                    }
                }
                headers.tasks.forEach { chatDao.upsertTask(it) }
                conversations.forEach { imported ->
                    // Without it the next incremental backup would take the chat for unchanged.
                    val here = chatDao.getConversation(imported.id)
                    val previous = here?.dataChangedAt ?: draftOwner?.dataChangedAt ?: 0L
                    // The title and all else about the chat comes from the newer version. Messages come from both.
                    val latest = here?.takeIf { newer[imported.id] == false }
                        ?.let { it.copy(lastUpdated = maxOf(it.lastUpdated, imported.lastUpdated)) } ?: imported
                    val conversation = latest.copy(dataChangedAt = maxOf(previous + 1, at))
                    // An unsent draft belongs to this device and outlives a synced update.
                    val draft = draftOwner
                    chatDao.upsertConversation(
                        if (draft == null) conversation else conversation.copy(
                            draftText = draft.draftText, draftAttachments = draft.draftAttachments,
                        ),
                    )
                }
                chatDao.insertMissingRuns(plannedRunGraph.runs)
                for (batch in prepared.chunked(IMPORT_MESSAGE_BATCH_SIZE)) {
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    if (syncTarget != null) {
                        check(batch.all { it.conversationId == syncTarget.first } &&
                            chatDao.findExistingMessageIds(batch.map { it.id }).isEmpty()) {
                            "A NOIR message ID belongs to another conversation."
                        }
                    }
                    val existingIds = if (strategy == ImportStrategy.MERGE && syncTarget == null) {
                        chatDao.findExistingMessageIds(batch.map { it.id }).toSet()
                    } else emptySet()
                    chatDao.upsertMessages(batch.filter {
                        it.id !in existingIds || newer[it.conversationId] ?: it.images.isNotEmpty()
                    })
                    writtenCount += batch.size
                    onProgress(
                        writingFrom + (PROGRESS_WRITTEN - writingFrom) *
                            (writtenCount.toFloat() / preparedCount.coerceAtLeast(1)).coerceAtMost(1f),
                    )
                }
                headers.loops.forEach { if (newer[it.conversationId] != false) chatDao.upsertLoop(it) }
                importedSettings.keys.forEach { conversationId ->
                    chatDao.deleteConversationSettingsTransfer(conversationId)
                }
                chatDao.upsertConversationSettingsImportTransfer(settingsTransfer)
                conversations.forEach { chat -> chatDao.getConversation(chat.id)?.let { changedAt[chat.id] = it.dataChangedAt } }
                MaintenanceDebtEntity.RECONCILE_KINDS.forEach { kind ->
                    database.maintenanceDebtDao().enqueue(
                        kind,
                        MaintenanceDebtEntity.RECONCILE_IDENTITY,
                        at,
                    )
                }
            } } } }
        }
        onImported(changedAt)
        scheduleMaintenance()
        onProgress(1f)
        return settingsTransfer.transferId
    }
}
