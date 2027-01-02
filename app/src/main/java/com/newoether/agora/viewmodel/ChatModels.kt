package com.newoether.agora.viewmodel

import android.content.Context
import android.net.ConnectivityManager
import android.os.SystemClock
import com.newoether.agora.api.GenerationError
import com.newoether.agora.api.LlmProvider
import com.newoether.agora.api.ProviderConfig
import com.newoether.agora.api.StreamEvent
import com.newoether.agora.data.SpendingGuard
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.util.Constants
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformWhile

/** The backup models of a chat, frozen with one Run. [names] holds the display name of every model. */
data class ChatBackups(
    val models: List<BackupModel>,
    val names: Map<String, String>,
    val retryCalls: Int,
    val retryMinutes: Int,
)

data class BackupModel(val id: String, val config: GenerationConfig, val acceptsVideo: Boolean)

/** One model with everything that a request to it needs. */
internal class ModelChoice(
    val id: String,
    /** The configured provider. Its [provider] can serve several. */
    val service: String,
    val provider: LlmProvider,
    val config: suspend () -> ProviderConfig,
    val project: (List<ChatMessage>, ProviderConfig) -> List<ChatMessage> = { messages, _ -> messages },
)

/** Remembers which chats a backup model answers at the moment. Forgotten when the app closes. */
internal class StandIns(private val clock: () -> Long = SystemClock::elapsedRealtime) {
    data class StandIn(val backup: String, val since: Long, val calls: Int = 0)

    private val chats = object : LinkedHashMap<Pair<String, String>, StandIn>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<String, String>, StandIn>) = size > MAX_CHATS
    }

    @Synchronized fun of(chat: String, main: String): StandIn? = chats[chat to main]

    @Synchronized fun isDue(standIn: StandIn, calls: Int, minutes: Int): Boolean =
        standIn.calls >= calls || clock() - standIn.since >= minutes * 60_000L

    /** [restart] starts the wait anew, because the chat's own model has just failed. */
    @Synchronized fun put(chat: String, main: String, backup: String, restart: Boolean) {
        val before = chats[chat to main]?.takeUnless { restart }
        chats[chat to main] = before?.copy(backup = backup) ?: StandIn(backup, clock())
    }

    @Synchronized fun count(chat: String, main: String, calls: Int) {
        chats.computeIfPresent(chat to main) { _, it -> it.copy(calls = it.calls + calls) }
    }

    @Synchronized fun clear(chat: String, main: String) { chats.remove(chat to main) }

    companion object {
        private const val MAX_CHATS = 64
        val shared = StandIns()
    }
}

/**
 * The chat's own model and its backups, as one provider.
 *
 * When a model fails for good, which is after its own retries, the next one answers the same request.
 * After the last backup the chat's own model gets one more turn. A backup then keeps answering until
 * enough tool calls or minutes have passed. The own model is tried again without retries, so a
 * service that is still down costs one request and no waiting.
 */
internal class ChatModels(
    private val chat: String,
    private val main: ModelChoice,
    private val backups: List<ModelChoice>,
    private val rules: ChatBackups?,
    /** False leaves a model out, because the phone is offline. */
    private val reachable: (ModelChoice) -> Boolean = { true },
    private val standIns: StandIns = StandIns.shared,
    /** Looks at the changes of the others. */
    private val reviewer: ModelChoice? = null,
) : LlmProvider {
    private class Turn(val model: ModelChoice, val probe: Boolean = false)

    private var turns = listOf(Turn(main))

    /** The model that answers now, or answered last. */
    var current: ModelChoice = main
        private set

    override val name: String get() = current.provider.name
    override val defaultBaseUrl: String get() = current.provider.defaultBaseUrl
    override val nativeTextParsingAuthoritative: Boolean get() = current.provider.nativeTextParsingAuthoritative

    override suspend fun fetchModels(apiKey: String, baseUrl: String?): List<String> =
        current.provider.fetchModels(apiKey, baseUrl)

    /** Chooses the order for the next request. Call this before [generateResponse]. */
    fun startRequest() {
        val standIn = rules?.let { standIns.of(chat, main.id) }
        val at = backups.indexOfFirst { it.id == standIn?.backup }
        turns = if (standIn == null || at < 0 || rules == null) {
            listOf(Turn(main)) + backups.map(::Turn)
        } else {
            val rotated = (backups.drop(at) + backups.take(at)).map(::Turn)
            if (standIns.isDue(standIn, rules.retryCalls, rules.retryMinutes)) listOf(Turn(main, probe = true)) + rotated
            else rotated
        }
        current = turns.first().model
    }

    /** A request on the side, which has nothing to do with the chat: no backup takes over, and [change] makes it what it should be. */
    fun aside(messages: List<ChatMessage>, change: (ProviderConfig) -> ProviderConfig): Flow<StreamEvent> = flow {
        val model = reviewer ?: current
        emitAll(SpendingGuard.guard(model.id, model.provider.generateResponse(messages, change(model.config()))))
    }

    /** Each model has a request of its own. If the caller gives an answer more room than usual, that counts for all of them. */
    private suspend fun ProviderConfig.withRoomOf(asked: ProviderConfig): ProviderConfig {
        val usual = main.config()
        if (asked.modelId != usual.modelId) return this
        val roomy = if (asked.maxTokens == null && usual.maxTokens != null) copy(maxTokens = null) else this
        return if (asked.thinkingLevel == usual.thinkingLevel && asked.thinkingBudgetTokens == usual.thinkingBudgetTokens) roomy
        else roomy.copy(thinkingLevel = asked.thinkingLevel, thinkingBudgetTokens = minOf(thinkingBudgetTokens, asked.thinkingBudgetTokens))
    }

    fun countToolCalls(calls: Int) {
        if (current !== main) standIns.count(chat, main.id, calls)
    }

    override fun generateResponse(messages: List<ChatMessage>, config: ProviderConfig): Flow<StreamEvent> = flow {
        val waiting = ArrayDeque(turns.drop(1))
        var turn = turns.first()
        var mainFailed = false
        // The own model closes the round, unless it failed in a way that waiting cannot repair.
        var mainAgain = backups.isNotEmpty()
        while (true) {
            val model = turn.model
            var failure: GenerationError? = null
            var thrown: Throwable? = null
            var retried = false
            flow { model.config().withRoomOf(config).let { emitAll(SpendingGuard.guard(model.id, model.provider.generateResponse(model.project(messages, it), it))) } }
                .catch { thrown = it; failure = GenerationError.Unknown(it) }
                .transformWhile { event ->
                    when {
                        event is StreamEvent.Error -> { failure = event.error; false }
                        event is StreamEvent.Retrying && turn.probe -> { failure = event.error ?: GenerationError.Timeout; false }
                        else -> {
                            if (event is StreamEvent.Retrying) retried = true
                            emit(event)
                            true
                        }
                    }
                }
                .collect { emit(it) }
            val error = failure
            // An answer that reached the output limit is an answer. The next request goes on with this model.
            if (error == null || error is GenerationError.OutputTruncated) {
                if (model === main) standIns.clear(chat, main.id)
                else standIns.put(chat, main.id, model.id, restart = mainFailed)
                if (error != null) emit(StreamEvent.Error(error))
                return@flow
            }
            if (model === main) {
                mainFailed = true
                if (!turn.probe) mainAgain = mainAgain && retried
            }
            var next: Turn? = null
            if (mayBeReplaced(error)) {
                while (next == null && waiting.isNotEmpty()) next = waiting.removeFirst().takeIf { reachable(it.model) }
                if (next == null && mainAgain && reachable(main)) {
                    mainAgain = false
                    next = Turn(main)
                }
            }
            if (next == null) {
                thrown?.let { throw it }
                emit(StreamEvent.Error(error))
                return@flow
            }
            turn = next
            current = next.model
            emit(
                StreamEvent.Retrying(
                    attempt = 1, maxAttempts = 1, resetCurrentAttempt = true, error = error,
                    switchingTo = rules?.names?.get(current.id) ?: current.id.substringAfter(':'),
                ),
            )
        }
    }

    /** A cut-off answer is an answer, and a refusal for its content is not a reason to ask elsewhere. */
    private fun mayBeReplaced(error: GenerationError): Boolean = when (error) {
        is GenerationError.OutputTruncated, GenerationError.Cancelled -> false
        is GenerationError.Api -> listOfNotNull(error.code, error.type, error.message).none { text ->
            CONTENT_REFUSALS.any { text.contains(it, ignoreCase = true) }
        }
        else -> true
    }
}

private val CONTENT_REFUSALS = listOf("content_policy", "content policy", "content_filter", "content filter")

/** Everything that [chatModels] takes from the running generation. */
internal class ChatModelsRequest(
    val modelName: String,
    val config: GenerationConfig,
    val context: GenerationContext,
    val conversationId: String,
    val providerConfig: ProviderConfig,
    val providers: Map<String, LlmProvider>,
    val online: () -> Boolean,
)

internal fun chatModels(provider: LlmProvider, request: ChatModelsRequest, paths: GenerationApiPathBuilder): ChatModels {
    val main = request.config
    val allowedTools = request.providerConfig.tools.orEmpty().mapTo(mutableSetOf()) { it.function.name }
    val backups = main.backups?.models.orEmpty().filter { it.id != request.modelName }.mapNotNull { backup ->
        val service = request.providers[backup.config.providerName] ?: return@mapNotNull null
        val config = backup.config.standingInFor(main)
        var ready: ProviderConfig? = null
        ModelChoice(backup.id, config.providerName, service, config = {
            ready ?: paths.providerConfig(
                GenerationApiPathRequest(
                    null, request.conversationId, config, request.context.copy(acceptsVideo = backup.acceptsVideo),
                ),
            ).let { built -> built.copy(tools = built.tools?.filter { it.function.name in allowedTools }) }
                .let { PromptCacheWatch.watch(it, request.conversationId, config.providerName) }
                .also { ready = it }
        }, project = config::project)
    }
    val reviewer = main.reviewer?.let { other ->
        val service = request.providers[other.config.providerName] ?: return@let null
        ModelChoice(other.id, other.config.providerName, service, {
            paths.providerConfig(GenerationApiPathRequest(null, request.conversationId, other.config, request.context))
        })
    }
    return ChatModels(
        chat = request.conversationId,
        main = ModelChoice(request.modelName, main.providerName, provider, { request.providerConfig }, main::project),
        backups = backups,
        rules = main.backups,
        reachable = { it.id.startsWith("${Constants.PROVIDER_LOCAL}:") || request.online() },
        reviewer = reviewer,
    )
}

/** True when unsure, so that a request is only left out when it cannot work. */
internal fun Context.isOnline(): Boolean =
    getSystemService(ConnectivityManager::class.java)?.let { it.activeNetwork != null } ?: true

/** A summary or a task brings its own instructions. They count for the backup as well. */
private fun GenerationConfig.standingInFor(main: GenerationConfig): GenerationConfig =
    if (main.requestResolver != null || main.lowContextModeEnabled) this
    else copy(
        effectiveSystemPrompt = main.effectiveSystemPrompt,
        userPrepend = main.userPrepend, userPostpend = main.userPostpend,
        assistantPrepend = main.assistantPrepend, assistantPostpend = main.assistantPostpend,
        promptTemplate = null, requestResolver = null, lowContextModeEnabled = false,
        codeExecutionEnabled = codeExecutionEnabled && main.codeExecutionEnabled,
        googleSearchEnabled = googleSearchEnabled && main.googleSearchEnabled,
        openAiWebSearchEnabled = openAiWebSearchEnabled && main.openAiWebSearchEnabled,
    )

private fun GenerationConfig.project(messages: List<ChatMessage>, using: ProviderConfig): List<ChatMessage> =
    if (using.requestResolver != null) messages
    else projectGenerationInputMessages(
        messages = messages,
        includeImages = using.includeImages, includeVideo = using.includeVideo,
        userPrepend = userPrepend, userPostpend = userPostpend,
        assistantPrepend = assistantPrepend, assistantPostpend = assistantPostpend,
        phoneMaxScreenshots = phoneMaxScreenshots,
    )
