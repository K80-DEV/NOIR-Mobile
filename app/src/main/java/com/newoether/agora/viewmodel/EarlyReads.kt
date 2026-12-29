package com.newoether.agora.viewmodel

import com.newoether.agora.api.StreamEvent
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/**
 * Lets a lookup begin as soon as the model has written it, while it is still writing the next one. Only what comes before
 * the first call that could change something. One object for each answer.
 */
internal class EarlyReads(
    now: () -> Long = { System.nanoTime() / 1_000_000 },
    private val begin: suspend (name: String, arguments: String) -> ToolAttempt?,
) {
    private class Call(var name: String, var arguments: String, var whole: Boolean) {
        var attempt: ToolAttempt? = null
        var refused = false
    }

    private val calls = LinkedHashMap<String, Call>()
    private val pace = ModelPace(now)

    /** A new request goes out. */
    fun requestBegins() {
        end()
        pace.requestBegins()
    }

    /** What fits this model as fast as it is now. */
    fun patience() = Patience.after(pace.roundMs())

    suspend fun hear(event: StreamEvent) {
        pace.hear(event)
        when (event) {
            is StreamEvent.ToolCallUpdate -> written(event.streamKey, event.name, event.arguments, whole = false)
            is StreamEvent.ToolCallRequest -> written(event.streamKey, event.name, event.arguments, whole = true)
            is StreamEvent.ToolCallsRequest -> event.calls.forEach { written(it.streamKey, it.name, it.arguments, whole = true) }
            is StreamEvent.Retrying, is StreamEvent.Error -> { end(); return }
            else -> return
        }
        var running = 0
        for (call in calls.values) {
            if (call.attempt == null) {
                if (call.refused || !call.whole && !call.looksWhole()) return
                call.attempt = begin(call.name, call.arguments)
                if (call.attempt == null) { call.refused = true; return }
            }
            if (++running >= MOST) return
        }
    }

    private fun written(key: String, name: String, arguments: String, whole: Boolean) {
        val call = calls.getOrPut(key) { Call(name, arguments, whole) }
        if (call.attempt != null) return
        call.name = name
        call.arguments = arguments
        call.whole = whole
    }

    /** Nothing can follow after the last bracket. An empty object may only be how a service begins. */
    private fun Call.looksWhole(): Boolean {
        // What is looked up is short. The text of a file is not checked again with every piece.
        if (arguments.length > LONGEST) return false
        val text = arguments.trim()
        return name.isNotBlank() && text.length > 2 && text.endsWith('}') && text.startsWith('{') && json(text) != null
    }

    /** Hands over the run for exactly this call. */
    fun take(call: StreamEvent.ToolCallRequest): ToolAttempt? {
        val early = calls[call.streamKey] ?: return null
        val attempt = early.attempt ?: return null
        if (early.name != call.name || json(early.arguments.ifBlank { "{}" }) != json(call.arguments.ifBlank { "{}" })) return null
        early.attempt = null
        early.refused = true
        return attempt
    }

    /** Ends what nobody took. */
    fun end() {
        calls.values.forEach { it.attempt?.cancel() }
        calls.clear()
    }

    private fun json(text: String): JsonElement? = runCatching { Json.parseToJsonElement(text) }.getOrNull()

    private companion object {
        const val MOST = 6
        const val LONGEST = 4_000
    }
}
