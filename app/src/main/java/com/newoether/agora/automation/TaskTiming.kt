package com.newoether.agora.automation

import com.newoether.agora.data.local.TaskEntity
import java.time.ZoneId
import java.util.TimeZone
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Where a task runs: the values of [TaskEntity.runsOn]. */
object TaskPlace {
    const val PHONE = "phone"
    const val SERVER = "server"

    /** The phone steps in when the server did not run the task within the waiting time. */
    const val SERVER_PHONE = "server_phone"

    /** A task of another phone. It is only listed here. */
    const val OTHER_PHONE = "other_phone"
}

/** A model on the server. An empty provider is the one the account uses for chats. */
@Serializable
data class ServerModel(val provider: String = "", val model: String)

/** A shared task as the server lists it. Times are in seconds. */
@Serializable
data class ServerTask(
    val id: String = "",
    val name: String = "",
    val cron: String = "",
    val prompt: String = "",
    val enabled: Int = 1,
    @SerialName("run_at") val runAt: Double? = null,
    @SerialName("runs_on") val runsOn: String = TaskPlace.SERVER,
    @SerialName("wait_minutes") val waitMinutes: Int = 15,
    val device: String? = null,
    val model: ServerModel? = null,
    /** null = the server's list for all tasks. */
    val backups: List<ServerModel>? = null,
    @SerialName("last_ts") val lastTs: Double? = null,
    @SerialName("last_result") val lastResult: String? = null,
    @SerialName("last_model") val lastModel: String? = null,
    @SerialName("updated_at") val updatedAt: Double? = null,
    val running: Boolean = false,
)

/** [account] and [zone] belong to the server that keeps [task]. An empty account means it was not sent yet. */
@Serializable
data class TaskLink(val account: String = "", val zone: String = "", val task: ServerTask = ServerTask()) {
    fun encode(): String = json.encodeToString(this)

    internal companion object { val json = Json { ignoreUnknownKeys = true } }
}

val TaskEntity.link: TaskLink
    get() = serverJson?.let { runCatching { TaskLink.json.decodeFromString<TaskLink>(it) }.getOrNull() } ?: TaskLink()

val TaskEntity.runsOnPhone: Boolean get() = runsOn == TaskPlace.PHONE || runsOn == TaskPlace.SERVER_PHONE

/** How long the phone leaves a run to the server. */
val TaskEntity.phoneDelayMs: Long
    get() = if (runsOn == TaskPlace.SERVER_PHONE) link.task.waitMinutes.coerceIn(1, 720) * 60_000L else 0L

/** A shared task follows the clock of its server, so that both mean the same minute. */
val TaskEntity.zone: TimeZone
    get() = link.zone.takeIf { it.isNotEmpty() && runsOn != TaskPlace.PHONE }
        ?.let { name -> runCatching { TimeZone.getTimeZone(ZoneId.of(name)) }.getOrNull() } ?: TimeZone.getDefault()

/** When this phone has to act next, or null. For a task that only the server runs: when the server does. */
fun TaskEntity.nextFireAfter(now: Long): Long? {
    val delay = phoneDelayMs
    val planned = runAt ?: return CronExpression.parse(cronExpr)?.next(now - delay, zone)?.plus(delay)
    return (planned + delay).takeIf { it > now }
}

/** Names one run on both sides: the minute in which it was due. */
fun TaskEntity.dueSecond(firedAt: Long): Long = (firedAt - phoneDelayMs) / 60_000L * 60L
