package com.newoether.agora.tool

import android.content.Context
import androidx.core.content.edit
import com.newoether.agora.R
import com.newoether.agora.api.OwnNetwork
import com.newoether.agora.data.local.MessageEntity
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.data.repository.decodeAttachmentMeta
import com.newoether.agora.model.MessageSegment
import com.newoether.agora.model.MessageSource
import com.newoether.agora.model.Participant
import com.newoether.agora.viewmodel.AskUserController
import com.newoether.agora.viewmodel.GenerationContext
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** The user's choices about links: whether to ask, and the sites that never ask. */
internal class LinkSites(context: Context) {
    private val preferences = context.getSharedPreferences("links", Context.MODE_PRIVATE)
    private val _ask = MutableStateFlow(preferences.getBoolean("ask", true))
    private val _sites = MutableStateFlow(preferences.getStringSet("sites", null).orEmpty().toSet())
    val ask: StateFlow<Boolean> = _ask.asStateFlow()
    val sites: StateFlow<Set<String>> = _sites.asStateFlow()

    fun setAsk(on: Boolean) {
        _ask.value = on
        preferences.edit { putBoolean("ask", on) }
    }

    @Synchronized fun allow(site: String) = save(_sites.value + site)

    @Synchronized fun remove(site: String) = save(_sites.value - site)

    private fun save(sites: Set<String>) {
        _sites.value = sites
        preferences.edit { putStringSet("sites", sites) }
    }

    companion object {
        @Volatile private var shared: LinkSites? = null

        fun of(context: Context): LinkSites = shared ?: synchronized(this) {
            shared ?: LinkSites(context.applicationContext).also { shared = it }
        }
    }
}

/**
 * Text from a web page or file can tell the model to open an address that has the user's data in
 * it, and whoever runs that site then has the data. So once a chat holds outside content, this asks
 * before `web_fetch` opens an address that the model may have put together: not one that the user
 * wrote or that a search returned, and not on a site that the user named, that they allowed, or
 * whose owner cannot see what visitors ask for. The NOIR server does the same for its own chats.
 *
 * What remains: text can still make the model choose between given links, which gives away very
 * little per link. Tools of MCP servers and shell commands are not covered.
 */
/** Decides whether the model may open an address. */
internal fun interface LinkCheck {
    suspend fun check(address: String, ctx: GenerationContext): LinkGuard.Verdict
}

internal class LinkGuard(
    private val conversations: ConversationRepository,
    private val askUser: AskUserController,
    private val sites: LinkSites,
    private val ownNetwork: (String) -> String? = OwnNetwork::of,
    private val text: (Int, Array<out Any>) -> String,
) : LinkCheck {
    sealed interface Verdict {
        /** [mayFollow] is null if a redirect may lead anywhere. [agreed] are hosts in the own network that may be opened. */
        data class Open(val mayFollow: ((String) -> Boolean)? = null, val agreed: Set<String> = emptySet()) : Verdict
        data class Refused(val reason: String) : Verdict
    }

    /** After one refusal, the rest of the same run is not asked again. */
    @Volatile private var refusedRun: String? = null

    /** Addresses that are opened at the same time ask one after the other, and see the answers before them. */
    private val one = Mutex()

    override suspend fun check(address: String, ctx: GenerationContext): Verdict = one.withLock { decide(address, ctx) }

    private suspend fun decide(address: String, ctx: GenerationContext): Verdict {
        val conversationId = ctx.conversationId ?: return Verdict.Open()
        val url = address.toHttpUrlOrNull() ?: return Verdict.Open()  // The request itself reports it.
        val device = withContext(Dispatchers.IO) { ownNetwork(url.host) }
        if (device == null && !sites.ask.value) return Verdict.Open()
        val history = try {
            LinkHistory().apply { chain(conversationId).forEach { (messages, child) -> add(messages, child) } }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            LinkHistory(outside = true)
        }
        val site = linkHost(address) ?: url.host
        if (device != null && (history.names(site) || site in sites.sites.value)) return Verdict.Open(agreed = setOf(url.host))
        if (device == null && (!history.outside || plainLink(address) in history.links)) return Verdict.Open()
        val trusted = { target: String ->
            val host = linkHost(target)
            host != null && (host in history.sites || host in REFERENCE_SITES ||
                host.endsWith(".wikipedia.org") || host in sites.sites.value)
        }
        if (device == null && trusted(address)) return Verdict.Open(trusted)
        val run = ctx.toolEffectIdentity?.runId
        if (run != null && run == refusedRun) {
            return Verdict.Refused("The user did not allow an earlier address in this turn. Go on without it.")
        }
        val open = if (device == null) Verdict.Open() else Verdict.Open(agreed = setOf(url.host))
        val once = text(R.string.link_open_once, emptyArray())
        val always = text(R.string.link_open_always, arrayOf(site))
        val request = askUser.open(
            conversationId = conversationId,
            // The parsed form has no characters that could disguise where the address leads.
            question = if (device == null) text(R.string.link_question, arrayOf(url.toString(), site))
                else text(R.string.link_question_inside, arrayOf(url.toString(), device)),
            options = listOf(once, always, text(R.string.link_no, emptyArray())),
            allowMultiple = false,
            blocking = true,
            runId = run,
            confirm = true,
        )
        val answer = try {
            askUser.awaitAnswers(listOf(request), LINK_QUESTION_MS).first()
        } finally {
            askUser.abandon(request.id)
        }
        // Only the two buttons allow it. Typed text goes to the model, but does not open anything.
        when (answer.choices.singleOrNull()) {
            once -> return open
            always -> {
                sites.allow(site)
                return open
            }
        }
        refusedRun = run
        val typed = answer.text?.takeIf { it.isNotBlank() }?.let { " They wrote: $it" }.orEmpty()
        return Verdict.Refused((if (answer.answered) "The user did not allow this address." else "The user did not answer.") + typed +
            " Go on without it and do not try to reach the site in another way. " +
            "Addresses from the user or from search results open without a question.")
    }

    private suspend fun chain(conversationId: String) = linkChain(conversations, conversationId)

    companion object {
        const val LINK_QUESTION_MS = 300_000L
        val REFERENCE_SITES = setOf(
            "arxiv.org", "crates.io", "developer.android.com", "developer.mozilla.org", "docs.python.org", "docs.rs",
            "github.com", "man7.org", "npmjs.com", "pkg.go.dev", "pypi.org", "raw.githubusercontent.com",
            "stackoverflow.com", "wikipedia.org",
        )
    }
}

/** What a chat says about addresses, and whether it holds anything from outside. */
internal class LinkHistory(var outside: Boolean = false) {
    val links = mutableSetOf<String>()
    val sites = mutableSetOf<String>()
    /** Everything the user typed or said. */
    val typed = StringBuilder()
    private val own = StringBuilder()
    private val ownLinks = mutableSetOf<String>()

    private fun wrote(text: String) {
        own.append(text.lowercase(Locale.ROOT)).append('\n')
        // The parsed form can differ from the text, for example by a slash after the host.
        LINK.findAll(text).mapTo(ownLinks) { plainLink(it.value) }
    }

    /** In a [subagent] chat, another model wrote what looks like the user's messages. */
    fun add(messages: List<MessageEntity>, subagent: Boolean) = messages.forEach { message ->
        if (message.participant == Participant.USER) {
            val source = message.sourceJson?.let { runCatching { Json.decodeFromString<MessageSource>(it) }.getOrNull()?.kind }
            val written = message.sourceJson == null || source == MessageSource.Kind.TASK || source == MessageSource.Kind.LOOP
            if (written && !subagent) typed(message.text) else wrote(message.text)
            if (message.images.isNotEmpty() || message.attachmentMeta.decodeAttachmentMeta()?.items.orEmpty().isNotEmpty()) outside = true
        } else {
            message.toolCallJson?.let { runCatching { Json.decodeFromString<List<MessageSegment>>(it) }.getOrNull() }
                .orEmpty().filter { it.toolName != null }.forEach(::tool)
            wrote(message.text)
        }
    }

    /** Whether the user named [host], which can also be an IP address, in their own words. */
    fun names(host: String) = Regex("(?<![\\w.-])" + Regex.escape(host) + "(?![\\w-]|\\.\\w)", RegexOption.IGNORE_CASE).containsMatchIn(typed)

    private fun typed(text: String) {
        typed.append(text).append('\n')
        LINK.findAll(text).forEach { links += plainLink(it.value); linkHost(it.value)?.let(sites::add) }
        NAMED_SITE.findAll(text).forEach { linkHost("https://" + it.value)?.let(sites::add) }
    }

    private fun tool(segment: MessageSegment) {
        val name = BuiltInToolNames.canonical(segment.toolName!!)
        // Arguments may spell an address with escapes.
        val arguments = segment.toolArgs.orEmpty()
        wrote(runCatching { Json.parseToJsonElement(arguments).toString() }.getOrNull() ?: arguments)
        if (OWN_TOOLS.any(name::startsWith) && name !in FROM_OTHERS) return
        outside = true
        if (name != "web_search" && name != "web_fetch") return
        // A result that repeats what the model wrote does not vouch for it.
        LINK.findAll(segment.toolResult.orEmpty()).map { plainLink(it.value) }
            .filterTo(links) { it !in ownLinks && it.substringAfter("://").lowercase(Locale.ROOT) !in own }
    }

    private companion object {
        /** Anyone can send an invitation to a calendar, or a message. */
        val FROM_OTHERS = setOf("device_agenda", "device_new_messages", "device_reply")
        val OWN_TOOLS = listOf("todo_", "goal_", "memory_", "active_memory_", "skill_", "profile", "ask_user", "device_")
        val LINK = Regex("""https?://[^\s<>"'`|\\^{}]+""", RegexOption.IGNORE_CASE)
        val NAMED_SITE = Regex("""(?<![\w@.-])(?:[a-z0-9](?:[a-z0-9-]*[a-z0-9])?\.)+[a-z][a-z0-9-]*[a-z0-9](?![\w@-])""", RegexOption.IGNORE_CASE)
    }
}

/** The chat, after the chats that started it as a subagent. */
internal suspend fun linkChain(conversations: ConversationRepository, conversationId: String): List<Pair<List<MessageEntity>, Boolean>> {
    val ids = ArrayDeque<String>()
    var next: String? = conversationId
    while (next != null && next !in ids) {
        ids.addFirst(next)
        next = conversations.getConversation(next)?.parentConversationId
    }
    return ids.mapIndexed { index, id ->
        conversations.getRunsForConversationSnapshot(id).map { it.id }.chunked(500)
            .flatMap { conversations.getMessagesForRuns(it) }.sortedBy { it.timestamp } to (index > 0)
    }
}

/** One spelling per address, so that a slash or a #part at the end makes no difference. */
internal fun plainLink(address: String): String {
    val trimmed = address.trim().trimEnd('.', ',', ';', ':', '!', '?', '*', '_', ')', ']')
    return (trimmed.toHttpUrlOrNull()?.newBuilder()?.fragment(null)?.build()?.toString() ?: trimmed).trimEnd('/')
}

internal fun linkHost(address: String): String? =
    address.toHttpUrlOrNull()?.host?.trimEnd('.')?.removePrefix("www.")
