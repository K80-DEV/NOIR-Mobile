package com.newoether.agora.helper

import com.newoether.agora.connectors.htmlText
import com.newoether.agora.connectors.parsed
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Finds sender, subject and text in the answers of the mail services, which all look different. */
internal object MailText {
    class Message(val sender: String, val address: String, val subject: String, val text: String, val thread: String, val messageId: String)

    private val ADDRESS = Regex("[A-Za-z0-9._%+'-]+@[A-Za-z0-9.-]+\\.[A-Za-z0-9-]{2,}")

    /** The answer as JSON, also if it was cut off because it is long. */
    fun whole(answer: String): JsonElement? = parsed(answer)?.takeIf { it is JsonObject || it is JsonArray } ?: answer.trimStart().takeIf { it.startsWith("{") || it.startsWith("[") }?.let { cut ->
        val text = cut.substringBeforeLast("\n[Cut after ")
        val open = ArrayDeque<Char>()
        var quoted = false
        var escaped = false
        for (sign in text) when {
            escaped -> escaped = false
            quoted -> if (sign == '\\') escaped = true else if (sign == '"') quoted = false
            sign == '"' -> quoted = true
            sign == '{' -> open.addLast('}')
            sign == '[' -> open.addLast(']')
            sign == '}' || sign == ']' -> open.removeLastOrNull()
        }
        // The cut can also go through an escaped sign such as \u00e4.
        val clean = if (quoted) text.replace(Regex("\\\\(u[0-9a-fA-F]{0,3})?$"), "") + "\"" else text
        parsed(clean + open.reversed().joinToString(""))
    }

    /** The first list of things with an id, wherever a service puts it. */
    fun rows(json: JsonElement): List<JsonObject>? = when (json) {
        is JsonArray -> json.filterIsInstance<JsonObject>().filter { "id" in it }.ifEmpty { json.firstNotNullOfOrNull(::rows) }
        is JsonObject -> json.values.firstNotNullOfOrNull(::rows)
        else -> null
    }

    private fun find(from: JsonElement?, vararg names: String): JsonElement? = when (from) {
        is JsonObject -> names.firstNotNullOfOrNull { from[it]?.takeIf { value -> value !is JsonNull } } ?: from.values.firstNotNullOfOrNull { if (it is JsonObject) find(it, *names) else null }
        is JsonArray -> find(from.firstOrNull { it is JsonObject }, *names)
        else -> null
    }

    private fun JsonElement?.words(): String = when (this) {
        is JsonPrimitive -> contentOrNull.orEmpty()
        is JsonArray -> (firstOrNull() as? JsonPrimitive)?.contentOrNull.orEmpty()
        else -> ""
    }

    fun message(answer: String, row: JsonObject): Message? {
        val json = whole(answer) as? JsonObject ?: return null
        fun both(vararg names: String) = find(json, *names) ?: find(row, *names)
        val from = both("from", "sender", "from.emailAddress")
        val address = from?.let { ADDRESS.find(it.toString())?.value }.orEmpty()
        val sender = find(from, "name").words().ifBlank { from.words().substringBefore('<').trim(' ', '"') }.ifBlank { address }
        val body = (json["bodyValues"] as? JsonObject)?.values.orEmpty().joinToString("\n") { (it as? JsonObject)?.get("value").words() }.trim()
            .ifEmpty { find(json, "text", "body.content", "content").words() }.ifEmpty { both("preview", "bodyPreview").words() }
        return Message(sender, address, both("subject").words(), plain(body), both("thread_id").words(), both("message-id", "messageId").words())
    }

    private fun plain(text: String) = (if (Regex("<(html|body|div|p|br|table)\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)) htmlText(text) else text)
        // Older mails below the answer were read when they came.
        .lineSequence().filter { !it.startsWith(">") }.joinToString("\n").trim().take(HelperReader.MOST_TEXT)
}
