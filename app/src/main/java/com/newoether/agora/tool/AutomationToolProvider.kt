package com.newoether.agora.tool

import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.api.ToolFunction
import com.newoether.agora.api.ToolParameters
import com.newoether.agora.api.ToolProperty
import com.newoether.agora.automation.LoopManager
import com.newoether.agora.automation.LoopPolicy
import com.newoether.agora.automation.ScheduleWords
import com.newoether.agora.automation.TaskManager
import com.newoether.agora.automation.TaskPlace
import com.newoether.agora.automation.nextFireAfter
import com.newoether.agora.automation.zone
import com.newoether.agora.data.SystemPromptEntry
import com.newoether.agora.data.local.LoopEntity
import com.newoether.agora.data.local.TaskEntity
import com.newoether.agora.viewmodel.GenerationContext
import java.time.Instant
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * Model-facing controls for saved Tasks and the current conversation's Loop.
 *
 * These tools mutate persistent automation state, so the feature flag is checked both while
 * publishing definitions and again at execution time. The second check protects against stale
 * tool calls produced before the user disabled automation tools.
 */
class AutomationToolProvider(
    private val taskManager: TaskManager,
    private val loopManager: LoopManager,
    /** Saved system prompts, read per call so a task can pin the prompt the user just added. */
    private val savedSystemPrompts: suspend () -> List<SystemPromptEntry> = { emptyList() },
    private val isCurrentlyEnabled: suspend () -> Boolean = { true },
) : ToolProvider {

    override fun definitions(ctx: GenerationContext): List<ToolDefinition> {
        if (!ctx.automationToolsEnabled) return emptyList()
        return listOf(
            ToolDefinition(
                function = ToolFunction(
                    name = CREATE_TASK,
                    description = "Create a task: NOIR starts you with the prompt in a chat of its own, once at a later time or regularly. Only when the user asks. " +
                        "To go on in this chat use $START_LOOP, for long work right now a long task. Tell the user when it runs first, as the answer says.",
                    parameters = ToolParameters(
                        properties = mapOf(
                            "name" to ToolProperty("string", "A short name."),
                            "prompt" to ToolProperty("string", "What to do, complete in itself: the task does not see this chat. Without the schedule."),
                            "schedule" to ToolProperty(
                                "string",
                                "Local time. Once: \"2027-01-05 09:00\", \"tomorrow 09:00\", \"in 30 minutes\". Again and again: \"every 15 minutes\", " +
                                    "\"every 2 hours\", \"daily 09:00\", \"weekdays 09:00\", \"mon,thu 18:30\", \"monthly 1 09:00\", \"yearly 12-24 09:00\", or five cron fields.",
                            ),
                            "model" to ToolProperty("string", "Only if the user names one: its id with the provider in front."),
                            "system_prompt" to ToolProperty("string", "Only if the user names one: the title or id of a saved system prompt."),
                        ),
                        required = listOf("name", "prompt", "schedule"),
                    ),
                ),
            ),
            ToolDefinition(
                function = ToolFunction(
                    name = LIST_TASKS,
                    description = "List the tasks: schedule, next run and last run.",
                    parameters = ToolParameters(properties = emptyMap()),
                ),
            ),
            ToolDefinition(
                function = ToolFunction(
                    name = UPDATE_TASK,
                    description = "Change, pause or resume a task. What you leave out stays.",
                    parameters = ToolParameters(
                        properties = mapOf(
                            "id_or_name" to ToolProperty("string", "Exact task id or unique task name."),
                            "name" to ToolProperty("string", "New name."),
                            "prompt" to ToolProperty("string", "The whole new prompt."),
                            "schedule" to ToolProperty("string", "As for $CREATE_TASK."),
                            "enabled" to ToolProperty("boolean", "false pauses the task, true resumes it."),
                        ),
                        required = listOf("id_or_name"),
                    ),
                ),
            ),
            ToolDefinition(
                function = ToolFunction(
                    name = DELETE_TASK,
                    description = "Delete a task for good. Only when the user clearly asks.",
                    parameters = ToolParameters(
                        properties = mapOf(
                            "id_or_name" to ToolProperty("string", "Exact task id or unique task name."),
                        ),
                        required = listOf("id_or_name"),
                    ),
                ),
            ),
            ToolDefinition(
                function = ToolFunction(
                    name = START_LOOP,
                    description = "Let this chat go on by itself: the prompt is posted here again and again, and you answer it each time. One per chat. For a time of day use $CREATE_TASK.",
                    parameters = ToolParameters(
                        properties = mapOf(
                            "interval_seconds" to ToolProperty("integer", "Seconds between cycles (${LoopPolicy.MIN_INTERVAL_SECONDS}-${LoopPolicy.MAX_INTERVAL_SECONDS}, up to 7 days)."),
                            "prompt" to ToolProperty("string", "Optional prompt injected each cycle (blank/omitted sends Continue)."),
                            "max_cycles" to ToolProperty("integer", "Optional cycle cap (${LoopPolicy.MIN_MAX_CYCLES}-${LoopPolicy.MAX_MAX_CYCLES}, default ${LoopPolicy.DEFAULT_MAX_CYCLES})."),
                        ),
                        required = listOf("interval_seconds"),
                    ),
                ),
            ),
            ToolDefinition(
                function = ToolFunction(
                    name = STOP_LOOP,
                    description = "Stop the Loop attached to the current conversation.",
                    parameters = ToolParameters(properties = emptyMap()),
                ),
            ),
        )
    }

    override fun onlyReads(name: String, arguments: String, ctx: GenerationContext) = name == LIST_TASKS

    override fun handles(name: String): Boolean = BuiltInToolNames.canonical(name) in TOOL_NAMES

    override suspend fun execute(name: String, arguments: String, ctx: GenerationContext): String {
        if (!ctx.automationToolsEnabled || !isCurrentlyEnabled()) {
            return error("Automation tools are disabled")
        }
        if (name !in TOOL_NAMES) return error("Unknown automation tool: $name")

        return try {
            val args = Json.parseToJsonElement(arguments.ifBlank { "{}" }).jsonObject
            when (BuiltInToolNames.canonical(name)) {
                CREATE_TASK -> createTask(args)
                UPDATE_TASK -> updateTask(args)
                LIST_TASKS -> listTasks()
                DELETE_TASK -> deleteTask(args)
                START_LOOP -> startLoop(args, ctx)
                STOP_LOOP -> stopLoop(ctx)
                else -> error("Unknown automation tool: $name")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error(e.localizedMessage?.takeIf { it.isNotBlank() } ?: "Invalid tool arguments")
        }
    }

    private suspend fun createTask(args: JsonObject): String {
        val name = args.string("name")?.trim().orEmpty()
        if (name.isEmpty()) return error("name is required")
        val prompt = args.string("prompt")?.trim().orEmpty()
        if (prompt.isEmpty()) return error("prompt is required")
        // Called cron until tasks could also run once.
        val (cron, runAt) = schedule(args.string("schedule") ?: args.string("cron").orEmpty(), TimeZone.getDefault())
        val model = args.string("model")?.trim()?.takeIf { it.isNotEmpty() }

        val requestedPrompt = args.string("system_prompt")?.trim()?.takeIf { it.isNotEmpty() }
        val systemPromptId = if (requestedPrompt == null) null else {
            // Fail closed: silently falling back to the app default would hide the mismatch until
            // the task runs with the wrong prompt.
            val prompts = savedSystemPrompts()
            val byTitle = prompts.filter { it.title.trim().equals(requestedPrompt, ignoreCase = true) }
            when {
                prompts.any { it.id == requestedPrompt } -> requestedPrompt
                byTitle.size == 1 -> byTitle.first().id
                byTitle.size > 1 -> return error(
                    "Multiple saved system prompts are titled \"$requestedPrompt\"; pass the prompt id instead"
                )
                else -> return error("Saved system prompt not found: $requestedPrompt")
            }
        }

        val task = taskManager.createTask(name, prompt, cron, model, systemPromptId, runAt)
        return buildJsonObject {
            put("type", CREATE_TASK)
            put("task", task.toJson())
        }.toString()
    }

    /** Cron fields or the time of a single run, which has to be a whole minute. */
    private fun schedule(words: String, zone: TimeZone): Pair<String, Long?> {
        val now = System.currentTimeMillis()
        return when (val read = ScheduleWords.read(words, LocalDateTime.ofInstant(Instant.ofEpochMilli(now), zone.toZoneId()))) {
            is ScheduleWords.Read.Cron -> read.fields to null
            is ScheduleWords.Read.In -> "" to (now + read.minutes * 60_000L + 59_999L) / 60_000L * 60_000L
            is ScheduleWords.Read.Once -> {
                val at = read.at.atZone(zone.toZoneId()).toInstant().toEpochMilli()
                require(at > now) { "That time has passed. It is now ${clock(now, zone)}." }
                "" to at
            }
        }
    }

    private fun clock(at: Long, zone: TimeZone): String =
        DateTimeFormatter.ofPattern("EEEE yyyy-MM-dd HH:mm zzz", Locale.ENGLISH).format(Instant.ofEpochMilli(at).atZone(zone.toZoneId()))

    private suspend fun updateTask(args: JsonObject): String {
        val idOrName = args.string("id_or_name")?.trim().orEmpty()
        if (idOrName.isEmpty()) return error("id_or_name is required. $LIST_TASKS shows the tasks.")
        val all = taskManager.listTasksSnapshot()
        val matches = all.filter { it.id == idOrName }.ifEmpty { all.filter { it.name == idOrName } }.ifEmpty { all.filter { it.name.equals(idOrName, ignoreCase = true) } }
        if (matches.size > 1) return error("Multiple tasks match '$idOrName': ${matches.joinToString { "${it.name} (${it.id})" }}")
        val old = matches.singleOrNull()
            ?: return error("Task not found: $idOrName. " + if (all.isEmpty()) "There are no tasks." else "The tasks are: ${all.joinToString("; ") { "${it.name} (${it.id})" }}")
        if (old.runsOn == TaskPlace.OTHER_PHONE) return error("This task belongs to another phone and can only be changed there.")
        val name = args.string("name")?.trim()?.takeIf { it.isNotEmpty() }
        val prompt = args.string("prompt")?.trim()?.takeIf { it.isNotEmpty() }
        val time = (args.string("schedule") ?: args.string("cron"))?.takeIf { it.isNotBlank() }?.let { schedule(it, old.zone) }
        val enabled = (args["enabled"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()
        if (name == null && prompt == null && time == null && enabled == null) return error("Nothing to change. Give name, prompt, schedule or enabled.")
        val timed = if (time == null) old else old.copy(cronExpr = time.first, runAt = time.second)
        if (enabled == true && !old.enabled && timed.nextFireAfter(System.currentTimeMillis()) == null) {
            return error("This task has no time to come. Give a schedule as well.")
        }
        taskManager.saveTask(timed.copy(name = name ?: old.name, prompt = prompt ?: old.prompt, enabled = enabled ?: (old.enabled || time != null)))
        return buildJsonObject {
            put("type", UPDATE_TASK)
            put("task", (taskManager.getTask(old.id) ?: return error("The task was deleted in the meantime.")).toJson())
        }.toString()
    }

    private suspend fun listTasks(): String {
        val tasks = taskManager.listTasksSnapshot()
        return buildJsonObject {
            put("type", LIST_TASKS)
            put("now", clock(System.currentTimeMillis(), TimeZone.getDefault()))
            putJsonArray("tasks") {
                tasks.forEach { add(it.toJson()) }
            }
        }.toString()
    }

    private suspend fun deleteTask(args: JsonObject): String {
        val idOrName = args.string("id_or_name")?.trim().orEmpty()
        if (idOrName.isEmpty()) return error("id_or_name is required")

        return when (val result = taskManager.deleteTaskByIdOrName(idOrName)) {
            is TaskManager.DeleteResult.Deleted -> buildJsonObject {
                put("type", DELETE_TASK)
                put("deleted", true)
                put("task", result.task.toJson())
            }.toString()
            TaskManager.DeleteResult.NotFound -> error("Task not found: $idOrName")
            is TaskManager.DeleteResult.Ambiguous -> {
                val matches = result.matches.joinToString { "${it.name} (${it.id})" }
                error("Multiple tasks match '$idOrName': $matches")
            }
        }
    }

    private suspend fun startLoop(args: JsonObject, ctx: GenerationContext): String {
        val conversationId = ctx.conversationId?.takeIf { it.isNotBlank() }
            ?: return error("loop_start requires a current conversation")
        val intervalSeconds = args.long("interval_seconds")
            ?: return error("interval_seconds must be an integer")
        if (intervalSeconds !in LoopPolicy.MIN_INTERVAL_SECONDS..LoopPolicy.MAX_INTERVAL_SECONDS) {
            return error("interval_seconds must be between ${LoopPolicy.MIN_INTERVAL_SECONDS} and ${LoopPolicy.MAX_INTERVAL_SECONDS}")
        }

        val maxCycles = if ("max_cycles" in args) {
            args.int("max_cycles") ?: return error("max_cycles must be an integer")
        } else {
            LoopPolicy.DEFAULT_MAX_CYCLES
        }
        if (maxCycles !in LoopPolicy.MIN_MAX_CYCLES..LoopPolicy.MAX_MAX_CYCLES) {
            return error("max_cycles must be between ${LoopPolicy.MIN_MAX_CYCLES} and ${LoopPolicy.MAX_MAX_CYCLES}")
        }
        val prompt = args.string("prompt")?.trim()?.takeIf { it.isNotEmpty() }

        return when (val result = loopManager.startLoop(
            conversationId = conversationId,
            intervalMs = intervalSeconds * 1_000L,
            prompt = prompt,
            maxCycles = maxCycles,
        )) {
            is LoopManager.StartResult.Started -> buildJsonObject {
                put("type", START_LOOP)
                put("status", "started")
                put("loop", result.loop.toJson())
            }.toString()
            is LoopManager.StartResult.Conflict -> error(
                "A Loop is already active for this conversation (next fire at ${result.existing.nextFireAt})"
            )
            is LoopManager.StartResult.Invalid -> error(result.reason)
            LoopManager.StartResult.ConversationMissing -> error("Conversation not found: $conversationId")
        }
    }

    private suspend fun stopLoop(ctx: GenerationContext): String {
        val conversationId = ctx.conversationId?.takeIf { it.isNotBlank() }
            ?: return error("loop_stop requires a current conversation")

        return when (loopManager.stopLoop(conversationId)) {
            LoopManager.StopResult.Stopped -> stopLoopJson(conversationId, "stopped")
            LoopManager.StopResult.AlreadyStopped -> stopLoopJson(conversationId, "already_stopped")
            LoopManager.StopResult.NotFound -> error("No Loop exists for conversation: $conversationId")
        }
    }

    private fun stopLoopJson(conversationId: String, status: String): String = buildJsonObject {
        put("type", STOP_LOOP)
        put("status", status)
        put("conversation_id", conversationId)
    }.toString()

    private fun TaskEntity.toJson(): JsonObject = buildJsonObject {
        put("id", id)
        put("name", name)
        put("prompt", prompt)
        modelId?.let { put("model", it) }
        systemPromptId?.let { put("system_prompt_id", it) }
        // In words, because models read numbers for times wrongly.
        put("schedule", runAt?.let { "once ${clock(it, zone)}" } ?: ScheduleWords.say(cronExpr))
        put("enabled", enabled)
        put("next_run", nextRunAt.takeIf { enabled && it > 0L }?.let { clock(it, zone) })
        lastRunAt?.let { put("last_run", clock(it, zone)) }
        put("runs_on", when (runsOn) {
            TaskPlace.PHONE -> "this phone"
            TaskPlace.SERVER -> "the NOIR server"
            TaskPlace.SERVER_PHONE -> "the NOIR server, or this phone if the server is down"
            else -> "another phone"
        })
    }

    private fun LoopEntity.toJson(): JsonObject = buildJsonObject {
        put("conversation_id", conversationId)
        put("interval_seconds", intervalMs / 1_000L)
        prompt?.let { put("prompt", it) }
        put("next_fire_at", nextFireAt)
        put("cycle_count", cycleCount)
        maxCycles?.let { put("max_cycles", it) }
        put("active", active)
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull

    private fun JsonObject.long(key: String): Long? =
        (this[key] as? JsonPrimitive)?.longOrNull

    private fun JsonObject.int(key: String): Int? =
        (this[key] as? JsonPrimitive)?.intOrNull

    private fun error(message: String): String = "Error: $message"

    private companion object {
        const val CREATE_TASK = "task_create"
        const val LIST_TASKS = "task_list"
        const val UPDATE_TASK = "task_update"
        const val DELETE_TASK = "task_delete"
        const val START_LOOP = "loop_start"
        const val STOP_LOOP = "loop_stop"

        val TOOL_NAMES = setOf(CREATE_TASK, LIST_TASKS, UPDATE_TASK, DELETE_TASK, START_LOOP, STOP_LOOP)
    }
}
