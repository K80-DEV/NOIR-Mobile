package com.newoether.agora.tool

import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.api.ToolFunction
import com.newoether.agora.api.ToolParameters
import com.newoether.agora.api.ToolProperty
import com.newoether.agora.viewmodel.GenerationContext
import com.newoether.agora.viewmodel.LongResults
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject

/** Opens the part of a long result that was left out. [others] says whether a connection is on. */
internal class ReadMoreToolProvider(
    private val results: LongResults,
    private val others: (GenerationContext) -> Boolean = { false },
) : ToolProvider {
    override fun handles(name: String): Boolean = name == NAME

    override fun definitions(ctx: GenerationContext): List<ToolDefinition> =
        if (ctx.conversationId.isNullOrBlank() || !(ctx.shellEnabled || ctx.mcpToolsEnabled || others(ctx))) emptyList() else listOf(DEFINITION)

    override suspend fun execute(name: String, arguments: String, ctx: GenerationContext): String {
        val args = runCatching { Json.parseToJsonElement(arguments.ifBlank { "{}" }).jsonObject }.getOrNull()
            ?: return "Error: the arguments are not valid JSON."
        fun text(key: String) = (args[key] as? JsonPrimitive)?.contentOrNull.orEmpty()
        val text = results.open(ctx.conversationId.orEmpty(), text("id").trim())
            ?: return "Error: that result is not kept any more. Run the tool again and ask for a smaller part."
        val find = text("find")
        if (find.isNotBlank()) {
            var offset = 0
            val hits = text.split('\n').mapNotNull { line ->
                val here = line.indexOf(find, ignoreCase = true)
                val start = offset
                offset += line.length + 1
                if (here < 0) null else {
                    val from = (here - 150).coerceAtLeast(0)
                    "offset ${start + from}: ${line.substring(from, minOf(line.length, here + find.length + 150))}"
                }
            }
            if (hits.isEmpty()) return "Nothing in it contains “${find.take(80)}”."
            return hits.take(HITS).joinToString("\n") + if (hits.size > HITS) "\n(${hits.size - HITS} more)" else ""
        }
        val from = ((args["offset"] as? JsonPrimitive)?.intOrNull ?: 0).coerceIn(0, text.length)
        val end = minOf(text.length, from + PAGE)
        return text.substring(from, end) + if (end < text.length) "\n\n[${text.length - end} characters follow: offset=$end]" else "\n\n[end]"
    }

    private companion object {
        const val NAME = "read_more"
        const val PAGE = 16_000
        const val HITS = 40
        val DEFINITION = ToolDefinition(function = ToolFunction(
            name = NAME,
            description = "Read the part of a long tool result that was left out.",
            parameters = ToolParameters(
                properties = mapOf(
                    "id" to ToolProperty("string", "The id given in the result."),
                    "offset" to ToolProperty("integer", "Character to start at."),
                    "find" to ToolProperty("string", "Only list the lines with this text."),
                ),
                required = listOf("id"),
            ),
        ))
    }
}
