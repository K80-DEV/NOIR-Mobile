package com.newoether.agora.viewmodel

import com.newoether.agora.api.ToolDefinition
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/*
 * Small models often nearly get a call right. What they meant is clear, so it is done instead of sent back. Nothing is
 * guessed here: a value is only moved to the name or the type that the tool knows.
 */

private val FENCE = Regex("^```\\w*\\s*|\\s*```$")
private val LAST_COMMA = Regex("\"(?:[^\"\\\\]|\\\\.)*\"|,(?=\\s*[}\\]])", RegexOption.DOT_MATCHES_ALL)

/** The arguments of a call, also with one of the usual small mistakes in the JSON. Null if they cannot be read. */
internal fun readArguments(text: String): JsonObject? {
    var plain = text.trim()
    if (plain.isEmpty()) return JsonObject(emptyMap())
    if (plain.startsWith("```")) plain = plain.replace(FENCE, "").trim()
    val tries = sequenceOf(
        { plain },
        { LAST_COMMA.replace(plain) { if (it.value == ",") "" else it.value } },
        { insideQuotes(plain) },
    )
    for (attempt in tries) {
        val value = runCatching { Json.parseToJsonElement(attempt()) }.getOrNull()
        if (value is JsonObject) return value
        // An object that was packed into a string.
        if (value is JsonPrimitive && value.isString) {
            runCatching { Json.parseToJsonElement(value.content) as? JsonObject }.getOrNull()?.let { return it }
        }
    }
    return null
}

/** Line breaks and tabs inside a text have to be escaped, and are often not. */
private fun insideQuotes(text: String): String = buildString(text.length + 16) {
    var quoted = false
    var escaped = false
    for (c in text) {
        when {
            escaped -> { append(c); escaped = false }
            c == '\\' && quoted -> { append(c); escaped = true }
            c == '"' -> { append(c); quoted = !quoted }
            quoted && c == '\n' -> append("\\n")
            quoted && c == '\r' -> append("\\r")
            quoted && c == '\t' -> append("\\t")
            else -> append(c)
        }
    }
}

private val OTHER_NAMES = mapOf(
    "path" to listOf("file_path", "filename", "file"),
    "file_path" to listOf("path", "filename", "file"),
    "command" to listOf("cmd", "script"),
    "query" to listOf("q", "search", "search_query"),
    "old_string" to listOf("old_str", "old_text"),
    "new_string" to listOf("new_str", "new_text"),
    "old_text" to listOf("old_string", "old_str"),
    "new_text" to listOf("new_string", "new_str"),
    "content" to listOf("contents", "file_text", "text"),
    "pattern" to listOf("regex"),
    "url" to listOf("link", "uri"),
    "workdir" to listOf("cwd"),
    "tool_id" to listOf("tool", "tool_name"),
    "arguments" to listOf("args", "input", "parameters"),
)

private fun plainName(name: String) = name.lowercase().filter(Char::isLetterOrDigit)

private data class Field(val type: String?, val items: String?)

private fun ToolDefinition.fields(): Map<String, Field> {
    val schema = function.parameters.schema
        ?: return function.parameters.properties.mapValues { Field(it.value.type, it.value.items?.type) }
    fun type(of: JsonElement?) = ((of as? JsonObject)?.get("type") as? JsonPrimitive)?.contentOrNull
    return (schema["properties"] as? JsonObject).orEmpty().mapValues { (_, field) -> Field(type(field), type((field as? JsonObject)?.get("items"))) }
}

internal fun ToolDefinition.required(): List<String> = function.parameters.schema?.let { schema ->
    (schema["required"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
} ?: function.parameters.required

/** Puts [arguments] under the names and into the types that the tool knows. */
internal fun fitArguments(arguments: JsonObject, tool: ToolDefinition): JsonObject {
    val fields = tool.fields()
    if (fields.isEmpty()) return arguments
    val fitted = LinkedHashMap(arguments)
    for (name in fields.keys) {
        if (name in fitted) continue
        val wanted = setOf(plainName(name)) + OTHER_NAMES[name].orEmpty().map(::plainName)
        fitted.keys.filter { it !in fields && plainName(it) in wanted }.singleOrNull()?.let { fitted[name] = fitted.remove(it)!! }
    }
    for ((name, value) in fitted.toMap()) fields[name]?.let { fitted[name] = value.fit(it) }
    return if (fitted == arguments) arguments else JsonObject(fitted)
}

private fun JsonElement.fit(field: Field): JsonElement {
    if (this is JsonNull) return this
    if (field.type == "array" && this !is JsonArray) {
        val text = (this as? JsonPrimitive)?.takeIf { it.isString }?.content
        (text?.let { runCatching { Json.parseToJsonElement(it) }.getOrNull() } as? JsonArray)?.let { return it }
        return if (this is JsonObject && field.items == "object" || text != null && field.items == "string") JsonArray(listOf(this)) else this
    }
    val one = this as? JsonPrimitive ?: return this
    if (!one.isString) return when {
        field.type == "string" -> JsonPrimitive(one.content)
        field.type == "integer" && one.content.endsWith(".0") -> one.content.dropLast(2).toLongOrNull()?.let(::JsonPrimitive) ?: this
        else -> this
    }
    val text = one.content.trim()
    return when (field.type) {
        "integer" -> text.removeSuffix(".0").toLongOrNull()?.let(::JsonPrimitive)
        "number" -> text.toDoubleOrNull()?.takeIf(Double::isFinite)?.let(::JsonPrimitive)
        "boolean" -> text.lowercase().toBooleanStrictOrNull()?.let(::JsonPrimitive)
        "object" -> runCatching { Json.parseToJsonElement(text) as? JsonObject }.getOrNull()
        else -> null
    } ?: this
}

/** Told after a call failed for which something was missing. Null if nothing was. */
internal fun missingArguments(arguments: JsonObject, tool: ToolDefinition): String? {
    val required = tool.required()
    val missing = required.filter { arguments[it] == null || arguments[it] is JsonNull }
    if (missing.isEmpty()) return null
    val takes = tool.fields().entries.take(20).joinToString { (name, field) ->
        name + " (" + (field.type ?: "any") + (if (name in required) "" else ", optional") + ")"
    }
    return "Missing: ${missing.joinToString()}. ${tool.function.name} takes: $takes."
}

/** Notices when a model runs in a circle. One object for each answer. */
internal class RepeatedCalls {
    private val seen = HashMap<Pair<String, String>, Pair<Int, Int>>()

    fun note(name: String, arguments: String, result: String): String? {
        val before = seen[name to arguments]
        val times = if (before?.first == result.hashCode()) before.second + 1 else 1
        seen[name to arguments] = result.hashCode() to times
        if (times < 3 || !com.newoether.agora.viewmodel.work.HarnessPart.REPEATED.isOn || name in WAITING || name.startsWith("agent_")) return null
        return "The same call gave the same result $times times now. Do something else, or tell the user what is in the way."
    }

    private companion object {
        /** Asking these again is how one waits. */
        val WAITING = setOf("shell_job_get", "shell_job_wait", "shell_job_list", "phone_look", "device_heard", "device_new_messages", "read_more")
    }
}
