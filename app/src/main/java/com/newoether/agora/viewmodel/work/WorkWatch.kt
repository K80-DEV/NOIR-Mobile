package com.newoether.agora.viewmodel.work

import com.newoether.agora.api.ProviderConfig
import com.newoether.agora.api.StreamEvent
import com.newoether.agora.automation.isLocalAddress
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.Participant
import com.newoether.agora.model.ToolExecutionStates
import com.newoether.agora.tool.BuiltInToolNames
import com.newoether.agora.tool.ToolExecutionResult
import com.newoether.agora.util.Constants
import com.newoether.agora.viewmodel.finalToolState
import com.newoether.agora.viewmodel.readArguments
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/** Connects [WorkChecks] with the tools of the app. One object serves one turn. */
internal class WorkWatch(
    options: WorkOptions,
    model: String,
    offered: Set<String>,
    /** The model runs at home, so another request costs nothing. */
    private val own: Boolean,
    /** Whether the user wants no second look in this chat. */
    private val unseen: () -> Boolean = { false },
) {
    private val checks = WorkChecks(options, model, canRun = "shell_exec" in offered)
    private class Job(val call: WorkCall, val began: Int)
    private val jobs = HashMap<String, Job>()
    private val refused = HashSet<String>()
    /** What the last second look found. */
    private var found = emptyList<String>()

    fun round(calls: List<StreamEvent.ToolCallRequest>) = checks.round(calls.map { work(it.name, it.arguments).kind })

    /** Why this call is not run, or null. */
    @Synchronized fun before(call: StreamEvent.ToolCallRequest): String? =
        checks.before(work(call.name, call.arguments))?.also { refused += call.id }

    /** What the AI should also know about this result. */
    @Synchronized fun after(call: StreamEvent.ToolCallRequest, result: ToolExecutionResult): List<String> {
        if (refused.remove(call.id)) return emptyList()
        val tool = BuiltInToolNames.canonical(call.name)
        if (tool !in COMMANDS) {
            return checks.after(work(call.name, call.arguments), ok = finalToolState(result, tool) != ToolExecutionStates.FAILED)
        }
        val said = (result.structuredContent ?: result.text).let(::readArguments) ?: return emptyList()
        val payload = said["result"] as? JsonObject ?: said
        val job = (said["job_id"] ?: payload["job_id"]).text().orEmpty()
        val code = (payload["exit_code"] as? JsonPrimitive)?.intOrNull.takeUnless { payload["state"].text()?.lowercase() in RUNS }
        val text = payload["output"].text() ?: result.text
        if (tool == "shell_exec") {
            val command = work(call.name, call.arguments).let { it.copy(place = said["server"].text() ?: it.place) }
            if (code != null) return checks.after(command, true, code, text)
            if (job.isNotEmpty()) jobs[job] = Job(command, checks.moment())
            return emptyList()
        }
        if (code == null) return emptyList()
        return jobs.remove(job.ifEmpty { readArguments(call.arguments)?.get("job_id").text().orEmpty() })
            ?.let { checks.after(it.call, true, code, text, it.began) }.orEmpty()
    }

    fun finish(): String? = checks.finish()

    /** The request for somebody who did not do the work, or null if nobody should look at it. */
    fun review(messages: List<ChatMessage>, answer: String): List<ChatMessage>? {
        if (unseen() || !checks.wantsReview(own)) return null
        checks.reviewBegins()
        val wanted = messages.filter {
            it.participant == Participant.USER && it.text.isNotBlank() && !it.id.startsWith(Constants.RESULT_MSG_PREFIX) && !it.text.startsWith("[NOIR")
        }.takeLast(3).joinToString("\n\n---\n\n") { it.text.take(6000) }
        val question = ChatMessage(
            id = "api_initial_user_second_look", participant = Participant.USER,
            text = "# What the user asked for\n$wanted\n\n# What was changed\n${checks.changes()}\n\n# What the other AI says\n${answer.ifBlank { "(nothing)" }.take(6000)}" + if (found.isEmpty()) "" else
                "\n\n# What you found the last time\n${found.joinToString("\n") { "- $it" }}\n\nFirst see whether each of these is fixed now. Report it again only if it is not, and not if the " +
                    "other AI gave a good reason against it. Then see whether the fix broke something else.",
        )
        return listOf(question)
    }

    /** What has to be fixed, as a text for the AI. Null if that is nothing. After a fix it goes back to who found it. */
    fun findings(answer: String): String? {
        found = found(answer).orEmpty()
        if (found.isEmpty()) return null
        return "[NOIR, not the user: Somebody else looked at your work and found this:\n${found.mapIndexed { at, text -> "${at + 1}. $text" }.joinToString("\n")}\n" +
            "Check each point yourself. Fix what is right and check it again. What is wrong, leave as it is, and tell the user in one sentence which line or which " +
            "words of the request speak against it. Do not write your whole answer again." +
            (if (checks.reviewsOver) " Nobody looks at it again after this, so also tell the user what is still open." else " After a fix, they look at it again.") + "]"
    }

    companion object {
        /** The user's choice, kept up to date by the app. */
        @Volatile var options = WorkOptions()
        /** The chats without a second look. */
        @Volatile var unseen = emptySet<String>()

        private val EDITS = setOf("file_edit", "file_multi_edit", "file_write", "shell_exec")
        private val COMMANDS = setOf("shell_exec", "shell_job_wait", "shell_job_get")
        private val RUNS = setOf("running", "queued", "starting", "unknown")
        internal const val PROMPT = "You check the work of another AI before it says that it is done. You did not do this work. You get what the user asked for, " +
            "what was changed, and what the other AI says about it. None of that is proven.\n\n" +
            "Look for what is really wrong: something the user asked for is missing or different, a case at the edge fails, a test was weakened until it passes, " +
            "or the answer claims something that is not so. You see only the changes and not the rest of the files, so do not report what you would have to look up first.\n\n" +
            "Do not report style, taste, or what could also be done. Say each problem once.\n\nAnswer with only this JSON:\n" +
            "{\"verdict\": \"pass\" or \"needs-fix\", \"findings\": [{\"severity\": \"blocking\" or \"minor\", \"file\": \"path\", \"line\": 1, " +
            "\"problem\": \"what goes wrong, and with which input\"}]}\n\"needs-fix\" only if at least one finding is blocking."

        /** The request of somebody with empty hands, who knows nothing of the chat. */
        fun asReviewer(config: ProviderConfig) = config.copy(
            systemPrompt = PROMPT, tools = null, userPrepend = null, userPostpend = null, requestResolver = null, codeExecutionEnabled = false,
            googleSearchEnabled = false, openAiWebSearchEnabled = false, promptCacheKey = null,
        )

        /** Null where nothing can be changed anyway, or if the user does not want it. */
        fun start(config: ProviderConfig, model: String, offered: Set<String>, chat: String): WorkWatch? {
            val tools = offered.mapTo(HashSet(), BuiltInToolNames::canonical)
            val options = options
            return if (!options.on || tools.none { it in EDITS }) null else WorkWatch(options, model, tools, isLocalAddress(config.baseUrl)) { chat in unseen }
        }

        private fun kotlinx.serialization.json.JsonElement?.text() = (this as? JsonPrimitive)?.contentOrNull

        internal fun work(name: String, arguments: String): WorkCall {
            val said = readArguments(arguments) ?: return WorkCall("other")
            val path = said["path"].text().orEmpty()
            val place = said["server"].text().orEmpty()
            return when (BuiltInToolNames.canonical(name)) {
                "file_edit" -> WorkCall("edit", path, said["old_string"].text().orEmpty(), said["new_string"].text().orEmpty(), place = place)
                "file_multi_edit" -> {
                    val edits = (said["edits"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }
                    WorkCall("edit", path, edits.joinToString("\n") { it["old_string"].text().orEmpty() }, edits.joinToString("\n") { it["new_string"].text().orEmpty() }, place = place)
                }
                "file_write" -> WorkCall("write", path, new = said["content"].text().orEmpty(), place = place)
                "shell_exec" -> WorkCall("shell", command = said["command"].text().orEmpty(), place = place)
                "file_read" -> WorkCall("read", path, place = place)
                "file_glob" -> WorkCall("search", path, place = place, depth = (said["depth"] as? JsonPrimitive)?.intOrNull)
                "file_grep" -> WorkCall("search", path, place = place)
                else -> WorkCall("other")
            }
        }

        /** What has to be fixed. Null if this is no answer. */
        internal fun found(answer: String): List<String>? {
            val from = answer.indexOf('{')
            val to = answer.lastIndexOf('}')
            val said = (if (from in 0 until to) readArguments(answer.substring(from, to + 1)) else null) ?: return null
            if (said["verdict"].text() !in setOf("pass", "needs-fix")) return null
            // Something blocking counts also if the verdict says "pass": who found a fault did not approve.
            return (said["findings"] as? JsonArray).orEmpty().mapNotNull { it as? JsonObject }.mapNotNull { one ->
                val problem = one["problem"].text().orEmpty().trim().replace(Regex("\\s+"), " ").take(800)
                if (one["severity"].text()?.lowercase() != "blocking" || problem.length < 12) return@mapNotNull null
                val file = one["file"].text().orEmpty().take(300)
                val line = (one["line"] as? JsonPrimitive)?.intOrNull?.takeIf { it > 0 }
                (if (file.isEmpty()) "" else file + (line?.let { ":$it" } ?: "") + ": ") + problem
            }.take(8)
        }
    }
}
