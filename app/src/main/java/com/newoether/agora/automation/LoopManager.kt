package com.newoether.agora.automation

import android.content.Context
import com.newoether.agora.data.local.LoopEntity
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.data.repository.TaskRepository
import com.newoether.agora.model.MessageStatus
import com.newoether.agora.service.LoopWorker
import com.newoether.agora.util.Constants
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * App-scoped owner of persistent per-conversation Loops.
 *
 * [AutomationScheduler] observes the Room loop flow and owns alarm scheduling. A [LoopWorker]
 * executes exactly one fired cycle, then this manager advances persistent state; that Room write
 * causes the scheduler to arm the next alarm. Configuration changes increment
 * [LoopEntity.revision], so a turn already in flight can never overwrite a stop/restart that
 * happened while the model was running.
 */
class LoopManager(
    private val taskRepository: TaskRepository,
    private val conversationRepository: ConversationRepository,
    private val engine: TaskExecutionEngine,
    private val cancelWork: (String) -> Unit = {},
    private val cancelAlarm: suspend (String) -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    executionCoordinator: ConversationExecutionCoordinator? = null,
    private val executionGate: AutomationExecutionGate = AutomationExecutionGate(),
    internal val longTasks: LongTasks? = null,
) {
    /** Production convenience constructor; the primary constructor stays fully JVM-testable. */
    constructor(
        context: Context,
        taskRepository: TaskRepository,
        conversationRepository: ConversationRepository,
        engine: TaskExecutionEngine,
        executionCoordinator: ConversationExecutionCoordinator,
        executionGate: AutomationExecutionGate,
    ) : this(
        taskRepository = taskRepository,
        conversationRepository = conversationRepository,
        engine = engine,
        cancelWork = { conversationId -> LoopWorker.cancel(context, conversationId) },
        executionCoordinator = executionCoordinator,
        executionGate = executionGate,
    )

    sealed interface StartResult {
        data class Started(val loop: LoopEntity) : StartResult
        data class Conflict(val existing: LoopEntity) : StartResult
        data class Invalid(val reason: String) : StartResult
        data object ConversationMissing : StartResult
    }

    enum class LongStart { STARTED, RUNS_ALREADY, TOO_MANY, NO_GOAL, NO_CHAT }

    sealed interface StopResult {
        data object Stopped : StopResult
        data object AlreadyStopped : StopResult
        data object NotFound : StopResult
    }

    sealed interface ExecutionResult {
        data object NotFound : ExecutionResult
        data object Inactive : ExecutionResult
        data class NotDue(val nextFireAt: Long) : ExecutionResult
        data class Superseded(val current: LoopEntity?) : ExecutionResult
        data class Finished(
            val generationResult: TaskExecutionEngine.Result,
            val loop: LoopEntity,
        ) : ExecutionResult
    }

    private val stateMutex = Mutex()
    // Use the SHARED coordinator when injected (production), so a Loop fire on conversation X
    // is serialized against a user Send on X. Falls back to a private instance for JVM tests
    // that don't supply one (S4: same-conversation race fix).
    private val executionCoordinator = executionCoordinator ?: ConversationExecutionCoordinator()

    private val _runningConversationIds = MutableStateFlow<Set<String>>(emptySet())
    val runningConversationIds = _runningConversationIds.asStateFlow()

    fun getLoop(conversationId: String): Flow<LoopEntity?> =
        taskRepository.getLoop(conversationId)

    fun loopForConversation(conversationId: String): Flow<LoopEntity?> = getLoop(conversationId)

    /** Cancels every queued/running occurrence and removes its alarm before graph import. */
    suspend fun cancelAllExecutionsForImport() {
        taskRepository.getAllLoopsSnapshot().forEach { loop ->
            cancelWorkBestEffort(loop.conversationId)
            runCatching { cancelAlarm(loop.conversationId) }
                .onFailure {
                    DebugLog.w(
                        "LoopManager",
                        "Failed to cancel alarm for ${loop.conversationId}",
                        it,
                    )
                }
        }
    }

    suspend fun startLoop(
        conversationId: String,
        intervalMs: Long,
        prompt: String? = null,
        maxCycles: Int = LoopPolicy.DEFAULT_MAX_CYCLES,
    ): StartResult {
        if (conversationId.isBlank()) return StartResult.Invalid("conversationId must not be blank")
        LoopPolicy.validate(intervalMs, maxCycles)?.let { return StartResult.Invalid(it) }

        return stateMutex.withLock {
            if (conversationRepository.getConversation(conversationId) == null) {
                return@withLock StartResult.ConversationMissing
            }
            val existing = taskRepository.getLoop(conversationId).first()
            if (existing?.active == true) return@withLock StartResult.Conflict(existing)

            val revision = if (existing == null) 0L else LoopPolicy.nextRevision(existing.revision)
            val loop = LoopEntity(
                conversationId = conversationId,
                intervalMs = intervalMs,
                prompt = LoopPolicy.normalizePrompt(prompt),
                nextFireAt = LoopPolicy.nextFireAt(clock(), intervalMs),
                cycleCount = 0,
                maxCycles = maxCycles,
                active = true,
                revision = revision,
            )
            taskRepository.upsertLoop(loop)
            StartResult.Started(loop)
        }
    }

    /** Starts work that goes on until the AI says that it is finished. */
    internal suspend fun startLong(conversationId: String, goal: String, steps: Int, hours: Int, notes: String = ""): LongStart {
        val tasks = checkNotNull(longTasks)
        if (goal.isBlank() || goal.length > LongTasks.GOAL_CHARS) return LongStart.NO_GOAL
        return beginLong(conversationId, tasks) { row ->
            tasks.open(conversationId, goal, notes, steps, hours)
            0 to lastOf(0, steps).also { check(row?.active != true) }
        }
    }

    /** Goes on with a long task that waits. It gets the same number of steps and hours again. */
    internal suspend fun continueLong(conversationId: String): LongStart {
        val tasks = checkNotNull(longTasks)
        if (tasks.of(conversationId) == null) return LongStart.NO_GOAL
        return beginLong(conversationId, tasks) { row ->
            val task = checkNotNull(tasks.reopen(conversationId))
            val done = row?.cycleCount ?: 0
            // The row counts all steps. After very many of them it starts at one again.
            if (done + task.steps < LoopPolicy.STORED_MAX_CYCLES) done to lastOf(done, task.steps) else 0 to lastOf(0, task.steps)
        }
    }

    /** 0 steps: until it is finished. */
    private fun lastOf(done: Int, steps: Int) = if (steps == 0) LoopPolicy.STORED_MAX_CYCLES else done + steps

    /** If the app ended at a bad moment, or a chat was replaced, a task can lack its timer. Then it waits for the user. */
    internal suspend fun repairLong() = stateMutex.withLock { repairLongHeld() }

    private suspend fun repairLongHeld() {
        val tasks = longTasks ?: return
        tasks.tasks.value.values.filter { it.waits == null }.forEach { task ->
            val id = task.conversationId
            when {
                taskRepository.getLoop(id).first()?.active == true -> Unit
                conversationRepository.getConversation(id) == null -> tasks.drop(id)
                else -> tasks.pause(id, LongTaskWait.MODEL, "", tell = false)
            }
        }
    }

    /** [open] returns the steps that are done and the last step. */
    private suspend fun beginLong(conversationId: String, tasks: LongTasks, open: suspend (LoopEntity?) -> Pair<Int, Int>): LongStart {
        if (conversationRepository.getConversation(conversationId) == null) return LongStart.NO_CHAT
        return stateMutex.withLock {
            val row = taskRepository.getLoop(conversationId).first()
            if (row?.active == true) return@withLock LongStart.RUNS_ALREADY
            repairLongHeld()
            if (tasks.tasks.value.values.count { it.waits == null && it.conversationId != conversationId } >= LongTasks.AT_ONCE) {
                return@withLock LongStart.TOO_MANY
            }
            val (done, last) = open(row)
            taskRepository.upsertLoop(
                LoopEntity(
                    conversationId = conversationId,
                    intervalMs = LongTasks.RESERVE_MS,
                    prompt = tasks.of(conversationId)?.goal,
                    nextFireAt = clock(),
                    cycleCount = done,
                    maxCycles = last,
                    active = true,
                    revision = row?.revision?.let(LoopPolicy::nextRevision) ?: 0L,
                ),
            )
            LongStart.STARTED
        }
    }

    /** An update cut off a step of a long task: the next one begins now. False if none works in this chat. */
    internal suspend fun hurryLong(conversationId: String): Boolean = stateMutex.withLock {
        val row = taskRepository.getLoop(conversationId).first()
        if (row?.active != true || longTasks?.working(conversationId) == null) return@withLock false
        taskRepository.upsertLoop(row.copy(nextFireAt = clock()))
        true
    }

    /** What the AI reports. Between two steps "done" and "blocked" count at once, otherwise when the step ends. */
    internal suspend fun noteLong(conversationId: String, status: String, text: String, waitMinutes: Double?): Boolean {
        val tasks = longTasks ?: return false
        if (!tasks.note(conversationId, status, text, waitMinutes)) return false
        if (status != LongTasks.WORKING && conversationId !in _runningConversationIds.value) {
            tasks.after(conversationId, 0, 1, LongStep(answered = true))
            stopTimer(conversationId)
        }
        return true
    }

    /** Stops a Loop, or lets a long task wait for the user, because the chat cannot go on. */
    suspend fun pauseLoop(conversationId: String) {
        val tasks = longTasks?.takeIf { it.working(conversationId) != null } ?: return stopLoop(conversationId).let { }
        tasks.pause(conversationId, LongTaskWait.MODEL, "")
        stopTimer(conversationId)
    }

    private suspend fun usedTools(modelMessageId: String?): Boolean {
        val run = modelMessageId?.let { conversationRepository.getMessage(it) }?.runId ?: return false
        return conversationRepository.getMessagesForRuns(listOf(run)).any { it.id.startsWith(Constants.TOOL_MSG_PREFIX) }
    }

    private suspend fun describe(result: TaskExecutionEngine.Result): LongStep = when (result) {
        is TaskExecutionEngine.Result.Success -> {
            LongStep(answered = true, usedTools = usedTools(result.modelMessageId))
        }
        is TaskExecutionEngine.Result.Failure -> LongStep(
            answered = false,
            usedTools = usedTools(result.modelMessageId),
            stopped = result.modelMessageId?.let { conversationRepository.getMessage(it)?.status } == MessageStatus.STOPPED,
            error = result.reason,
        )
        is TaskExecutionEngine.Result.Busy -> LongStep(answered = false, error = result.reason)
    }

    /**
     * Stops the timer, and only the timer.
     *
     * A Loop is a scheduler: its sole job is deciding *when* a cycle fires. Stopping it must
     * therefore (a) prevent all future cycles and (b) leave any generation already in flight
     * completely untouched, exactly as if the user had sent that turn by hand.
     *
     * Persisting `active=false` with a bumped revision is what actually stops the schedule: the
     * revision guard makes every in-flight and queued cycle claim fail, and AutomationScheduler
     * observes the Room write and drops the alarm.
     *
     * Cancelling WorkManager is a *separate* concern and is deliberately conditional.
     * [LoopWorker.cancel] uses `cancelAllWorkByTag`, which cannot distinguish a queued worker from
     * the one currently hosting a generation, so cancelling while a cycle runs would kill that
     * generation. When a cycle is in flight the revision bump alone is sufficient, and the running
     * worker is left to finish; the durable state already says inactive, so it schedules nothing.
     */
    suspend fun stopLoop(conversationId: String): StopResult {
        longTasks?.drop(conversationId)
        return stopTimer(conversationId)
    }

    private suspend fun stopTimer(conversationId: String): StopResult = stateMutex.withLock {
        val existing = taskRepository.getLoop(conversationId).first()
            ?: return@withLock StopResult.NotFound
        // A generation belonging to this conversation is mid-flight. Cancelling tagged work would
        // terminate it, which Stop must never do.
        val generationInFlight = conversationId in _runningConversationIds.value
        if (!existing.active) {
            // The final cycle claims itself by persisting active=false *before* generation starts,
            // so an inactive Loop can still own a queued worker. Clean it up, unless a generation
            // is currently running under that same tag.
            if (!generationInFlight) cancelWorkBestEffort(conversationId)
            return@withLock StopResult.AlreadyStopped
        }

        taskRepository.upsertLoop(
            existing.copy(
                active = false,
                revision = LoopPolicy.nextRevision(existing.revision),
            )
        )
        // Drop the worker that would host the *next* cycle. Skipped while a generation is in
        // flight because the tag cannot separate the two; the revision bump already neutralizes
        // any queued claim in that case.
        if (!generationInFlight) cancelWorkBestEffort(conversationId)
        StopResult.Stopped
    }

    private fun cancelWorkBestEffort(conversationId: String) {
        runCatching { cancelWork(conversationId) }
            .onFailure { DebugLog.w("LoopManager", "Failed to cancel work for $conversationId", it) }
    }

    /**
     * Executes at most one due cycle. Normal model failures are returned as [Finished] and count
     * as a cycle; only infrastructure exceptions escape for [com.newoether.agora.service.LoopWorker]
     * to retry. This avoids replaying a model turn that may already have been persisted.
     */
    suspend fun executeByConversationId(
        conversationId: String,
        expectedFireAt: Long = 0L,
    ): ExecutionResult = executionGate.withExecution {
        executionCoordinator.withAutomationConversationLock(conversationId) {
            executeWithAutomationGuardsHeld(conversationId, expectedFireAt)
        }
    }

    private suspend fun executeWithAutomationGuardsHeld(
        conversationId: String,
        expectedFireAt: Long,
    ): ExecutionResult {
        val snapshot = stateMutex.withLock {
            val loop = taskRepository.getLoop(conversationId).first()
                ?: return@withLock null
            if (!loop.active) return@withLock loop

            val maxCycles = loop.maxCycles ?: LoopPolicy.DEFAULT_MAX_CYCLES
            if (
                LoopPolicy.validateStored(loop.intervalMs, maxCycles) != null ||
                loop.cycleCount >= maxCycles
            ) {
                val inactive = loop.copy(
                    active = false,
                    maxCycles = maxCycles,
                    nextFireAt = 0L,
                    revision = LoopPolicy.nextRevision(loop.revision),
                )
                taskRepository.upsertLoop(inactive)
                longTasks?.takeIf { it.working(conversationId) != null }?.pause(conversationId, LongTaskWait.STEPS, "")
                return@withLock inactive
            }
            if (loop.maxCycles == null) {
                loop.copy(maxCycles = maxCycles).also { taskRepository.upsertLoop(it) }
            } else {
                loop
            }
        }

        if (snapshot == null) return ExecutionResult.NotFound
        if (!snapshot.active) return ExecutionResult.Inactive
        if (expectedFireAt > 0L && snapshot.nextFireAt != expectedFireAt) {
            return ExecutionResult.Superseded(snapshot)
        }

        val now = clock()
        if (snapshot.nextFireAt > now) {
            return ExecutionResult.NotDue(snapshot.nextFireAt)
        }

        conversationRepository.recoverConversationRuntime(conversationId)
        val conversation = conversationRepository.getConversation(conversationId)
        if (conversation == null) {
            stateMutex.withLock { taskRepository.deleteLoop(conversationId) }
            longTasks?.drop(conversationId)
            return ExecutionResult.NotFound
        }

        // Persistently claim this cycle *before* any model/tool side effect. If the process
        // dies after this write, a WorkManager retry sees a different nextFireAt/cycleCount
        // and cannot replay the same turn. The next alarm is provisionally scheduled now;
        // successful completion below moves it to one full interval after completion.
        val claimed = stateMutex.withLock {
            val latest = taskRepository.getLoop(conversationId).first()
            if (
                latest == null || !latest.active || latest.revision != snapshot.revision ||
                latest.cycleCount != snapshot.cycleCount || latest.nextFireAt != snapshot.nextFireAt
            ) {
                return@withLock null
            }
            val maxCycles = latest.maxCycles ?: LoopPolicy.DEFAULT_MAX_CYCLES
            val nextCount = latest.cycleCount + 1
            // A long task decides by itself after its last step.
            val remainsActive = nextCount < maxCycles || longTasks?.working(conversationId) != null
            latest.copy(
                maxCycles = maxCycles,
                cycleCount = nextCount,
                active = remainsActive,
                nextFireAt = if (remainsActive) {
                    LoopPolicy.nextFireAt(clock(), latest.intervalMs)
                } else {
                    0L
                },
            ).also { taskRepository.upsertLoop(it) }
        } ?: return ExecutionResult.Superseded(
            taskRepository.getLoop(conversationId).first()
        )

        _runningConversationIds.update { it + conversationId }
        val steps = longTasks?.takeIf { it.working(conversationId) != null }
        val lastStep = claimed.maxCycles ?: LoopPolicy.DEFAULT_MAX_CYCLES
        val generationResult = try {
            engine.runOnceWithAutomationGuardsHeld(
                conversationId = conversationId,
                userText = steps?.working(conversationId)?.let { steps.begin(it, claimed.cycleCount, lastStep) }
                    ?: LoopPolicy.promptForExecution(claimed.prompt),
                modelId = conversation.modelId,
                systemPromptOverride = null,
                foregroundServiceManagedExternally = true,
                precondition = {
                    val latest = taskRepository.getLoop(conversationId).first()
                    latest != null && latest.revision == claimed.revision &&
                        latest.cycleCount == claimed.cycleCount
                },
                requestKind = "loop",
            )
        } catch (e: CancellationException) {
            throw e
        } finally {
            steps?.end(conversationId)
            _runningConversationIds.update { it - conversationId }
        }
        val step = steps?.let { describe(generationResult) }

        val updated = stateMutex.withLock {
            val latest = taskRepository.getLoop(conversationId).first()
            if (
                latest == null || latest.revision != claimed.revision ||
                latest.cycleCount != claimed.cycleCount
            ) {
                return@withLock null
            }

            val next = if (steps != null && step != null && latest.active) {
                if (generationResult is TaskExecutionEngine.Result.Busy) {
                    // The user talks with the AI. The step was not taken.
                    latest.copy(cycleCount = latest.cycleCount - 1, nextFireAt = clock() + LongTasks.BUSY_MS)
                } else {
                    val at = steps.after(conversationId, latest.cycleCount, lastStep, step)
                    if (at != null) latest.copy(nextFireAt = at)
                    else latest.copy(active = false, nextFireAt = 0L, revision = LoopPolicy.nextRevision(latest.revision))
                }
            } else if (latest.active) {
                latest.copy(nextFireAt = LoopPolicy.nextFireAt(clock(), latest.intervalMs))
            } else {
                latest
            }
            if (next != latest) taskRepository.upsertLoop(next)
            next
        }

        return if (updated == null) {
            ExecutionResult.Superseded(taskRepository.getLoop(conversationId).first())
        } else {
            ExecutionResult.Finished(generationResult, updated)
        }
    }

    /**
     * Ensures a one-shot Loop alarm is never lost when infrastructure fails before a cycle can be
     * claimed. Called only after WorkManager exhausts its bounded retry budget.
     */
    suspend fun deferAfterInfrastructureFailure(conversationId: String): Boolean =
        stateMutex.withLock {
            val latest = taskRepository.getLoop(conversationId).first()
                ?: return@withLock false
            if (!latest.active) return@withLock false
            val maxCycles = latest.maxCycles ?: LoopPolicy.DEFAULT_MAX_CYCLES
            if (LoopPolicy.validateStored(latest.intervalMs, maxCycles) != null) {
                taskRepository.upsertLoop(
                    latest.copy(
                        active = false,
                        maxCycles = maxCycles,
                        nextFireAt = 0L,
                        revision = LoopPolicy.nextRevision(latest.revision),
                    )
                )
                return@withLock false
            }
            taskRepository.upsertLoop(
                latest.copy(
                    maxCycles = maxCycles,
                    nextFireAt = LoopPolicy.nextFireAt(clock(), latest.intervalMs),
                )
            )
            true
        }
}
