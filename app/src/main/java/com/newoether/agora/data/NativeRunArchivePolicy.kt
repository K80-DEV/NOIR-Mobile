package com.newoether.agora.data

import com.newoether.agora.data.local.RunEntity
import com.newoether.agora.model.RunEndReason
import com.newoether.agora.model.RunStatus

internal data class ArchivedRunSnapshot(
    val id: String,
    val conversationId: String,
    val parentRunId: String?,
    val status: String,
    val startedAt: Long,
    val lastCheckpointAt: Long,
    val stopRequestedAt: Long?,
    val endedAt: Long?,
    val endReason: String?,
    val currentPass: Int,
    val legacyAmbiguous: Boolean,
)

internal data class ArchivedMessageRunOwnership(
    val messageId: String,
    val conversationId: String,
    val runId: String?,
    val runSequence: Long?,
    val consumedAtPass: Int?,
)

/**
 * Pure validation and recovery policy for native v3 Run archives.
 *
 * An archive is either accepted as one complete Run graph or rebuilt entirely by the legacy
 * planner. Mixing trusted Run rows with synthesized message ownership would leave branch
 * selections and parent links pointing across two incompatible graphs.
 */
internal object NativeRunArchivePolicy {
    fun terminalize(snapshot: ArchivedRunSnapshot): RunEntity {
        val importedStatus = runCatching { RunStatus.valueOf(snapshot.status) }
            .getOrDefault(RunStatus.FAILED)
        val terminalStatus = if (importedStatus.isTerminal) importedStatus else RunStatus.STOPPED
        val terminalReason = if (!importedStatus.isTerminal) {
            RunEndReason.PROCESS_RECOVERED
        } else {
            runCatching { snapshot.endReason?.let(RunEndReason::valueOf) }.getOrNull()
                ?: when (terminalStatus) {
                    RunStatus.COMPLETED -> RunEndReason.MODEL_COMPLETED
                    RunStatus.STOPPED -> RunEndReason.USER_STOPPED
                    RunStatus.FAILED -> RunEndReason.PROVIDER_ERROR
                    else -> error("Terminal status expected")
                }
        }
        val checkpoint = maxOf(snapshot.startedAt, snapshot.lastCheckpointAt)
        return RunEntity(
            id = snapshot.id,
            conversationId = snapshot.conversationId,
            parentRunId = snapshot.parentRunId,
            status = terminalStatus,
            activeSlot = null,
            startedAt = snapshot.startedAt,
            lastCheckpointAt = checkpoint,
            stopRequestedAt = snapshot.stopRequestedAt,
            endedAt = maxOf(snapshot.endedAt ?: checkpoint, checkpoint),
            endReason = terminalReason,
            currentPass = snapshot.currentPass.coerceAtLeast(0),
            legacyAmbiguous = snapshot.legacyAmbiguous,
        )
    }

    fun hasCompleteOwnership(
        runs: List<RunEntity>,
        ownership: List<ArchivedMessageRunOwnership>,
        sourceRunIdsWereUnique: Boolean,
    ): Boolean {
        if (runs.isEmpty() || !sourceRunIdsWereUnique) return false
        if (ownership.map { it.messageId }.distinct().size != ownership.size) return false

        val runsById = runs.associateBy { it.id }
        val sequenceKeys = mutableSetOf<Pair<String, Long>>()
        return ownership.all { item ->
            val run = item.runId?.let(runsById::get)
            val sequence = item.runSequence
            run != null &&
                run.conversationId == item.conversationId &&
                sequence != null &&
                sequence >= 0 &&
                sequenceKeys.add(run.id to sequence)
        }
    }

    /**
     * Produces a parent-before-child insertion order. Missing parents and cycles are preserved as
     * roots marked ambiguous instead of aborting the entire import or silently dropping Runs.
     */
    fun orderByParent(rawRuns: List<RunEntity>): List<RunEntity> {
        if (rawRuns.isEmpty()) return emptyList()
        val ids = rawRuns.mapTo(mutableSetOf()) { it.id }
        val order = compareBy<RunEntity> { it.startedAt }.thenBy { it.id }
        val runs = rawRuns
            .map {
                if (it.parentRunId != null && it.parentRunId !in ids) {
                    it.copy(parentRunId = null, legacyAmbiguous = true)
                } else {
                    it
                }
            }
            .associateBy { it.id }
        val children = runs.values.filter { it.parentRunId != null }.groupBy { it.parentRunId }
        val ordered = ArrayList<RunEntity>(runs.size)
        val inserted = HashSet<String>()
        // One generation after the other. A long chat has thousands, so each Run is looked at only once.
        fun insertFrom(roots: List<RunEntity>) {
            var generation = roots
            while (generation.isNotEmpty()) {
                generation.forEach { ordered += it; inserted += it.id }
                generation = generation.flatMap { children[it.id].orEmpty() }.filter { it.id !in inserted }.sortedWith(order)
            }
        }
        insertFrom(runs.values.filter { it.parentRunId == null }.sortedWith(order))
        // Whatever is left belongs to a cycle or follows one.
        if (ordered.size < runs.size) for (run in runs.values.sortedWith(order)) {
            if (run.id !in inserted) insertFrom(listOf(run.copy(parentRunId = null, legacyAmbiguous = true)))
        }
        return ordered
    }
}
