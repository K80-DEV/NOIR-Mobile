package com.newoether.agora.tool

import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.api.ToolFunction
import com.newoether.agora.api.ToolParameters
import com.newoether.agora.api.ToolProperty
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.MessageGenerationBoundaryResolver
import com.newoether.agora.model.Participant
import com.newoether.agora.model.isContextCompact
import com.newoether.agora.model.isSuccessfulContextCompact
import com.newoether.agora.viewmodel.ChatNotebook
import com.newoether.agora.viewmodel.ChatPast
import com.newoether.agora.viewmodel.GenerationContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/** Opens what was compacted out of the chat it runs in, and only of that chat. */
internal class LookBackToolProvider(conversations: ConversationRepository) : ToolProvider {
    private val past = ChatPast(conversations)

    override fun onlyReads(name: String, arguments: String, ctx: GenerationContext) = true

    override fun handles(name: String): Boolean = name == NAME

    override fun definitions(ctx: GenerationContext): List<ToolDefinition> =
        if (ctx.lookBack == null || ctx.conversationId.isNullOrBlank()) emptyList() else listOf(DEFINITION)

    override suspend fun execute(name: String, arguments: String, ctx: GenerationContext): String {
        val settings = ctx.lookBack ?: return "Error: looking back is switched off in this chat."
        val conversation = ctx.conversationId?.takeIf { it.isNotBlank() } ?: return "Error: this only works inside a chat."
        val args = runCatching { Json.parseToJsonElement(arguments.ifBlank { "{}" }).jsonObject }.getOrNull() ?: return "Error: the arguments are not valid JSON."
        val query = args.text("query").take(200)
        val limit = ((args["limit"] as? JsonPrimitive)?.intOrNull ?: 10).coerceIn(1, 50)
        val messages = past.messages(conversation)
        val lines = when (val what = args.text("what").ifEmpty { "notebook" }) {
            "message" -> {
                val id = args.text("id")
                val text = messages.firstOrNull { it.id.length > 5 && (it.id == id || id.length >= 8 && it.id.startsWith(id)) }?.text
                    ?: return "Error: this chat has no such message. Search with what=messages first."
                val from = ((args["offset"] as? JsonPrimitive)?.intOrNull ?: 0).coerceIn(0, text.length)
                return text.substring(from, minOf(text.length, from + PAGE)) + if (text.length > from + PAGE) "\n\n(there is more: offset=${from + PAGE})" else ""
            }
            "notebook" -> {
                val now = messages.lastOrNull { it.isSuccessfulContextCompact() }?.let { ChatNotebook.read(it.text) }.orEmpty()
                val here = now.map { it.id }.toSet()
                // Lines that are gone, or did not fit any more, are still in the older compacted parts.
                val earlier = if (query.isEmpty()) emptyList() else messages.filter { it.isSuccessfulContextCompact() }.flatMap { ChatNotebook.read(it.text) }.filter { it.id !in here }.distinctBy { it.id }
                (earlier.map { it to " (not in the notebook any more)" } + now.map { it to "" }).filter { (line, _) -> line.text.contains(query, true) }
                    .takeLast(limit * 5).map { (line, note) -> "$line$note" }
            }
            "tools" -> messages.flatMap { message -> message.segments.orEmpty().filter { it.type == "tool" }.map { message to it } }
                .filter { (_, call) -> listOf(call.toolName, call.toolArgs, call.toolResult).any { it.orEmpty().contains(query, true) } }.takeLast(limit)
                .map { (message, call) -> "- ${message.time()} message ${message.short()}: ${call.toolName} ${ChatNotebook.short(call.toolArgs, 400)} → ${ChatNotebook.short(call.toolResult, 600)}" }
            "thinking" -> {
                if (settings.thinking == 0) return "The user has switched off looking at earlier thinking in this chat."
                messages.mapNotNull { message -> message.thoughts?.takeIf { it.isNotBlank() }?.let { message to it } }.takeLast(settings.thinking)
                    .filter { (_, thought) -> thought.contains(query, true) }.takeLast(limit).map { (message, thought) -> "- ${message.time()} message ${message.short()}: ${around(thought, query, 900)}" }
            }
            "messages" -> {
                val words = query.lowercase().split(' ').filter { it.isNotBlank() }
                messages.filter { message -> !message.isContextCompact() && message.text.isNotBlank() && message.text.lowercase().let { text -> words.all { it in text } } }.takeLast(limit)
                    .map { "- ${it.time()} ${if (it.participant == Participant.USER) (if (MessageGenerationBoundaryResolver.isRealUser(it)) "user" else "input") else "you"}, message ${it.short()}: ${around(it.text, words.firstOrNull().orEmpty(), 500)}" }
            }
            else -> return "Error: what must be notebook, tools, thinking, messages or message, not ${what.take(40)}."
        }
        if (lines.isEmpty()) return "Nothing found." + if (query.isNotEmpty()) " Try other words, or what=messages." else ""
        return lines.joinToString("\n").takeLast(PAGE) + "\n\nOpen a whole message with what=message and its id."
    }

    private fun ChatMessage.short() = id.take(ID)
    private fun ChatMessage.time() = TIME.format(Instant.ofEpochMilli(timestamp).atZone(ZoneId.systemDefault()))
    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()

    private fun around(text: String, word: String, chars: Int): String {
        val at = if (word.isEmpty()) 0 else (text.indexOf(word, ignoreCase = true) - chars / 3).coerceAtLeast(0)
        return (if (at > 0) "…" else "") + ChatNotebook.short(text.substring(at), chars)
    }

    internal companion object {
        const val NAME = "look_back"
        private const val PAGE = 16_000
        private const val ID = 18
        private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
        private val DEFINITION = ToolDefinition(
            function = ToolFunction(
                name = NAME,
                description = "Look at the part of this chat that was summed up: notebook (facts, decisions, people, files, open tasks), tools (earlier calls with " +
                    "their results), thinking (your earlier reasoning), messages (search the original text) or message (one of them in full). " +
                    "Use it before you guess or ask for something again.",
                parameters = ToolParameters(
                    properties = mapOf(
                        "what" to ToolProperty("string", "notebook, tools, thinking, messages or message."),
                        "query" to ToolProperty("string", "Words to look for. Empty shows the newest."),
                        "id" to ToolProperty("string", "Only for message: its id."),
                        "offset" to ToolProperty("integer", "Only for message: start at this character."),
                        "limit" to ToolProperty("integer", "At most this many results (1-50, default 10)."),
                    ),
                    required = listOf("what"),
                ),
            ),
        )
    }
}
