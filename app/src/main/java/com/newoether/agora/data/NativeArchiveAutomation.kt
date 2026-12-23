package com.newoether.agora.data

import com.newoether.agora.automation.LoopPolicy
import kotlinx.serialization.Serializable

@Serializable
internal data class NativeArchiveRun(
    val id: String,
    val conversationId: String,
    val parentRunId: String? = null,
    val status: String = "COMPLETED",
    val startedAt: Long,
    val lastCheckpointAt: Long,
    val stopRequestedAt: Long? = null,
    val endedAt: Long? = null,
    val endReason: String? = null,
    val currentPass: Int = 0,
    val legacyAmbiguous: Boolean = false,
)

@Serializable
internal data class NativeArchiveTask(
    val id: String,
    val name: String,
    val prompt: String,
    val systemPrompt: String? = null,
    val systemPromptId: String? = null,
    val modelId: String? = null,
    val cronExpr: String,
    /** One-shot fire instant; null for a recurring (cron) task. */
    val runAt: Long? = null,
    /** Informational only; import always clears this device-local schedule epoch. */
    val nextRunAt: Long = 0L,
    val enabled: Boolean = true,
    val createdAt: Long,
    val lastRunAt: Long? = null,
    val backupModels: String? = null,
)

@Serializable
internal data class NativeArchiveLoop(
    val conversationId: String,
    val intervalMs: Long,
    val prompt: String? = null,
    val nextFireAt: Long = 0L,
    val cycleCount: Int = 0,
    /** Nullable so an explicit null from an early v2 backup can be decoded and normalized. */
    val maxCycles: Int? = LoopPolicy.DEFAULT_MAX_CYCLES,
    val active: Boolean = true,
    val revision: Long = 0L
)

internal fun NativeArchiveRun.toArchivedSnapshot() = ArchivedRunSnapshot(
    id = id,
    conversationId = conversationId,
    parentRunId = parentRunId,
    status = status,
    startedAt = startedAt,
    lastCheckpointAt = lastCheckpointAt,
    stopRequestedAt = stopRequestedAt,
    endedAt = endedAt,
    endReason = endReason,
    currentPass = currentPass,
    legacyAmbiguous = legacyAmbiguous,
)
