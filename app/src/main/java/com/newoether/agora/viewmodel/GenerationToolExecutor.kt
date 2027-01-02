package com.newoether.agora.viewmodel

import com.newoether.agora.api.util.isMalformedToolCall
import com.newoether.agora.api.util.malformedToolCallResultText
import android.app.Application
import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.data.MemoryManager
import com.newoether.agora.data.SkillManager
import com.newoether.agora.data.local.MessageEntity
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.model.RunEffectIdentity
import com.newoether.agora.model.ToolCallData
import com.newoether.agora.model.ToolExecutionStates
import com.newoether.agora.sandbox.SandboxManagerFactory
import com.newoether.agora.tool.BuiltInToolNames
import com.newoether.agora.tool.ImageGenToolProvider
import com.newoether.agora.tool.MemoryToolProvider
import com.newoether.agora.tool.SkillToolProvider
import com.newoether.agora.tool.RagToolProvider
import com.newoether.agora.tool.SessionToolGroup
import com.newoether.agora.tool.ShellToolProvider
import com.newoether.agora.tool.ToolExecutionEvent
import com.newoether.agora.tool.ToolExecutionResult
import com.newoether.agora.tool.ToolImageStore
import com.newoether.agora.tool.ToolPresentationMetadata
import com.newoether.agora.tool.ToolProvider
import com.newoether.agora.tool.AskUserToolProvider
import com.newoether.agora.tool.LinkGuard
import com.newoether.agora.tool.LinkSites
import com.newoether.agora.tool.WebSearchToolProvider
import com.newoether.agora.util.Constants
import com.newoether.agora.viewmodel.work.HarnessPart
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

internal data class AuthorizedToolCall(
    val batchIdentity: RunEffectIdentity,
    val callId: String,
    val name: String,
    val arguments: String,
    val context: GenerationContext,
    val authorizedToolNames: Set<String>,
    /** When set, the call is never executed and this text is returned as its error result. */
    val rejectionText: String? = null,
    /** Per-generation single-image transcription flow; null disables it. */
    val toolImageTranscriber: (suspend (com.newoether.agora.model.ToolImageAttachment, suspend (String) -> Unit) -> String?)? = null,
)

internal data class AuthorizedToolResult(
    val batchIdentity: RunEffectIdentity,
    val callId: String,
    val result: ToolExecutionResult,
)

internal interface GenerationToolPresentationSource {
    fun presentationMetadata(name: String, arguments: String? = null): ToolPresentationMetadata?
}

/**
 * Executes one tool call from an already mailbox-authorized batch.
 *
 * This component owns the ToolProvider instances and their provider-local resources. It never
 * chooses a tool round, advances a Provider pass, persists a result, invokes the reducer, or
 * releases a runtime slot. Progress is presentation-only; the returned result retains the exact
 * accepted batch identity and call id supplied by the caller.
 */
internal class GenerationToolExecutor private constructor(
    private val providers: List<ToolProvider>,
    private val imageGenProvider: ImageGenToolProvider?,
    private val slow: SlowTools = SlowTools(),
    /** Whether a question to the user is open in this chat. */
    private val asking: (String) -> Boolean = { false },
    private val jobs: RunningJobs = RunningJobs(),
    private val stays: () -> Boolean = { false },
) : GenerationToolDefinitionSource, GenerationToolPresentationSource {
    companion object {
        private val TERMINAL_TOOLS = setOf("shell_exec", "shell_job_get", "shell_job_wait", "shell_job_stop")
        private val longResults = LongResults()
        private val slowTools = SlowTools()
        private const val WAIT = "shell_job_wait"
        private const val READ_MORE = com.newoether.agora.tool.ReadMoreToolProvider.NAME
        private const val TOGETHER = " For all tools: when calls do not depend on each other, ask for them in one go. Lookups then run at the same time."
        private val FILE_TOOL_NAMES = setOf(
            "file_read",
            "file_write",
            "file_edit",
            "file_multi_edit",
            "file_glob",
            "file_grep",
            "file_view_image",
        )

        fun createDefault(
            app: Application,
            conversations: ConversationRepository,
            memoryManager: MemoryManager,
            skillManager: SkillManager,
            sandboxFactory: SandboxManagerFactory?,
            additionalProviders: List<ToolProvider>,
            confirmShellCommand: suspend (
                server: String,
                summary: String,
                conversationId: String?,
                detail: ShellActionDetail?,
                description: String,
            ) -> Boolean,
            generatingConversationIds: () -> Set<String> = { emptySet() },
        ): GenerationToolExecutor {
            val imageGenProvider = ImageGenToolProvider(app, sandboxFactory)
            val shellProvider = ShellToolProvider(
                sandboxFactory = sandboxFactory,
                imageStore = ToolImageStore(app),
            ).also { provider ->
                provider.confirm = confirmShellCommand
            }
            return GenerationToolExecutor(
                providers = listOf(
                    com.newoether.agora.tool.TodoToolProvider(conversations),
                    com.newoether.agora.tool.GoalToolProvider(conversations),
                    com.newoether.agora.tool.LookBackToolProvider(conversations),
                    com.newoether.agora.tool.ReadMoreToolProvider(longResults, slowTools, { Staying.on(app).value != false }) { ctx ->
                        additionalProviders.any { it is com.newoether.agora.connectors.ConnectorToolProvider && it.definitions(ctx).isNotEmpty() }
                    },
                    MemoryToolProvider(memoryManager),
                    SkillToolProvider(skillManager),
                    WebSearchToolProvider(
                        // Every surface that can show a question brings the tool that asks one.
                        additionalProviders.filterIsInstance<AskUserToolProvider>().firstOrNull()?.let {
                            LinkGuard(conversations, it.askUser, LinkSites.of(app)) { id, arguments -> app.getString(id, *arguments) }
                        },
                    ),
                    RagToolProvider(conversations, generatingConversationIds),
                    imageGenProvider,
                    shellProvider,
                ) + additionalProviders,
                imageGenProvider = imageGenProvider,
                slow = slowTools,
                stays = { Staying.on(app).value != false },
                jobs = RunningJobs(
                    hold = { chat ->
                        val owner = "jobs:" + java.util.UUID.randomUUID()
                        val service = com.newoether.agora.service.NoirForegroundService
                        if (service.acquire(app, owner, chat)) ({ service.release(owner) }) else null
                    },
                ),
                asking = { chat ->
                    additionalProviders.any { provider ->
                        provider is AskUserToolProvider && provider.askUser.requests.value.any { it.blocking && it.conversationId == chat }
                    }
                },
            )
        }

        /** For a surface that has only some of the tools, such as a group chat. */
        internal fun of(providers: List<ToolProvider>): GenerationToolExecutor =
            GenerationToolExecutor(providers, imageGenProvider = null)

        internal fun forTest(providers: List<ToolProvider>, slow: SlowTools = SlowTools(), asking: (String) -> Boolean = { false }, jobs: RunningJobs = RunningJobs(), stays: () -> Boolean = { false }): GenerationToolExecutor =
            GenerationToolExecutor(providers, null, slow, asking, jobs, stays)
    }

    override fun definitions(context: GenerationContext): List<ToolDefinition> =
        enabledProviders(context).flatMap { it.definitions(context) }.let { tools ->
            val first = tools.firstOrNull()?.function
            if (first == null || tools.size < 3) tools
            else listOf(ToolDefinition(function = first.copy(description = first.description + TOGETHER))) + tools.drop(1)
        }

    override fun minimalDefinitions(context: GenerationContext): List<ToolDefinition> =
        enabledProviders(context).flatMap { provider ->
            when (provider) {
                is ShellToolProvider -> provider.minimalDefinitions(context)
                is WebSearchToolProvider -> provider.definitions(context)
                is com.newoether.agora.assistant.DeviceToolProvider -> provider.minimalDefinitions(context)
                else -> emptyList()
            }
        }

    /**
     * Providers this session still exposes. A provider that maps to no group is never hidden, so a
     * provider added by an extension keeps behaving exactly as it did before grouping existed.
     */
    private fun enabledProviders(context: GenerationContext): List<ToolProvider> {
        if (context.noTools) return emptyList()
        val disabled = SessionToolGroup.fromIds(context.disabledToolGroups)
        if (disabled.isEmpty()) return providers
        return providers.filter { provider ->
            SessionToolGroup.of(provider)?.let { it !in disabled } ?: true
        }
    }

    private fun isGroupEnabled(group: SessionToolGroup, context: GenerationContext): Boolean =
        group !in SessionToolGroup.fromIds(context.disabledToolGroups)

    /**
     * Definitions per user-facing group, ignoring the session's disabled set. Selector only.
     * Low Context Mode sends only the compact Shell, Web and phone definitions, so the selector prices
     * exactly those instead of the full catalog the request never carries.
     */
    fun sessionToolGroups(
        context: GenerationContext,
        lowContextMode: Boolean = false,
    ): Map<SessionToolGroup, List<ToolDefinition>> {
        // Only the preview lists switchable tools even while their session group is off.
        val preview = context.copy(disabledToolGroups = emptySet())
        val groups = linkedMapOf<SessionToolGroup, MutableList<ToolDefinition>>()
        for (provider in providers) {
            val group = SessionToolGroup.of(provider) ?: continue
            val definitions = if (!lowContextMode) {
                provider.definitions(preview)
            } else {
                when (provider) {
                    is ShellToolProvider -> provider.minimalDefinitions(preview)
                    is WebSearchToolProvider -> provider.definitions(preview)
                    is com.newoether.agora.assistant.DeviceToolProvider -> provider.minimalDefinitions(preview)
                    else -> emptyList()
                }
            }
            groups.getOrPut(group) { mutableListOf() }.addAll(definitions)
        }
        return groups
    }

    override fun presentationMetadata(name: String, arguments: String?): ToolPresentationMetadata? {
        if (name.isBlank()) return null
        val canonicalName = BuiltInToolNames.canonical(name)
        for (provider in providers) {
            provider.presentationMetadata(canonicalName, arguments)?.let { return it }
        }
        return null
    }

    suspend fun semanticSearch(
        query: String,
        limit: Int,
        context: GenerationContext,
    ): List<Pair<MessageEntity, Float>> = providers.filterIsInstance<RagToolProvider>()
        .first()
        .semanticSearch(query, limit, context)

    /** Cleanup side effect only; it cannot authorize continuation or change runtime state. */
    suspend fun acknowledgeCommittedShellJobs(
        calls: List<ToolCallData>,
        context: GenerationContext,
    ) {
        providers.filterIsInstance<ShellToolProvider>()
            .firstOrNull()
            ?.acknowledgeCommittedJobs(calls, context)
    }

    /** Whether this call only looks something up. Also false for a call that cannot run at all. */
    fun onlyReads(name: String, arguments: String, context: GenerationContext): Boolean {
        val tool = BuiltInToolNames.canonical(name)
        val provider = provider(tool) ?: return false
        val input = readArguments(arguments) ?: return false
        return runCatching { provider.onlyReads(tool, fitted(input, tool, provider, context).toString(), context) }.getOrDefault(false)
    }

    /** Begins a lookup before its turn. Null if this call has to wait. */
    suspend fun early(name: String, arguments: String, context: GenerationContext, offered: Set<String>): ToolAttempt? {
        val tool = BuiltInToolNames.canonical(name)
        val provider = provider(tool) ?: return null
        if (!HarnessPart.TOGETHER.isOn || tool == READ_MORE || !provider.startsEarly(tool) || offered.none { BuiltInToolNames.canonical(it) == tool }) return null
        if (refusal(provider, name, context) != null || !onlyReads(name, arguments, context)) return null
        val definition = definition(tool, provider, context)
        val call = settled(readArguments(arguments) ?: return null, tool, definition, context)
        // The question for the server comes in its turn.
        if (onServer(tool) && definition != null && "server" in definition.required() && "server" !in call) return null
        return attempt(provider, name, tool, call.toString(), context)
    }

    fun turnBegins(chat: String) {
        jobs.begins(chat)
        slow.begins(chat)
    }

    /** [tell] brings lookups that end later to the chat. Without it, or if the user stopped the answer, they end now. */
    fun turnEnds(chat: String, run: String = chat, tell: ((chat: String, text: String) -> Unit)?) {
        jobs.ends(chat, run, tell?.let { say -> { done -> say(chat, done) } }) { one ->
            val wait = kotlinx.serialization.json.buildJsonObject {
                put("job_id", JsonPrimitive(one.id)); put("server", JsonPrimitive(one.server)); put("timeout_ms", JsonPrimitive(60_000))
            }
            provider(WAIT)?.executeOneShotResult(WAIT, wait.toString(), one.context)?.let { it.structuredContent ?: it.text }
        }
        slow.ends(chat, tell?.let { say -> { done -> say(chat, "${done.what} (${done.id})") } })
    }

    /** What the model should also know: what has become ready since. */
    fun news(context: GenerationContext): String? = context.conversationId?.let(slow::news)

    private fun provider(tool: String) = providers.firstOrNull { it.handles(tool) }

    private fun definition(tool: String, provider: ToolProvider, context: GenerationContext) =
        provider.definitions(context).firstOrNull { BuiltInToolNames.canonical(it.function.name) == tool }

    private fun fitted(input: JsonObject, tool: String, provider: ToolProvider, context: GenerationContext): JsonObject =
        settled(input, tool, definition(tool, provider, context), context)

    private val servers = CallServers()

    private fun settled(input: JsonObject, tool: String, definition: ToolDefinition?, context: GenerationContext): JsonObject {
        val arguments = fitArguments(input, definition ?: return input)
        return if (onServer(tool)) servers.settle(context.conversationId, tool, arguments, definition.required(), serverNames(tool, context)) else arguments
    }

    private fun onServer(tool: String) = tool.startsWith("shell_") || tool.startsWith("file_")
    private fun serverNames(tool: String, context: GenerationContext) = com.newoether.agora.tool.shellServerNames(
        context, standardOnly = tool.startsWith("shell_job_") || tool == "file_view_image",
    )

    /** Why this provider may not run now. */
    private fun refusal(provider: ToolProvider, name: String, context: GenerationContext): String? =
        com.newoether.agora.ears.EarsGate.refuse(context.conversationId, provider)
            ?: SessionToolGroup.of(provider)?.takeUnless { isGroupEnabled(it, context) }?.let { group ->
                "Error executing tool '$name': the ${group.id} tool group is disabled for this session"
            }

    /** A blocking provider must not pin the stream consumer forever, so the run is detached from whoever waits for it. */
    private suspend fun attempt(provider: ToolProvider, name: String, tool: String, arguments: String, context: GenerationContext) =
        ToolAttempt(currentCoroutineContext()) { tell ->
            var completed: ToolExecutionResult? = null
            provider.executeEvents(tool, arguments, context).collect { event ->
                if (event is ToolExecutionEvent.Completed) completed = event.result
                tell(event)
            }
            completed ?: ToolExecutionResult("Error executing tool '$name': provider ended without a result", isError = true)
        }

    /**
     * [early] is a run of this call that has already begun. With [patience], a lookup that takes long goes on in the
     * background, and the model gets an id instead of an error.
     */
    suspend fun execute(
        call: AuthorizedToolCall,
        early: ToolAttempt? = null,
        patience: Patience? = null,
        onEvent: suspend (ToolExecutionEvent) -> Unit,
    ): AuthorizedToolResult {
        var attempt = early
        try {
            val toolName = BuiltInToolNames.canonical(call.name)
            val authorizedNames = call.authorizedToolNames.mapTo(mutableSetOf(), BuiltInToolNames::canonical)
            fun failed(text: String) = call.result(ToolExecutionResult(text = text, isError = true))
            call.rejectionText?.let { return failed(it) }
            // Stand-in for a damaged call: never executed, answered with what was wrong.
            if (isMalformedToolCall(call.name)) return failed(malformedToolCallResultText(call.arguments))
            if (toolName !in authorizedNames) {
                val similar = similarTools(toolName, authorizedNames)
                return failed(
                    "Error executing tool '${call.name}': tool was not authorized for this provider pass. " +
                        if (similar.isEmpty()) "Use one of the offered tools." else "Did you mean ${similar.joinToString(" or ")}?",
                )
            }
            val input = readArguments(call.arguments)
                ?: return failed("Error executing tool '${call.name}': arguments are not a complete JSON object")
            val provider = provider(toolName) ?: return failed("Unknown tool: ${call.name}")
            refusal(provider, call.name, call.context)?.let { return failed(it) }

            val asksFirst = provider is com.newoether.agora.connectors.ConnectorToolProvider
            val executionTimeoutMs = toolExecutionTimeoutMs(
                toolName = toolName,
                // The user may first have to allow the action.
                defaultTimeoutMs = call.context.toolTimeoutMs +
                    if (asksFirst) com.newoether.agora.connectors.ConnectorToolProvider.QUESTION_MS else 0,
            )
            val definition = definition(toolName, provider, call.context)
            val arguments = settled(input, toolName, definition, call.context)
            if (definition != null && onServer(toolName)) {
                servers.ask(call.context.conversationId, toolName, arguments, definition.required(), serverNames(toolName, call.context))
                    ?.let { return call.result(it) }
            }
            val chat = call.context.conversationId
            fun ToolExecutionResult.fitted() = fitted(toolName, asksFirst, call, authorizedNames)
            val result = try {
                val running = attempt ?: attempt(
                    provider, call.name, toolName, arguments.toString(), call.context.copy(toolEffectIdentity = call.batchIdentity),
                ).also { attempt = it }
                running.listen(onEvent)
                if (patience == null || !HarnessPart.BACKGROUND.isOn || chat == null || toolName == READ_MORE || READ_MORE !in authorizedNames) {
                    withTimeout(executionTimeoutMs) { running.result.await() }
                } else {
                    // Who stays with it still does not lose it if it takes longer than a tool may.
                    running.inTime(if (stays()) Patience(Long.MAX_VALUE, Long.MAX_VALUE) else patience, call.context.toolTimeoutMs, chat) ?: run {
                        running.listen(null)
                        val slowOne = slow.put(chat, whatIs(provider, toolName, arguments), running) { it.fitted() }
                            // Too many are running. This one gets the time it always had.
                            ?: return@run withTimeout(executionTimeoutMs) { running.result.await() }
                        attempt = null
                        return call.result(slowOne.placeholder(stays()))
                    }
                }
            } catch (error: TimeoutCancellationException) {
                ToolExecutionResult("Error executing tool '${call.name}': timed out after ${executionTimeoutMs}ms", isError = true)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                ToolExecutionResult("Error executing tool '${call.name}': ${error.localizedMessage ?: "Unknown error"}", isError = true)
            }
            if (chat != null && toolName in TERMINAL_TOOLS) jobs.note(chat, result.structuredContent ?: result.text, call.context)
            val missing = definition?.takeIf { finalToolState(result, toolName) == ToolExecutionStates.FAILED }?.let { missingArguments(arguments, it) }
            return call.result(result.fitted().let { if (missing == null) it else it.copy(note = missing) })
        } finally {
            attempt?.cancel()
        }
    }

    /** Null if it is time to go on without it. The user may take as long as they like to answer a question. */
    private suspend fun ToolAttempt.inTime(patience: Patience, most: Long, chat: String): ToolExecutionResult? = coroutineScope {
        val enough = async {
            patience.wait(most)
            while (asking(chat)) delay(500)
        }
        try {
            select<ToolExecutionResult?> {
                result.onAwait { it }
                enough.onAwait { null }
            }
        } finally {
            enough.cancel()
        }
    }

    private fun whatIs(provider: ToolProvider, tool: String, arguments: JsonObject): String {
        val name = provider.presentationMetadata(tool, arguments.toString())?.displayName ?: tool
        val about = arguments.values.firstNotNullOfOrNull { value -> (value as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } }
        return name + about?.let { " “${it.lineSequence().first().take(80)}”" }.orEmpty()
    }

    private fun SlowTools.Slow.placeholder(stay: Boolean) = ToolExecutionResult(
        text = if (stay) "Still running, id=$id. Wait for it: read_more with this id, again if needed. Do not end your answer before you have the result." else "Still running, id=$id. Go on with what you have. read_more with this id waits for the result. If you answer without it, say what is missing; the result then comes to the chat by itself.",
        structuredContent = """{"background":true}""",
    )

    /** Files, pages and memories come in parts already. */
    private fun ToolExecutionResult.fitted(tool: String, connection: Boolean, call: AuthorizedToolCall, offered: Set<String>): ToolExecutionResult {
        val terminal = tool in TERMINAL_TOOLS
        if (!terminal && !connection && tool != com.newoether.agora.tool.McpToolProvider.CALL) return this
        val tidy = if (terminal && HarnessPart.TIDY.isOn) tidyTerminal(text) else text
        val chat = call.context.conversationId
        val fitted = fitResult(tidy, errors = terminal && HarnessPart.ERROR_LINES.isOn) { if (chat != null && "read_more" in offered) longResults.keep(chat, it) else null }
        // The user still sees all of it.
        return if (fitted == text) this else copy(text = fitted, displayText = displayText ?: text)
    }

    private fun AuthorizedToolCall.result(result: ToolExecutionResult) = AuthorizedToolResult(
        batchIdentity = batchIdentity,
        callId = callId,
        result = result,
    )
}

internal fun toolExecutionTimeoutMs(
    toolName: String,
    defaultTimeoutMs: Long,
): Long = when (BuiltInToolNames.canonical(toolName)) {
    "image_generate" -> Constants.IMAGE_GENERATION_TIMEOUT_MS
    // Ask User owns one configured deadline for its whole question set.
    "ask_user" -> Long.MAX_VALUE
    // The user may first have to allow the address.
    "web_fetch" -> defaultTimeoutMs + LinkGuard.LINK_QUESTION_MS
    "phone_claim", "phone_look", "device_call", "device_message", "device_reply" -> defaultTimeoutMs + Constants.SHELL_CONFIRM_TIMEOUT_MS
    "phone_do" -> maxOf(defaultTimeoutMs, com.newoether.agora.phone.PhoneNavigator.LIMIT_MS) + Constants.SHELL_CONFIRM_TIMEOUT_MS
    else -> defaultTimeoutMs
}

internal fun appendBoundedToolOutput(
    current: String?,
    delta: String,
    maxChars: Int = 32 * 1024,
): String {
    if (delta.isEmpty()) return current.orEmpty()
    val combined = current.orEmpty() + delta
    return if (combined.length <= maxChars) combined
    else combined.takeLast(maxChars)
}

internal fun finalToolState(result: ToolExecutionResult, originalToolName: String): String {
    val toolName = BuiltInToolNames.canonical(originalToolName)
    val protocol = result.structuredContent ?: result.text.takeUnless {
        toolName == "memory_read" || toolName == "active_memory_read" ||
            toolName == "skill_read" || toolName.startsWith("mcp_")
    }
    val resultObject = runCatching {
        Json.parseToJsonElement(protocol.orEmpty()).jsonObject
    }.getOrNull()
    val jobTool = toolName in setOf("shell_exec", "shell_job_get", "shell_job_wait", "shell_job_stop")
    val payload = if (jobTool) resultObject?.get("result") as? JsonObject ?: resultObject else resultObject
    if (result.structuredContent == CallServers.ASKS_SERVER) return ToolExecutionStates.EMPTY
    val errorCode = (payload?.get("error") as? JsonPrimitive)?.contentOrNull
        ?: (resultObject?.get("error") as? JsonPrimitive)?.contentOrNull
    if (errorCode == "no_results") return ToolExecutionStates.EMPTY
    val failedFlag = (payload?.get("failed") as? JsonPrimitive)?.content == "true" ||
        (resultObject?.get("failed") as? JsonPrimitive)?.content == "true"
    if (result.isError || failedFlag || !errorCode.isNullOrBlank()) {
        return ToolExecutionStates.FAILED
    }
    if (result.text.isEmpty() && result.structuredContent == null && result.images.isEmpty()) {
        return ToolExecutionStates.EMPTY
    }
    val jobState = if (jobTool) (payload?.get("state") as? JsonPrimitive)?.content?.lowercase() else null
    if (jobState == "stopped" || jobState == "interrupted") return ToolExecutionStates.STOPPED
    val isBackground = (resultObject?.get("background") as? JsonPrimitive)
        ?.content
        ?.toBooleanStrictOrNull() == true ||
        (
            jobState in setOf("running", "stopping", "settling") &&
                (payload?.get("job_id") ?: resultObject?.get("job_id")) != null
            )
    return if (isBackground) ToolExecutionStates.BACKGROUND_RUNNING
    else ToolExecutionStates.SUCCEEDED
}
