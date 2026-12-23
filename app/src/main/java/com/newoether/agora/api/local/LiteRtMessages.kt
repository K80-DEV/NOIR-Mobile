package com.newoether.agora.api.local

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.ToolCall
import com.google.ai.edge.litertlm.ToolProvider
import com.google.ai.edge.litertlm.tool
import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.model.ChatMessage
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.math.BigDecimal
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** One turn of a chat in the shape `.litertlm` models expect. */
internal data class LiteRtTurn(
    val role: String,
    val text: String = "",
    val images: List<String> = emptyList(),
    val calls: List<LiteRtCall> = emptyList(),
    /** Tool name and result. */
    val results: List<Pair<String, String>> = emptyList(),
)

internal data class LiteRtCall(val name: String, val arguments: Map<String, Any?>)

/**
 * The same turns GGUF models get, with two differences. The results of parallel calls form one
 * turn, because only one can be sent as the newest. A call belongs to the text before it.
 */
internal fun liteRtTurns(messages: List<ChatMessage>): List<LiteRtTurn> {
    val turns = mutableListOf<LiteRtTurn>()
    for (message in messages) {
        val images = mutableListOf<String>()
        for (part in buildTemplateMessages(listOf(message), null, images)) {
            val last = turns.lastOrNull()
            when {
                part.role == "tool" -> {
                    val result = part.toolName.orEmpty() to part.content
                    if (last?.role == "tool") turns[turns.lastIndex] = last.copy(results = last.results + result)
                    else turns += LiteRtTurn("tool", results = listOf(result))
                }
                part.toolCalls.isNotEmpty() -> {
                    val calls = part.toolCalls.map { LiteRtCall(it.name, liteRtArguments(it.arguments)) }
                    if (last?.role == "assistant" && last.calls.isEmpty()) turns[turns.lastIndex] = last.copy(calls = calls)
                    else turns += LiteRtTurn("assistant", calls = calls)
                }
                message.text.isNotBlank() || images.isNotEmpty() ->
                    turns += LiteRtTurn(part.role, message.text, images.toList())
            }
        }
    }
    // An unfinished answer can only be continued by asking for it.
    if (turns.lastOrNull()?.role == "assistant") turns += LiteRtTurn("user", "Continue.")
    return turns
}

internal fun LiteRtTurn.toMessage(): Message = when (role) {
    "tool" -> Message.tool(Contents.of(results.map { (name, result) -> Content.ToolResponse(name, result) }))
    "assistant" -> Message.model(
        if (text.isBlank()) Contents.of(emptyList()) else Contents.of(text),
        calls.map { ToolCall(it.name, it.arguments) },
    )
    else -> Message.user(Contents.of(
        images.map(::imageContent) + listOfNotNull(text.takeIf(String::isNotBlank)?.let { Content.Text(it) }),
    ))
}

/** LiteRT decodes only JPEG and PNG reliably, so other formats are converted. */
private fun imageContent(path: String): Content {
    val start = File(path).inputStream().use { input -> ByteArray(4).also { input.read(it) } }
    if (isJpegOrPng(start)) return Content.ImageFile(path)
    val bitmap = BitmapFactory.decodeFile(path) ?: throw IOException("Image cannot be decoded")
    val bytes = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    bitmap.recycle()
    return Content.ImageBytes(bytes)
}

internal fun isJpegOrPng(start: ByteArray): Boolean =
    start.size >= 4 && (
        (start[0] == 0xFF.toByte() && start[1] == 0xD8.toByte()) ||
            (start[0] == 0x89.toByte() && String(start, 1, 3, Charsets.US_ASCII) == "PNG")
        )

/** What a model wrote as arguments may not be valid JSON. */
internal fun liteRtArguments(json: String): Map<String, Any?> =
    (runCatching { TEMPLATE_JSON.parseToJsonElement(json) }.getOrNull() as? JsonObject)
        ?.mapValues { it.value.toKotlin() }.orEmpty()

private fun JsonElement.toKotlin(): Any? = when (this) {
    JsonNull -> null
    is JsonObject -> mapValues { it.value.toKotlin() }
    is JsonArray -> map { it.toKotlin() }
    is JsonPrimitive -> if (isString) content else booleanOrNull ?: longOrNull ?: content.toDoubleOrNull() ?: content
}

internal fun liteRtArguments(arguments: Map<String, Any?>): String = arguments.toJson().toString()

private fun Any?.toJson(): JsonElement = when (this) {
    null -> JsonNull
    is Map<*, *> -> JsonObject(entries.associate { it.key.toString() to it.value.toJson() })
    is List<*> -> JsonArray(map { it.toJson() })
    is Boolean -> JsonPrimitive(this)
    // Some models write 3 as 3.0, which tools reject where they expect a whole number.
    is Number -> {
        val exact = toString().toBigDecimalOrNull()
        val whole = exact?.takeIf { it.stripTrailingZeros().scale() <= 0 && it.abs() <= BigDecimal(Long.MAX_VALUE) }
        JsonPrimitive(whole?.toLong() ?: exact ?: 0)
    }
    else -> JsonPrimitive(toString())
}

internal fun ToolDefinition.liteRtDescription(): String = buildJsonObject {
    put("name", function.name)
    put("description", function.description)
    put("parameters", TEMPLATE_JSON.encodeToJsonElement(
        com.newoether.agora.api.ToolParameters.serializer(), function.parameters,
    ))
}.toString()

/** NOIR runs the tools itself, after asking the user where needed. */
internal fun liteRtTool(description: String): ToolProvider = tool(object : OpenApiTool {
    override fun getToolDescriptionJsonString() = description
    override fun execute(paramsJsonString: String): String = error("Tools run in NOIR")
})
