package com.newoether.agora.viewmodel

import com.newoether.agora.tool.ToolExecutionResult
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Asks which server a call is for when the model left it out or wrote a name that no server has.
 *
 * NOIR never chooses one: a command on the wrong computer can do harm. Nothing runs before the model has named the
 * server. The call is kept meanwhile, so the model does not have to write a whole file again.
 */
internal class CallServers {
    private class Kept(val tool: String, val call: JsonObject)

    private val chats = object : LinkedHashMap<String, ArrayDeque<Kept>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: Map.Entry<String, ArrayDeque<Kept>>) = size > 20
    }

    /** The call with what was kept of it. Changes nothing, so it may be asked at any time. */
    @Synchronized
    fun settle(chat: String?, tool: String, given: JsonObject, required: List<String>, servers: List<String>): JsonObject {
        val server = named(given, servers) ?: return given
        val named = JsonObject(given + (SERVER to JsonPrimitive(server)))
        val missing = required.filter { it !in given }
        if (missing.isEmpty()) return named
        val whole = chats[chat].orEmpty().filter { it.tool == tool && missing.all { name -> name in it.call } && named.agrees(it.call) }
        return whole.singleOrNull()?.let { JsonObject(it.call + named) } ?: named
    }

    /** The question for a call that names no server, or null if it can run. */
    @Synchronized
    fun ask(chat: String?, tool: String, call: JsonObject, required: List<String>, servers: List<String>): ToolExecutionResult? {
        if (SERVER !in required || servers.size < 2) return null
        if (named(call, servers) != null) {
            // It runs now, so it is not needed any more.
            if (required.all { it in call }) chats[chat]?.removeAll { it.tool == tool && call.agrees(it.call) }
            return null
        }
        // With something else missing too, it has to be written anew.
        if (required.any { it != SERVER && it !in call }) return null
        val said = call.text(SERVER)
        val rest = JsonObject(call - SERVER)
        val again = if (chat == null) "the whole call and the server" else {
            val kept = chats.getOrPut(chat, ::ArrayDeque)
            kept.removeAll { it.tool == tool && it.call == rest }
            kept.addLast(Kept(tool, rest))
            while (kept.size > MOST_KEPT) kept.removeFirst()
            val which = if (kept.count { it.tool == tool } == 1) null else listOf("path", "job_id", "command", "pattern").firstOrNull { it in rest }
            "only: " + listOfNotNull(SERVER, which).joinToString() + ". The rest is kept"
        }
        val question = if (said == null) "Which server is this for?" else "No server is called \"$said\". Which one is meant?"
        return ToolExecutionResult(
            text = "$question Nothing has run yet. Servers: ${servers.joinToString()}. Call $tool again with $again.",
            structuredContent = ASKS_SERVER,
        )
    }

    private fun named(call: JsonObject, servers: List<String>) = call.text(SERVER)?.let { serverNamed(it, servers) }
    private fun JsonObject.text(name: String) = (this[name] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

    /** Whether nothing in [other] says something else. What a call is for may be worded anew. */
    private fun JsonObject.agrees(other: JsonObject) =
        other.all { (name, value) -> name == SERVER || name == "description" || this[name].let { it == null || it == value } }

    companion object {
        const val ASKS_SERVER = """{"asks":"server"}"""
        private const val SERVER = "server"
        private const val MOST_KEPT = 4
    }
}

/** The server with this name. Only capitals, spaces and signs may differ: a part of a name is no name. */
internal fun serverNamed(name: String, servers: List<String>): String? {
    servers.singleOrNull { it.equals(name.trim(), ignoreCase = true) }?.let { return it }
    fun plain(text: String) = text.lowercase().filter(Char::isLetterOrDigit)
    val wanted = plain(name).ifEmpty { return null }
    return servers.filter { plain(it) == wanted }.singleOrNull()
}
