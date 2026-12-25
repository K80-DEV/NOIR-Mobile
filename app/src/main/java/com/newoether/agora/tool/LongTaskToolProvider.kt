package com.newoether.agora.tool

import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.api.ToolFunction
import com.newoether.agora.api.ToolParameters
import com.newoether.agora.api.ToolProperty
import com.newoether.agora.automation.LongTasks
import com.newoether.agora.automation.LoopManager
import com.newoether.agora.viewmodel.GenerationContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject

/**
 * Lets the AI start a long task, and report from one. Starting follows the switch for automation
 * tools. A task that already works in a chat always has the tool, because it could not end without it.
 */
internal class LongTaskToolProvider(
    private val tasks: LongTasks,
    private val loops: LoopManager,
    private val isCurrentlyEnabled: suspend () -> Boolean = { true },
) : ToolProvider {
    override fun handles(name: String): Boolean = name == NAME

    override fun definitions(ctx: GenerationContext): List<ToolDefinition> =
        if (mayStart(ctx) || tasks.working(ctx.conversationId) != null) listOf(DEFINITION) else emptyList()

    private fun mayStart(ctx: GenerationContext) = ctx.automationToolsEnabled &&
        SessionToolGroup.AUTOMATION.id !in ctx.disabledToolGroups && !ctx.conversationId.isNullOrBlank()

    override suspend fun execute(name: String, arguments: String, ctx: GenerationContext): String {
        val args = runCatching { Json.parseToJsonElement(arguments.ifBlank { "{}" }).jsonObject }.getOrNull()
            ?: return "Error: the arguments are not valid JSON."
        val conversation = ctx.conversationId?.takeIf { it.isNotBlank() } ?: return "Error: a long task needs a chat."
        val notes = args.text("notes")
        if (notes.length > LongTasks.NOTES_CHARS) {
            return "Error: the notes are too long (${notes.length} characters, at most ${LongTasks.NOTES_CHARS}). " +
                "Keep long material in a file and note its path."
        }
        return when (val status = args.text("status").lowercase()) {
            "start" -> {
                if (!mayStart(ctx) || !isCurrentlyEnabled()) return "Error: automation tools are disabled."
                val steps = args.whole("max_steps", LongTasks.STEPS, LongTasks.MOST_STEPS)
                    ?: return "Error: max_steps must be between 1 and ${LongTasks.MOST_STEPS}."
                val hours = args.whole("hours", LongTasks.HOURS, LongTasks.MOST_HOURS)
                    ?: return "Error: hours must be between 1 and ${LongTasks.MOST_HOURS}."
                when (loops.startLong(conversation, args.text("goal"), steps, hours, notes)) {
                    LoopManager.LongStart.STARTED ->
                        "Started. Now end your turn with one short sentence; the first step begins right after it."
                    LoopManager.LongStart.RUNS_ALREADY -> "Error: a loop or a long task runs in this chat already. Stop it first."
                    LoopManager.LongStart.TOO_MANY -> "Error: at most ${LongTasks.AT_ONCE} long tasks run at the same time."
                    LoopManager.LongStart.NO_GOAL -> "Error: describe the task in goal (at most ${LongTasks.GOAL_CHARS} characters)."
                    LoopManager.LongStart.NO_CHAT -> "Error: this chat is not saved yet."
                }
            }
            LongTasks.WORKING, LongTasks.DONE, LongTasks.BLOCKED -> {
                val wait = (args["wait_minutes"] as? JsonPrimitive)?.doubleOrNull
                if (!loops.noteLong(conversation, status, notes, wait)) {
                    return "Error: no long task runs in this chat. Start one with status \"start\" and a goal."
                }
                when {
                    status == LongTasks.DONE -> "Noted. Write the result for the user now."
                    status == LongTasks.BLOCKED -> "Noted. Tell the user now what you need."
                    wait != null && wait > 0 -> "Noted. The next step starts in ${wait.toInt()} minutes, so end your turn now."
                    else -> "Noted. Go on."
                }
            }
            else -> "Error: status must be start, working, done or blocked."
        }
    }

    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    private fun JsonObject.whole(key: String, usual: Int, most: Int): Int? {
        val given = (this[key] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return usual
        return given.toDoubleOrNull()?.takeIf { it >= 1 && it <= most }?.toInt()
    }

    internal companion object {
        const val NAME = "long_task"
        private val DEFINITION = ToolDefinition(
            function = ToolFunction(
                name = NAME,
                description = "Work on something in this chat until it is finished, over many steps and hours, also while the user is away. " +
                    "NOIR starts one step after the other by itself. Use status \"start\" when the user wants something that does not fit " +
                    "into one answer. During a long task report with \"working\" (with notes), \"done\" or \"blocked\".",
                parameters = ToolParameters(
                    properties = mapOf(
                        "status" to ToolProperty("string", "start, working, done or blocked."),
                        "goal" to ToolProperty("string", "Only for start: the whole task, and how you can tell that it is finished."),
                        "notes" to ToolProperty(
                            "string",
                            "Everything you need to go on without the chat: what is done, what is left, where files are, what did not work. " +
                                "Replaces the earlier notes. For done or blocked: the result, or what you need.",
                        ),
                        "wait_minutes" to ToolProperty("number", "Only for working: pause this long before the next step."),
                        "max_steps" to ToolProperty(
                            "integer",
                            "Only for start: steps until the user is asked whether it should go on, 1-${LongTasks.MOST_STEPS} (default ${LongTasks.STEPS}).",
                        ),
                        "hours" to ToolProperty(
                            "integer",
                            "Only for start: hours until the user is asked, 1-${LongTasks.MOST_HOURS} (default ${LongTasks.HOURS}).",
                        ),
                    ),
                    required = listOf("status"),
                ),
            ),
        )
    }
}
