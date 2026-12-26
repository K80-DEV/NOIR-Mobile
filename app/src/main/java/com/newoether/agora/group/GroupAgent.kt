package com.newoether.agora.group

import com.newoether.agora.data.RequestUsageTracker
import com.newoether.agora.data.SpendingProvider
import com.newoether.agora.data.local.UsageLedgerSource
import com.newoether.agora.model.ModelId
import com.newoether.agora.api.ProviderConfig
import com.newoether.agora.api.StreamEvent
import com.newoether.agora.connectors.ConnectorToolProvider
import com.newoether.agora.data.ConversationSettings
import com.newoether.agora.data.local.ChatEntity
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.MessageStatus
import com.newoether.agora.model.Participant
import com.newoether.agora.model.RunEffectIdentity
import com.newoether.agora.model.ToolCallData
import com.newoether.agora.tool.BuiltInToolNames
import com.newoether.agora.tool.LinkCheck
import com.newoether.agora.tool.LinkGuard
import com.newoether.agora.tool.linkHost
import com.newoether.agora.tool.plainLink
import com.newoether.agora.util.Constants
import com.newoether.agora.viewmodel.AuthorizedToolCall
import com.newoether.agora.viewmodel.GenerationContext
import com.newoether.agora.viewmodel.GenerationToolExecutor
import com.newoether.agora.viewmodel.GenerationToolRoundBuilder
import com.newoether.agora.viewmodel.GenerationAdmissionSnapshot
import com.newoether.agora.viewmodel.ProviderPassOutcome
import com.newoether.agora.viewmodel.ProviderPassRunner
import com.newoether.agora.api.util.MALFORMED_TOOL_CALL_NAME
import com.newoether.agora.api.util.prepareMessages
import com.newoether.agora.viewmodel.resolveGenerationPromptTemplate
import com.newoether.agora.api.util.ContextTokenEstimator
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** Which of the app's tools belongs to what the user switches on for a group. Everything else does not exist there. */
internal object GroupTools {
    /** Tools that only say what there is, and need no question. */
    private val FREE = setOf("mcp_list_servers", "mcp_search_tools", "shell_list")

    private val KINDS = mapOf(
        GroupKind.WEB to setOf("web_search", "web_fetch"),
        // Reading only: an AI in a group does not change what NOIR remembers.
        GroupKind.MEMORY to setOf("memory_list", "memory_read", "active_memory_read", "conversation_search", "conversation_list", "conversation_read"),
        GroupKind.FILES to setOf("file_read", "file_write", "file_edit", "file_multi_edit", "file_glob", "file_grep", "file_view_image", "file_transfer"),
        GroupKind.COMMANDS to setOf("shell_list", "shell_exec", "shell_job_list", "shell_job_get", "shell_job_wait", "shell_job_stop"),
        GroupKind.SERVICES to setOf("mcp_list_servers", "mcp_search_tools", "mcp_call_tool"),
    )

    fun kindOf(name: String, isService: Boolean): GroupKind? =
        KINDS.entries.firstOrNull { BuiltInToolNames.canonical(name) in it.value }?.key ?: GroupKind.SERVICES.takeIf { isService }

    fun isOn(name: String, isService: Boolean, settings: GroupSettings): Boolean {
        val kind = kindOf(name, isService) ?: return false
        // Both the file tools and the commands need to know the devices.
        return settings.has(kind) || BuiltInToolNames.canonical(name) == "shell_list" && settings.files
    }

    fun isFree(name: String) = BuiltInToolNames.canonical(name) in FREE

    /** The arguments as the user reads them. */
    fun shown(arguments: String): String = ConnectorToolProvider.visible(
        runCatching {
            groupJson.parseToJsonElement(arguments.ifBlank { "{}" }).jsonObject.entries.joinToString("\n") { (key, value) ->
                "$key: " + ((value as? JsonPrimitive)?.contentOrNull ?: value.toString())
            }
        }.getOrDefault(arguments),
    )

    private val LINK = Regex("https?://[^\\s<>\"'`\\\\]+")

    /**
     * An address that nobody wrote here could carry data to whoever runs that site. So it is asked
     * about even while the web is allowed.
     */
    fun isNewAddress(url: String, seen: List<String>): Boolean {
        val host = linkHost(url)
        if (host in LinkGuard.REFERENCE_SITES || host?.endsWith(".wikipedia.org") == true) return false
        return seen.none { text -> LINK.findAll(text).any { plainLink(it.value) == plainLink(url) } }
    }

    /** The user saw this one address, so a redirect stays on its site. */
    val sameSite = LinkCheck { address, _ ->
        val site = linkHost(address)
        LinkGuard.Verdict.Open { target -> linkHost(target).let { it != null && (it == site || it in LinkGuard.REFERENCE_SITES) } }
    }
}

/** Runs one's own AI for a group chat: its own model, prompt and tools, outside of the normal chats. */
internal class GroupAgent(
    private val snapshot: suspend (conversationId: String, runId: String, model: String, settings: ConversationSettings) -> GenerationAdmissionSnapshot,
    private val selectedModel: () -> String,
    private val tools: GenerationToolExecutor,
    private val isService: (String) -> Boolean,
    private val preview: (name: String, arguments: String) -> String?,
) : GroupBrain {
    private val passes = ProviderPassRunner()
    private val rounds = GenerationToolRoundBuilder()

    /** The user's own system prompt as the group would see it: without memories and skills unless [personal]. */
    suspend fun ownPrompt(model: String, personal: Boolean): String = own(capture("group-preview", UUID.randomUUID().toString(), model), personal).orEmpty()

    private suspend fun capture(chat: String, run: String, model: String): GenerationAdmissionSnapshot {
        val chosen = model.ifBlank { selectedModel() }
        if (chosen.isBlank()) throw GroupException("Your AI has no model.")
        return snapshot(chat, run, chosen, ConversationSettings(lowContextModeEnabled = false))
    }

    private suspend fun own(all: GenerationAdmissionSnapshot, personal: Boolean): String? {
        val template = all.config.promptTemplate ?: return null
        val kept = if (personal) template else template.copy(activeMemory = "", memoryCatalog = "", skillCatalog = "")
        return resolveGenerationPromptTemplate(kept, all.selectedModelId).systemPrompt
    }

    override suspend fun answer(turn: GroupTurn): String? {
        val seat = turn.seat
        val chat = "group-${seat.id}"
        val run = UUID.randomUUID().toString()
        val all = capture(chat, run, seat.settings.model)
        val context = all.context.forGroup(seat.settings)
        val definitions = tools.definitions(context).filter { definition ->
            GroupTools.isOn(definition.function.name, isService(definition.function.name), seat.settings)
        }
        val config = all.config
        val system = GroupText.prompt(
            seat, if (seat.settings.prompt) own(all, turn.allowed(GroupKind.PERSONAL)) else null,
            turn.people, turn.allowed(GroupKind.PERSONAL), definitions.isNotEmpty(),
        )
        val fixed = ContextTokenEstimator.forModel(config.modelId) { null }.estimateFixed(
            systemPrompt = system, tools = definitions, initialUserPrompt = null,
            codeExecutionEnabled = false, googleSearchEnabled = false, openAiWebSearchEnabled = false,
        )
        val provider = all.providerInstances[config.providerName] ?: throw GroupException("Your AI has no model.")
        // What runs at the provider cannot be asked about, so it stays off here.
        val request = ProviderConfig(
            apiKey = config.apiKey, modelId = config.modelId, systemPrompt = system,
            maxContextWindow = (config.maxContextWindow - fixed).coerceAtLeast(1),
            thinkingEnabled = config.thinkingEnabled, thinkingLevel = config.thinkingLevel,
            thinkingBudgetEnabled = config.thinkingBudgetEnabled, thinkingBudgetTokens = config.thinkingBudgetTokens,
            openAiServiceTier = config.openAiServiceTier, responsesApiEnabled = config.responsesApiEnabled,
            anthropicCacheEnabled = config.anthropicCacheEnabled, anthropicCacheTtl = config.anthropicCacheTtl,
            baseUrl = config.baseUrl, tools = definitions, replayReasoningInHistory = config.replayReasoningInHistory,
            temperature = config.temperature, maxTokens = config.maxTokens, topP = config.topP,
            frequencyPenalty = config.frequencyPenalty, presencePenalty = config.presencePenalty,
            promptCacheKey = chat.takeIf { config.promptCacheKeyEnabled },
            sessionId = chat.takeIf { config.providerName in setOf(Constants.PROVIDER_OPENCODE_GO, Constants.PROVIDER_OPENCODE_ACCOUNT, Constants.PROVIDER_CHATGPT) },
        )
        val model = ModelId(config.providerName, config.modelId).prefixed
        var parent: String? = null
        val path = GroupText.history(seat.member, turn.messages).mapTo(mutableListOf()) { (mine, text) ->
            ChatMessage(
                id = UUID.randomUUID().toString(), parentId = parent, text = text, status = MessageStatus.SUCCESS,
                participant = if (mine) Participant.MODEL else Participant.USER,
            ).also { parent = it.id }
        }
        val names = definitions.mapTo(mutableSetOf()) { BuiltInToolNames.canonical(it.function.name) }
        // For links: what came up here, except for what the AI wrote.
        val seen = turn.messages.filterNot { it.member == seat.member && it.kind == "ai" }.mapTo(mutableListOf()) { it.text }
        for (pass in 0 until MOST_PASSES) {
            val identity = RunEffectIdentity(chat, 1, run, pass, "group-$pass")
            val text = StringBuilder()
            val usage = RequestUsageTracker()
            val outcome = passes.run(identity, SpendingProvider(provider, model), prepareMessages(path, request.maxContextWindow), request) { event ->
                usage.observe(event)
                when (event) {
                    is StreamEvent.TextChunk -> text.append(event.text)
                    is StreamEvent.Retrying -> if (event.resetCurrentAttempt) text.clear()
                    else -> Unit
                }
            }
            usage.record(config.providerName, model, UsageLedgerSource.CHAT)
            when (outcome) {
                is ProviderPassOutcome.CompletedText, is ProviderPassOutcome.Truncated -> return text.toString()
                is ProviderPassOutcome.Failed -> throw GroupException(outcome.error.userMessage())
                is ProviderPassOutcome.Cancelled -> throw CancellationException("stopped")
                is ProviderPassOutcome.CompletedToolCalls -> {
                    val results = outcome.calls.map { call -> use(call, identity, context, names, seen, turn, config.providerName) }
                    val round = rounds.build(parent, chat, run, config.modelId, config.providerName, results, emptyList())
                    path += round.pathMessages
                    parent = round.lastResultId
                }
            }
        }
        throw GroupException("Your AI used too many tools without an answer.")
    }

    private suspend fun use(
        asked: StreamEvent.ToolCallRequest, identity: RunEffectIdentity, context: GenerationContext, names: Set<String>,
        seen: MutableList<String>, turn: GroupTurn, providerName: String,
    ): ToolCallData {
        // The executor also understands the older names of tools. The question has to be about what really runs.
        val call = asked.copy(name = BuiltInToolNames.canonical(asked.name))
        val refusal = when (call.name) {
            in names -> allow(call, seen, turn)
            MALFORMED_TOOL_CALL_NAME -> null // Never runs; the executor explains what was wrong with it.
            else -> "Error: not done. This is not available in the shared chat."
        }
        val result = tools.execute(AuthorizedToolCall(identity, call.id, call.name, call.arguments, context, names, rejectionText = refusal)) {}.result
        val text = (result.structuredContent ?: result.text).let { if (it.length > MOST_RESULT) it.take(MOST_RESULT) + "\n[cut]" else it }
        if (refusal == null && call.name == "web_search") seen += text
        return ToolCallData(
            toolName = call.name, arguments = call.arguments, result = text, signature = call.signature, toolCallId = call.id,
            resultImages = result.images, responseOutputItems = call.responseOutputItems, responseOutputItemProvider = providerName,
        )
    }

    /** Null if the tool may run now. */
    private suspend fun allow(call: StreamEvent.ToolCallRequest, seen: List<String>, turn: GroupTurn): String? {
        val service = isService(call.name)
        val kind = GroupTools.kindOf(call.name, service) ?: return "Error: not done. This is not available in the shared chat."
        if (GroupTools.isFree(call.name)) return null
        // Looking up what a service can do changes nothing there.
        val shown = if (service) preview(call.name, call.arguments) ?: return null else GroupTools.shown(call.arguments)
        val address = if (call.name == "web_fetch") address(call.arguments) else null
        return turn.gate(kind, call.name, ConnectorToolProvider.visible(shown), once = address != null && GroupTools.isNewAddress(address, seen))
    }

    private fun address(arguments: String): String = runCatching {
        ((groupJson.parseToJsonElement(arguments) as JsonObject)["url"] as JsonPrimitive).contentOrNull
    }.getOrNull().orEmpty()

    private companion object {
        const val MOST_PASSES = 30
        const val MOST_RESULT = 100_000
    }
}

/** Only what was switched on for the group. Each provider also checks its own switch in the app's settings. */
internal fun GenerationContext.forGroup(settings: GroupSettings) = copy(
    phoneEnabled = false, phoneReady = false, subagentToolsEnabled = false, subagentDeleteEnabled = false, todoEnabled = false, goalEnabled = false,
    accessSavedMemories = accessSavedMemories && settings.memory, accessActiveMemory = accessActiveMemory && settings.memory,
    accessPastConversations = accessPastConversations && settings.memory,
    skillReadAccess = false, skillModifyAccess = false, skillCatalog = "",
    webSearchEnabled = webSearchEnabled && settings.web, imageGenEnabled = false, askUserEnabled = false, automationToolsEnabled = false,
    mcpToolsEnabled = mcpToolsEnabled && settings.services, shellEnabled = shellEnabled && (settings.files || settings.commands),
    disabledToolGroups = emptySet(),
)
