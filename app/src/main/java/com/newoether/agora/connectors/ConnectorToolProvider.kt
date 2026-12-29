package com.newoether.agora.connectors

import com.newoether.agora.assistant.addressesIn
import com.newoether.agora.profile.Outgoing
import com.newoether.agora.profile.Signer
import com.newoether.agora.R
import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.tool.ToolExecutionResult
import com.newoether.agora.tool.ToolPresentationMetadata
import com.newoether.agora.tool.ToolProvider
import com.newoether.agora.viewmodel.AskUserController
import com.newoether.agora.viewmodel.GenerationContext
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * One tool for each connected service, and nothing for the others. What the user wants to decide
 * themselves becomes a question in the chat, as on the NOIR server.
 */
internal class ConnectorToolProvider(
    private val connectors: Connectors,
    private val askUser: AskUserController,
    private val text: (Int, Array<out Any>) -> String,
    private val now: () -> Long = android.os.SystemClock::elapsedRealtime,
    /** False if the user has already been asked elsewhere, with [preview]. What is off stays off. */
    private val asksItself: Boolean = true,
    private val signer: Signer? = null,
) : ToolProvider {
    private data class Grant(val chat: String, val connection: String, val entry: ConnectorEntry, val what: String)

    private val granted = ConcurrentHashMap<Grant, Long>()

    /** After one refusal, the rest of the same run is not asked again. */
    @Volatile private var refusedRun: String? = null

    /** What the user wants to be asked about waits for its turn. */
    override fun onlyReads(name: String, arguments: String, ctx: GenerationContext): Boolean {
        val entry = connectors.active(name) ?: return false
        val input = parsed(arguments.ifBlank { "{}" }) as? JsonObject ?: return false
        val action = input["action"]?.plain?.trim().orEmpty()
        if (action == "find") return true
        val call = ConnectorCall.resolve(connectors.service(entry), action, connectorArguments(input["args"]), input["text"].text)
        return call.kind == ActionKind.READ && entry.permissions.allowed(call.kind, call.area) == ConnectorPermissions.ALLOW
    }

    override fun handles(name: String) = name in connectors.entries.value

    override fun definitions(ctx: GenerationContext): List<ToolDefinition> =
        connectors.entries.value.filterValues { it.enabled && it.service in connectors.catalogue.services }.map { (id, entry) ->
            val label = entry.label.ifBlank { if (id == entry.service) "" else entry.address }
            connectorTool(connectors.service(entry), id, entry.permissions, label)
        }

    override fun presentationMetadata(name: String, arguments: String?): ToolPresentationMetadata? =
        if (handles(name)) ToolPresentationMetadata(connectors.title(name)) else null

    override suspend fun execute(name: String, arguments: String, ctx: GenerationContext): String =
        executeOneShotResult(name, arguments, ctx).text

    override suspend fun executeOneShotResult(name: String, arguments: String, ctx: GenerationContext): ToolExecutionResult = try {
        val input = parsed(arguments.ifBlank { "{}" }) as? JsonObject ?: throw wrong("the arguments are not valid JSON.")
        ToolExecutionResult(act(name, input, ctx))
    } catch (known: ConnectorException) {
        ToolExecutionResult(known.message.orEmpty(), isError = true)
    }

    /** What a call would do, for the user. Null if it does nothing outside. */
    fun preview(id: String, arguments: String): String? = runCatching {
        val input = parsed(arguments.ifBlank { "{}" }) as JsonObject
        val action = input["action"]?.plain?.trim().orEmpty()
        if (action == "find") null
        else ConnectorCall.resolve(connectors.service(connectors.active(id)!!), action, connectorArguments(input["args"]), input["text"].text).preview()
    }.getOrElse { arguments }

    private suspend fun act(id: String, input: JsonObject, ctx: GenerationContext): String {
        val entry = connectors.active(id) ?: throw wrong("${connectors.title(id)} is not connected any more.")
        val service = connectors.service(entry)
        val action = input["action"]?.plain?.trim().orEmpty()
        val given = connectorArguments(input["args"])
        val mails = action.endsWith("send") || action.endsWith("reply")
        val args = if (mails) JsonObject(given - "signoff") else given
        val long = input["text"].text
        if (action == "find") return service.find(args["words"]?.plain ?: args.values.firstOrNull()?.plain ?: long.orEmpty())
        val call = signed(entry, id, ConnectorCall.resolve(service, action, args, long), given["signoff"].text.takeIf { mails })
        when (entry.permissions.allowed(call.kind, call.area)) {
            ConnectorPermissions.ALLOW -> Unit
            ConnectorPermissions.ASK -> if (asksItself) ask(id, entry, call, ctx)
            else -> throw ConnectorException(ConnectorException.Kind.OTHER, call.refusal())
        }
        // The answer may have taken minutes. What the user changed in the meantime counts.
        val current = connectors.active(id)
        if (current == null || current.identity() != entry.identity() ||
            current.permissions.allowed(call.kind, call.area) == ConnectorPermissions.OFF
        ) throw wrong("the connection was changed. Nothing was done.")
        return connectors.run(id, call, input["fields"].text)
    }

    /** A mail gets the user's sign-off before they are asked, so they read what really goes out. */
    private suspend fun signed(entry: ConnectorEntry, id: String, call: ConnectorCall, wanted: String?): ConnectorCall {
        val text = call.args["text"].text
        if (signer == null || text == null || call.kind != ActionKind.SEND || call.area !in MAIL_AREAS) return call
        val names = call.args["to"].let { to -> (to as? JsonArray)?.map { it.plain } ?: to?.plain.orEmpty().split(',', ';') }
            .flatMap { it.replace("\"", "").split('<', '>') }.map { it.trim() }.filter { it.isNotEmpty() }
        val accounts = addressesIn(listOf(connectors.title(id), entry.user, entry.account, entry.label).joinToString(" ")) + call.args["from"].text.orEmpty()
        val whole = signer.sign(text, Outgoing("email", accounts, names), wanted)
        return ConnectorCall.resolve(call.service, call.action, JsonObject(call.args + ("text" to JsonPrimitive(whole))))
    }

    /** Whatever makes it the same account at the same place. */
    private fun ConnectorEntry.identity() = ConnectorEntry(service = service, address = address, user = user)

    /** Returns if the user allows [call], and throws otherwise. */
    private suspend fun ask(id: String, entry: ConnectorEntry, call: ConnectorCall, ctx: GenerationContext) {
        val chat = ctx.conversationId ?: throw wrong("not done. The user has to allow this, and here they cannot be asked.")
        val lasting = call.kind <= ActionKind.SEND
        val grant = Grant(chat, id, entry.identity(), if (call.isRequest) "${call.method} ${call.path}" else call.action)
        if (lasting && (granted[grant] ?: Long.MIN_VALUE) > now()) return
        val run = ctx.toolEffectIdentity?.runId
        if (run != null && run == refusedRun) throw wrong("not done. The user did not approve an earlier request in this turn. Do not retry.")
        val once = text(R.string.connector_allow_once, emptyArray())
        val minutes = text(R.string.connector_allow_minutes, arrayOf(MINUTES))
        val question = visible(text(R.string.connector_question, arrayOf(connectors.title(id), text(call.kind.label, emptyArray()), call.preview())))
        if (question.length > MOST_TEXT) throw wrong("not done. This is too long for the user to review. Split it into smaller steps.")
        val request = askUser.open(
            conversationId = chat,
            question = question,
            options = listOfNotNull(once, minutes.takeIf { lasting }, text(R.string.connector_allow_no, emptyArray())),
            allowMultiple = false,
            blocking = true,
            confirm = true,
            runId = run,
        )
        val answer = try {
            askUser.awaitAnswers(listOf(request), QUESTION_MS).first()
        } finally {
            askUser.abandon(request.id)
        }
        // Only the two buttons allow it. Typed text goes to the model, but does not allow anything.
        when (answer.choices.singleOrNull()) {
            once -> return
            minutes -> if (lasting) {
                granted.values.removeIf { it < now() }
                granted[grant] = now() + MINUTES * 60_000L
                return
            }
        }
        refusedRun = run
        val typed = answer.text?.takeIf { it.isNotBlank() }?.let { " They wrote: $it" }.orEmpty()
        throw wrong("not done. " + (if (answer.answered) "The user did not allow this." else "The user did not answer.") + typed +
            " Do not retry and do not try another way to do the same thing.")
    }

    internal companion object {
        const val QUESTION_MS = 300_000L
        const val MINUTES = 15

        /** Where an action that sends takes a sign-off. */
        val MAIL_AREAS = setOf("Mail", "Drafts and sending")
        private const val MOST_TEXT = 100_000

        val ActionKind.label get() = when (this) {
            ActionKind.READ -> R.string.connector_kind_read
            ActionKind.CHANGE -> R.string.connector_kind_change
            ActionKind.SEND -> R.string.connector_kind_send
            ActionKind.DELETE -> R.string.connector_kind_delete
            ActionKind.SECRETS -> R.string.connector_kind_secrets
        }

        /** Shows characters that could hide or reorder what the user reads. */
        fun visible(text: String): String = buildString {
            for (c in text) {
                val type = Character.getType(c).toByte()
                val hides = type == Character.CONTROL || type == Character.FORMAT || type == Character.LINE_SEPARATOR || type == Character.PARAGRAPH_SEPARATOR
                if (hides && c !in "\n\t") append("\\u%04x".format(c.code)) else append(c)
            }
        }
    }
}
