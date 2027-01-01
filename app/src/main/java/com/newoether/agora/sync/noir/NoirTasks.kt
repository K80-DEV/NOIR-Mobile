package com.newoether.agora.sync.noir

import com.newoether.agora.automation.ServerModel
import com.newoether.agora.automation.ServerTask
import com.newoether.agora.automation.TaskLink
import com.newoether.agora.automation.TaskPlace
import com.newoether.agora.automation.TaskReport
import com.newoether.agora.automation.TaskServer
import com.newoether.agora.automation.TaskServerException
import com.newoether.agora.automation.TaskTurn
import com.newoether.agora.automation.hasSchedule
import com.newoether.agora.automation.link
import com.newoether.agora.data.local.TaskEntity
import com.newoether.agora.data.repository.TaskRepository
import com.newoether.agora.util.DebugLog
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

@Serializable
internal data class NoirTaskProvider(val id: String, val name: String)

@Serializable
internal data class NoirTaskList(
    val tasks: List<ServerTask>,
    val zone: String = "",
    val backups: List<ServerModel> = emptyList(),
    val providers: List<NoirTaskProvider> = emptyList(),
)

@Serializable
internal data class NoirTaskReply(
    val id: String = "",
    @SerialName("updated_at") val updatedAt: Double? = null,
    /** For a claimed run: whether this phone may do it. */
    val yours: Boolean = false,
    val by: String = "",
    val state: String = "",
)

@Serializable
internal data class NoirModelNames(val models: List<String>)

/** What the task pages show of the server. Null in [NoirTasks.server] while tasks cannot be shared. */
internal data class NoirTaskServer(
    val account: String,
    val zone: String,
    val backups: List<ServerModel>,
    val providers: List<NoirTaskProvider>,
)

@Serializable
private data class PendingReport(val account: String, val body: JsonObject)

/**
 * One task list for the phone and the NOIR server. A task has the same ID on both sides. The server decides about
 * tasks that run there. It only lists the tasks of phones, so that all of them can be seen in one place.
 */
internal class NoirTasks(
    private val connection: NoirConnection,
    private val tasks: TaskRepository,
    private val scope: CoroutineScope,
    /** Names this phone in the list. Has to differ between two phones of the same model. */
    private val device: String,
    private val reports: NoirReportStore,
    private val storeShared: suspend (TaskEntity) -> Unit,
    private val dropShared: suspend (String) -> Unit,
) : TaskServer {
    private val _server = MutableStateFlow<NoirTaskServer?>(null)
    val server: StateFlow<NoirTaskServer?> = _server.asStateFlow()
    override val connected: Boolean get() = _server.value.let { it != null && it.account == connection.account.value?.id }
    private val syncing = Mutex()

    init {
        scope.launch { connection.account.collect { if (it == null) _server.value = null } }
    }

    private fun account(): NoirAccount =
        connection.account.value ?: throw TaskServerException("Sign in to your NOIR server first.")

    private suspend fun <T> ask(block: suspend (NoirAccount) -> T): T {
        connection.awaitRestored()
        val account = account()
        try {
            return block(account)
        } catch (failure: IOException) {
            connection.checkSession(account, failure)
            throw TaskServerException(failure.message ?: "NOIR could not be reached.",
                (failure as? NoirHttpException)?.confirm != null)
        }
    }

    override suspend fun save(task: TaskEntity, cloudAllowed: Boolean): TaskLink {
        connection.awaitRestored()
        // Without that server, a task can still come back to this phone.
        if (task.runsOn == TaskPlace.PHONE && connection.account.value == null) return TaskLink()
        return saveThere(task, cloudAllowed)
    }

    private suspend fun saveThere(task: TaskEntity, cloudAllowed: Boolean): TaskLink = ask { account ->
        val old = task.link.takeIf { it.account == account.id }
        val reply = account.api.task("", buildJsonObject {
            describe(task)
            old?.task?.updatedAt?.let { put("base", it) }
            if (cloudAllowed) put("cloud_ok", true)
        })
        val wanted = task.link.task
        TaskLink(account.id, server.value?.zone ?: task.link.zone, (old?.task ?: ServerTask()).copy(
            id = reply.id, name = task.name, cron = task.cronExpr, prompt = task.prompt, enabled = if (task.isOn()) 1 else 0,
            runAt = task.runAt?.let { it / 1000.0 }, runsOn = task.runsOn, waitMinutes = wanted.waitMinutes,
            model = wanted.model, backups = wanted.backups, updatedAt = reply.updatedAt,
            device = device.takeIf { task.runsOn == TaskPlace.PHONE },
        ))
    }

    private fun JsonObjectBuilder.describe(task: TaskEntity) {
        val wanted = task.link.task
        val listed = task.runsOn == TaskPlace.PHONE
        put("new_id", task.id)
        // The server only shows a task of this phone. There a longer text is cut, not refused.
        put("name", if (listed) task.name.take(NAME_MAX) else task.name)
        put("prompt", if (listed) task.prompt.take(PROMPT_MAX) else task.prompt)
        put("cron", task.cronExpr)
        put("run_at", task.runAt?.let { it / 1000.0 })
        put("enabled", if (task.isOn()) 1 else 0)
        if (!task.hasSchedule()) put("manual", true)
        put("runs_on", task.runsOn)
        put("device", device.takeIf { listed })
        if (!listed) {
            put("wait_minutes", wanted.waitMinutes)
            put("model", wanted.model?.let(json::encodeToJsonElement) ?: JsonNull)
            put("backups", wanted.backups?.let(json::encodeToJsonElement) ?: JsonNull)
        }
    }

    /** A task without a schedule waits for a person, whatever its switch says. */
    private fun TaskEntity.isOn() = enabled && hasSchedule()

    override suspend fun delete(task: TaskEntity) {
        connection.awaitRestored()
        if (connection.account.value == null) return
        ask { account ->
            if (task.link.account != account.id) return@ask
            try {
                account.api.task("delete", id(task))
            } catch (gone: NoirHttpException) {
                if (gone.status != HTTP_MISSING) throw gone
            }
        }
    }

    override suspend fun run(task: TaskEntity) {
        ask { it.api.task("run", id(task)) }
        refresh()
    }

    private fun id(task: TaskEntity) = buildJsonObject { put("id", task.id) }

    override suspend fun claim(task: TaskEntity, due: Long): TaskTurn {
        connection.awaitRestored()
        val account = connection.account.value?.takeIf { it.id == task.link.account } ?: return TaskTurn.SIGNED_OUT
        return try {
            val run = account.api.task("claim", buildJsonObject { put("id", task.id); put("due", due); put("device", device) })
            // A worker that Android restarted asks again for the run that it already has.
            if (run.yours || (run.by == device && run.state == "running")) TaskTurn.OURS else TaskTurn.TAKEN
        } catch (failure: IOException) {
            when {
                connection.checkSession(account, failure) -> TaskTurn.SIGNED_OUT
                // Deleted there, or it no longer runs on phones: the next sync brings the change.
                failure is NoirHttpException && failure.status in listOf(HTTP_MISSING, HTTP_CONFLICT, HTTP_FORBIDDEN) -> TaskTurn.TAKEN
                else -> TaskTurn.UNREACHABLE
            }
        }
    }

    override suspend fun finish(task: TaskEntity, due: Long, report: TaskReport) {
        val body = buildJsonObject {
            put("id", task.id)
            put("due", due)
            put("device", device)
            put("ok", report.ok)
            put("model", report.model)
            put("tools", if (report.usedTools) 1 else 0)
            put("result", report.result.take(RESULT_MAX))
        }
        reports.saved = (reports.saved + json.encodeToString(PendingReport(task.link.account, body))).takeLast(REPORTS_MAX)
        connection.account.value?.let { sendReports(it) }
    }

    private suspend fun sendReports(account: NoirAccount) {
        for (saved in reports.saved) {
            val report = runCatching { json.decodeFromString<PendingReport>(saved) }.getOrNull()
            if (report != null && report.account != account.id) continue
            if (report != null) try {
                account.api.task("finish", report.body)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                // An answer from the server is final, for example that the run is too old. Otherwise try again later.
                if ((failure as? NoirHttpException)?.let { it.status in 400..499 && it.status != HTTP_SIGNED_OUT } != true) return
            }
            reports.saved -= saved
        }
    }

    /** Does not wait. If a round is running, another one follows it. */
    override fun refresh() {
        scope.launch {
            asked = true
            while (asked && syncing.tryLock()) try { rounds() } finally { syncing.unlock() }
        }
    }

    @Volatile private var asked = false

    /** Never throws: without a connection both sides keep what they have. */
    suspend fun sync() {
        syncing.withLock { rounds() }
        if (asked) refresh()
    }

    /** What was changed during a round may have come too late for it. */
    private suspend fun rounds() {
        do {
            asked = false
            syncOnce()
        } while (asked)
    }

    private suspend fun syncOnce() {
        val account = connection.account.value ?: return
        if (connection.leavesOut(NoirSyncPart.TASKS)) return
        try {
            sendReports(account)
            exchange(account)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (connection.checkSession(account, failure)) return
            // An older server, or an account that may not manage tasks.
            if ((failure as? NoirHttpException)?.status in listOf(HTTP_MISSING, HTTP_FORBIDDEN)) _server.value = null
            else DebugLog.w("NoirTasks", "The task list was not synced", failure)
        }
    }

    private suspend fun exchange(account: NoirAccount) {
        val list = account.api.tasks()
        _server.value = NoirTaskServer(account.id, list.zone, list.backups, list.providers)
        val here = tasks.getAllTasksSnapshot().associateBy { it.id }
        val there = list.tasks.associateBy { it.id }
        for (task in list.tasks) {
            val local = here[task.id]
            when {
                task.runsOn != TaskPlace.PHONE -> storeShared(task.toEntity(TaskLink(account.id, list.zone, task), task.runsOn))
                local?.runsOn == TaskPlace.PHONE -> Unit
                // This phone deleted the task while it had no connection.
                local == null && task.device == device -> account.api.task("delete", buildJsonObject { put("id", task.id) })
                else -> storeShared(task.toEntity(TaskLink(account.id, list.zone, task), TaskPlace.OTHER_PHONE))
            }
        }
        for (task in here.values) {
            val listed = there[task.id]
            if (task.runsOn != TaskPlace.PHONE) {
                if (listed == null) dropShared(task.id)
            } else if (task.name.isNotBlank() && task.prompt.isNotBlank() && !task.isListedAs(listed)) {
                // Ask again: the task may have been changed or deleted since the list was requested.
                val fresh = tasks.getTask(task.id)?.takeIf { it.runsOn == TaskPlace.PHONE } ?: continue
                val saved = account.api.task("", buildJsonObject { describe(fresh) })
                if (fresh.serverJson == null || fresh.link.account != account.id) tasks.setTaskServer(
                    fresh.id, TaskLink(account.id, list.zone, ServerTask(saved.id, updatedAt = saved.updatedAt)).encode())
            }
        }
    }

    private fun TaskEntity.isListedAs(listed: ServerTask?): Boolean = when {
        listed == null -> false
        // The phone on which the task is on is the one that shows it.
        listed.device != device && !enabled -> true
        else -> listed.name == name.take(NAME_MAX).trim() && listed.prompt == prompt.take(PROMPT_MAX).trim() &&
            listed.cron == cronExpr && listed.runAt == runAt?.let { it / 1000.0 } &&
            (listed.enabled != 0) == isOn() && listed.device == device
    }

    private fun ServerTask.toEntity(link: TaskLink, place: String) = TaskEntity(
        id = id, name = name, prompt = prompt, cronExpr = cron, runAt = runAt?.let { (it * 1000).toLong() },
        nextRunAt = 0L, enabled = enabled != 0, runsOn = place, serverJson = link.encode(),
    )

    suspend fun models(provider: String, search: String): List<String> = ask { it.api.taskModels(provider, search) }

    /** The backups for every task on the server that has no list of its own. */
    suspend fun saveBackups(models: List<ServerModel>, cloudAllowed: Boolean) {
        ask { account ->
            account.api.task("defaults", buildJsonObject {
                put("backups", json.encodeToJsonElement(models))
                if (cloudAllowed) put("cloud_ok", true)
            })
        }
        sync()
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true }
        const val NAME_MAX = 60
        const val PROMPT_MAX = 4000
        const val RESULT_MAX = 300
        const val REPORTS_MAX = 50
        const val HTTP_SIGNED_OUT = 401
        const val HTTP_FORBIDDEN = 403
        const val HTTP_MISSING = 404
        const val HTTP_CONFLICT = 409
    }
}

/** What this phone did while it could not reach the server. */
internal interface NoirReportStore { var saved: Set<String> }

private fun Set<String>.takeLast(count: Int): Set<String> = toList().takeLast(count).toSet()

/** Keeps the reports, and the name of this phone, outside backups. */
internal class NoirTaskPreferences(context: android.content.Context) : NoirReportStore {
    private val store = context.getSharedPreferences("noir_tasks", android.content.Context.MODE_PRIVATE)
    override var saved: Set<String>
        get() = store.getStringSet("reports", null)?.toSet().orEmpty()
        set(value) { store.edit().putStringSet("reports", value).commit() }

    val device: String
        get() {
            val mark = store.getString("device", null) ?: java.util.UUID.randomUUID().toString().take(4)
                .also { store.edit().putString("device", it).apply() }
            return "${android.os.Build.MODEL.take(40)} ($mark)"
        }
}
