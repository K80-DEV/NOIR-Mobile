package com.newoether.agora.automation

import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.Participant
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Why a long task waits for the user. */
enum class LongTaskWait { BLOCKED, IDLE, STEPS, HOURS, MODEL, STOPPED }

/**
 * Work that goes on step after step until the AI says that it is finished.
 *
 * The timer of the chat's Loop starts the steps. This is everything that a Loop does not know:
 * the goal, the AI's notes, and when to stop asking the model.
 */
@Serializable
data class LongTask(
    val conversationId: String,
    val goal: String,
    val notes: String = "",
    val started: Long,
    /** 0: whenever it is finished. */
    val ends: Long,
    /** 0: as many as it takes. */
    val steps: Int,
    /** 0: as long as it takes. */
    val hours: Int,
    val fails: Int = 0,
    val idle: Int = 0,
    /** Null while it works. */
    val waits: LongTaskWait? = null,
    val why: String = "",
)

/** What a finished step was like. */
data class LongStep(
    val answered: Boolean,
    val usedTools: Boolean = false,
    /** The user pressed Stop. */
    val stopped: Boolean = false,
    val error: String = "",
)

class LongTasks(
    private val file: File,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Tells the user that a task is finished or waits. The flag is true if it is finished. */
    private val report: (LongTask, Boolean) -> Unit = { _, _ -> },
) {
    private class Said(val status: String, val text: String, val noted: Boolean, val waitMs: Long)

    private val mutex = Mutex()
    private val said = ConcurrentHashMap<String, Said>()
    private val stepText = ConcurrentHashMap<String, String>()
    private val _tasks = MutableStateFlow(read())
    val tasks: StateFlow<Map<String, LongTask>> = _tasks.asStateFlow()

    /** An app update waits for a quiet moment. Tasks older than a day leave one between two steps. */
    @Volatile var updateWaitsSince: Long? = null

    fun of(conversationId: String?): LongTask? = conversationId?.let { _tasks.value[it] }

    /** The task that may begin its next step, or null. */
    fun working(conversationId: String?): LongTask? = of(conversationId)?.takeIf { it.waits == null }

    /** True while a task works that began less than a day ago. */
    val holdsUpdates: Boolean
        get() = _tasks.value.values.any { it.waits == null && clock() - it.started < DAY_MS }

    suspend fun open(conversationId: String, goal: String, notes: String, steps: Int, hours: Int): LongTask {
        val now = clock()
        val task = LongTask(conversationId, goal.trim(), notes.trim().take(NOTES_CHARS), now, endOf(now, hours), steps, hours)
        change(conversationId) { task }
        return task
    }

    suspend fun reopen(conversationId: String): LongTask? {
        val now = clock()
        return change(conversationId) {
            it?.copy(started = now, ends = endOf(now, it.hours), fails = 0, idle = 0, waits = null, why = "")
        }
    }

    private fun endOf(now: Long, hours: Int) = if (hours == 0) 0L else now + hours * HOUR_MS

    suspend fun drop(conversationId: String) {
        said.remove(conversationId)
        if (of(conversationId) != null) change(conversationId) { null }
    }

    suspend fun pause(conversationId: String, wait: LongTaskWait, why: String, tell: Boolean = true) {
        val task = change(conversationId) { it?.copy(waits = wait, why = why.take(WHY_CHARS)) } ?: return
        if (tell) report(task, false)
    }

    /** What the AI reports with the `long_task` tool. */
    suspend fun note(conversationId: String, status: String, text: String, waitMinutes: Double?): Boolean {
        val before = working(conversationId) ?: return false
        if (text.isNotBlank()) change(conversationId) { it?.copy(notes = text) }
        val earlier = said[conversationId]
        said[conversationId] = Said(
            status, text, noted = text.isNotBlank() && text != before.notes || earlier?.noted == true,
            waitMs = waitMinutes?.takeIf { status == WORKING && it > 0 }?.coerceAtMost(MAX_WAIT_MINUTES)?.times(60_000)?.toLong() ?: 0,
        )
        return true
    }

    /** Begins a step and returns the message that stands for it in the chat. */
    fun begin(task: LongTask, step: Int, mostSteps: Int): String {
        said.remove(task.conversationId)
        stepText[task.conversationId] = instructions(task, step, mostSteps)
        return "$MARK$step]\n\n" + if (step == 1) task.goal else "Go on."
    }

    fun end(conversationId: String) { stepText.remove(conversationId) }

    /** The time of the next step, or null if no step follows. */
    suspend fun after(conversationId: String, step: Int, mostSteps: Int, result: LongStep): Long? {
        val report = said.remove(conversationId)
        val task = working(conversationId) ?: return null
        val now = clock()
        // A step that did something before it failed was not for nothing.
        val fails = if (result.answered) 0 else if (result.usedTools) 1 else task.fails + 1
        val idle = when {
            !result.answered || result.usedTools || report?.noted == true || (report?.waitMs ?: 0) > 0 -> 0
            else -> task.idle + 1
        }
        change(conversationId) { it?.copy(fails = fails, idle = idle) }
        when {
            report?.status == DONE -> {
                change(conversationId) { null }
                this.report(task.copy(why = report.text.take(WHY_CHARS)), true)
            }
            report?.status == BLOCKED -> pause(conversationId, LongTaskWait.BLOCKED, report.text)
            // Whoever stopped the step knows it already.
            result.stopped -> pause(conversationId, LongTaskWait.STOPPED, "", tell = false)
            fails > RETRY_MINUTES.size -> pause(conversationId, LongTaskWait.MODEL, result.error)
            idle >= IDLE_STEPS -> pause(conversationId, LongTaskWait.IDLE, "")
            step >= mostSteps -> pause(conversationId, LongTaskWait.STEPS, "")
            task.ends > 0 && now >= task.ends -> pause(conversationId, LongTaskWait.HOURS, "")
            fails > 0 -> return now + RETRY_MINUTES[fails - 1] * 60_000L
            now - task.started >= DAY_MS && updateWaitsSince?.let { now - it in 0..HOUR_MS / 2 } == true -> return now + UPDATE_GAP_MS
            else -> return now + maxOf(report?.waitMs ?: 0L, GAP_MS)
        }
        return null
    }

    /**
     * Adds the goal, the notes and the rules to the message of the running step. The chat keeps only
     * the short message. The text stays the same during a step, so a provider can reuse its cache.
     */
    fun addTo(conversationId: String, messages: List<ChatMessage>): List<ChatMessage> {
        val text = stepText[conversationId] ?: return messages
        val at = messages.indexOfLast { it.participant == Participant.USER && it.text.startsWith(MARK) }
        if (at < 0) return messages
        return messages.toMutableList().also { it[at] = it[at].copy(text = it[at].text + "\n\n" + text) }
    }

    private fun instructions(task: LongTask, step: Int, mostSteps: Int): String {
        val minutes = ((task.ends - clock()) / 60_000).coerceAtLeast(0)
        val left = if (task.ends == 0L) "" else if (minutes >= 120) "; ${minutes / 60} hours left" else "; $minutes minutes left"
        val most = if (task.steps == 0) "" else " of at most $mostSteps"
        return """
            [NOIR: This is step $step$most of a long task$left. You work alone, the user may be away. After your answer the next step starts by itself, so you do not have to finish now. A full answer or a full chat does not end the task: NOIR goes on by itself. Never stop or ask to go on because of a length, token or output limit.
            - Work on the task with your tools. Do not only announce what you will do.
            - Call long_task with status "working" and your notes whenever something is finished, and before a step gets long: what is done, what is left, where files are, what did not work. Older parts of this chat may be missing later; the notes are always there.
            - Call long_task with status "done" only when everything is finished and you have checked it. Then write the result for the user.
            - Call long_task with status "blocked" if only the user can help, and say what you need.
            - If you have to wait for something, call it with status "working" and wait_minutes.
            The task:
        """.trimIndent() + "\n${task.goal}\n\nYour notes so far:\n${task.notes.ifBlank { "(none yet)" }}]"
    }

    private suspend fun change(conversationId: String, edit: (LongTask?) -> LongTask?): LongTask? = mutex.withLock {
        val next = edit(_tasks.value[conversationId])
        val all = if (next == null) _tasks.value - conversationId else _tasks.value + (conversationId to next)
        if (all != _tasks.value) {
            _tasks.value = all
            withContext(Dispatchers.IO) {
                val fresh = File(file.path + ".new")
                fresh.writeText(json.encodeToString(all.values.toList()))
                check(fresh.renameTo(file)) { "Cannot save the long tasks" }
            }
        }
        next
    }

    private fun read(): Map<String, LongTask> = try {
        if (file.exists()) json.decodeFromString<List<LongTask>>(file.readText()).associateBy { it.conversationId } else emptyMap()
    } catch (error: Exception) {
        DebugLog.e("LongTasks", "Cannot read the long tasks", error)
        emptyMap()
    }

    companion object {
        /** The tasks of the running app, for everything that builds a request. */
        @Volatile var shared: LongTasks? = null

        const val WORKING = "working"
        const val DONE = "done"
        const val BLOCKED = "blocked"

        const val MOST_STEPS = 1000
        const val MOST_HOURS = 720
        const val AT_ONCE = 5
        const val GOAL_CHARS = 20_000
        const val NOTES_CHARS = 40_000

        /** If Android ends the app during a step, the next one begins after this time. */
        const val RESERVE_MS = 15 * 60_000L
        internal const val BUSY_MS = 30_000L
        internal const val GAP_MS = 3_000L
        internal val RETRY_MINUTES = intArrayOf(1, 5, 15, 30, 60)
        internal const val IDLE_STEPS = 3
        private const val UPDATE_GAP_MS = 10 * 60_000L
        private const val HOUR_MS = 3_600_000L
        private const val DAY_MS = 24 * HOUR_MS
        private const val MAX_WAIT_MINUTES = 7 * 1440.0
        private const val WHY_CHARS = 1000
        private const val MARK = "[Long task \u00b7 step "
        private val json = Json { ignoreUnknownKeys = true }
    }
}
