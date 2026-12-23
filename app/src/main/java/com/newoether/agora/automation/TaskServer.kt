package com.newoether.agora.automation

import com.newoether.agora.data.local.TaskEntity

/** The server said no. With [cloudQuestion], it wants to hear first that a cloud model may take over from a local one. */
class TaskServerException(message: String, val cloudQuestion: Boolean = false) : Exception(message)

enum class TaskTurn {
    OURS,

    /** The server or another phone has this run. */
    TAKEN,
    UNREACHABLE,

    /** Nobody can tell whether the server runs the task, so the phone stays out of it. */
    SIGNED_OUT,
}

data class TaskReport(val ok: Boolean, val model: String?, val usedTools: Boolean, val result: String)

/** The NOIR server that shares its task list with this phone. */
interface TaskServer {
    /** New tasks can run there. */
    val connected: Boolean

    /** Saves the task there and returns what to remember about it. Throws [TaskServerException]. */
    suspend fun save(task: TaskEntity, cloudAllowed: Boolean): TaskLink
    suspend fun delete(task: TaskEntity)
    suspend fun run(task: TaskEntity)

    /** Asks who runs the occurrence that was due at [due] (seconds). */
    suspend fun claim(task: TaskEntity, due: Long): TaskTurn

    /** Never throws: a report that cannot be delivered is sent with the next sync. */
    suspend fun finish(task: TaskEntity, due: Long, report: TaskReport)

    /** Tells the server about a changed task of this phone, in the background. */
    fun refresh()
}
