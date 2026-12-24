package com.newoether.agora.connectors

import com.newoether.agora.connectors.ConnectorException.Kind
import java.net.URLDecoder
import java.util.Locale
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal fun wrong(message: String) = ConnectorException(Kind.OTHER, "Error: $message")

internal fun parsed(text: String): JsonElement? = try { Json.parseToJsonElement(text) } catch (_: SerializationException) { null }

/** The plain text of a string, and JSON for everything else. */
internal val JsonElement.plain: String get() = (this as? JsonPrimitive)?.content ?: toString()

/** The model sends args as an object or as its text. */
internal fun connectorArguments(raw: JsonElement?): JsonObject {
    if (raw == null || raw is JsonNull || raw is JsonPrimitive && raw.isString && raw.content.isEmpty()) return JsonObject(emptyMap())
    val value = if (raw is JsonPrimitive && raw.isString) {
        parsed(raw.content) ?: throw wrong("args is not valid JSON. Send an object such as {\"name\":\"value\"}.")
    } else raw
    if (value !is JsonObject) throw wrong("args must be an object such as {\"name\":\"value\"}.")
    return JsonObject(value.filterValues { it !is JsonNull })
}

/** One action with its arguments, ready to be allowed or refused. */
internal class ConnectorCall(
    val service: ConnectorService, val op: ConnectorOp?, val args: JsonObject, val kind: ActionKind, val area: String, val action: String,
    val method: String = "", val path: String = "", val query: JsonObject = JsonObject(emptyMap()), val body: JsonElement? = null,
) {
    val isRequest get() = op == null || action == REQUEST

    /** What the user reads before they allow it. */
    fun preview(): String {
        val about = service.main[action] ?: op?.about.orEmpty()
        val shown = if (args.isEmpty()) "" else PRETTY.encodeToString(JsonElement.serializer(), args)
        return listOf(if (isRequest) "$method $path" else action, about, shown).filter { it.isNotEmpty() }.joinToString("\n")
    }

    companion object {
        const val REQUEST = "request"
        @OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
        private val PRETTY = Json { prettyPrint = true; prettyPrintIndent = " " }
        private val LONG_TEXT = listOf("text", "content", "body", "message", "markdown", "description", "status", "comment")
        val METHODS = listOf("GET", "POST", "PUT", "PATCH", "DELETE")

        /** Turns what the model asked for into a call, or says what is wrong. */
        fun resolve(service: ConnectorService, action: String, args: JsonObject, text: String? = null): ConnectorCall {
            val name = action.trim()
            if (name == REQUEST) return request(service, args, text)
            val op = service.op(name) ?: throw wrong("${service.title} has no action '$name'. ${service.find(name.replace(Regex("[^A-Za-z0-9]+"), " "), 8)}")
            val names = if (op.spec != null) needed(op.arguments) else buildMap {
                pathNames(op.path).forEach { (key, optional) -> put(key, !optional) }
                putAll(needed(op.query) - "*")
                needed(op.body.orEmpty()).forEach { (key, must) -> if (key != "*" && get(key) != true) put(key, must) }
            }
            val free = op.spec == null && ("*" in op.query || "*" in op.body.orEmpty())
            val given = args.toMutableMap()
            if (!text.isNullOrEmpty()) {
                val target = LONG_TEXT.firstOrNull { it in names } ?: "text".takeIf { free }
                    ?: throw wrong("${op.name} takes no text. It is ${op.signature}")
                given.getOrPut(target) { JsonPrimitive(text) }
            }
            if (!free) {
                val many = names.keys.filter { "[n]" in it }.map { key -> Regex(key.split("[n]").joinToString("""\d+""") { Regex.escape(it) }) }
                val unknown = given.keys.filter { key -> key !in names && many.none { it.matches(key) } }
                if (unknown.isNotEmpty()) throw wrong("${op.name} does not know ${unknown.joinToString(", ")}. It is ${op.signature}")
            }
            val missing = names.filter { (key, must) -> must && given[key].let { it == null || it is JsonPrimitive && it.isString && it.content.isEmpty() } }.keys
            if (missing.isNotEmpty()) throw wrong("${op.name} needs ${missing.joinToString(", ")}. It is ${op.signature}")
            val clean = JsonObject(if (service.data["objects"].text == "true") given.mapValues { asObject(it.value) } else given)
            return ConnectorCall(service, op, clean, kindOf(op, clean), op.area, op.name)
        }

        private fun needed(names: List<String>) = names.map { it.trim() }.filter { it.isNotEmpty() }.associate { it.trimEnd('!') to it.endsWith("!") }

        private val PATH_NAME = Regex("""\{([^{}@|:]+)(?:[:|][^{}]*)?\}""")

        /** The arguments in a path and whether each can be left out. */
        fun pathNames(path: String): List<Pair<String, Boolean>> =
            PATH_NAME.findAll(path).map { it.groupValues[1].let { name -> name.trimEnd('?', '*') to name.endsWith("?") } }.toList()

        /** An object that the model sent as its text. */
        private fun asObject(value: JsonElement): JsonElement =
            if (value is JsonPrimitive && value.isString && value.content.trim().startsWith("{")) parsed(value.content) ?: value else value

        private val BY = Regex("""\{(\w+)\}""")

        /** The kind of an action that depends on what is sent, such as a method name or a GraphQL text. */
        private fun kindOf(op: ConnectorOp, args: Map<String, JsonElement>): ActionKind {
            val by = op.spec["by"].items
            if (by.isEmpty()) return op.kind
            val text = by.joinToString(" ") { template ->
                BY.replace(template.text.orEmpty()) { match ->
                    val value = args[match.groupValues[1]] ?: return@replace ""
                    val content = (value as? JsonPrimitive)?.content
                    // One spelling, so that spaces in the text make no difference.
                    if (content != null && content.trimStart().take(1) in listOf("{", "[")) (parsed(content) ?: value).plain else value.plain
                }
            }.lowercase(Locale.ROOT)
            return op.byRules.firstOrNull { it.pattern.containsMatchIn(text) }?.kind ?: op.kind
        }

        private val HIDDEN = Regex("""[\x00-\x20\x7f]""")
        private val ENCODED = Regex("""%[0-9a-fA-F]{2}""")
        private val HOST = Regex("""^([a-z]+):(/.*)$""", RegexOption.DOT_MATCHES_ALL)

        /** A path that the model wrote, in decoded parts. Refuses everything that could hide where it leads. */
        private fun checkedPath(path: String): List<String> {
            if (!path.startsWith("/") || "//" in path || path.any { it in "\\?#" } || HIDDEN.containsMatchIn(path)) {
                throw wrong("path must start with / and hold no query, empty part or space. Put the query into query.")
            }
            val parts = path.split("/").drop(1).map(::percentDecoded)
            if (parts.any { it == "." || it == ".." || it.any { c -> c < ' ' || c == '\u007f' } || ENCODED.containsMatchIn(it) }) throw wrong("this path is not allowed.")
            return parts
        }

        private fun request(service: ConnectorService, given: JsonObject, text: String?): ConnectorCall {
            if (service.data["mail"].text == "true") throw wrong("${service.title} has no addresses to call. Use its actions.")
            if ((given.keys - setOf("method", "path", "query", "body")).isNotEmpty()) throw wrong("request takes method, path, query and body.")
            val method = given["method"].text.orEmpty().ifEmpty { "GET" }.uppercase(Locale.ROOT)
            if (method !in METHODS) throw wrong("method must be one of ${METHODS.joinToString(", ")}.")
            var path = given["path"].text.orEmpty()
            var asked = given["query"]
            if ("?" in path && (asked == null || asked is JsonObject && asked.isEmpty() || asked.text?.isEmpty() == true)) {
                asked = JsonObject(path.substringAfter('?').split("&").filter { it.isNotEmpty() }.associate {
                    URLDecoder.decode(it.substringBefore('='), "UTF-8") to JsonPrimitive(URLDecoder.decode(it.substringAfter('=', ""), "UTF-8"))
                })
                path = path.substringBefore('?')
            }
            val hosts = (service.data["hosts"] as? JsonObject).orEmpty().keys
            val split = HOST.find(path)
            val host = split?.groupValues?.get(1).orEmpty()
            if (host.isNotEmpty() && host !in hosts) throw wrong("path must start with /.")
            if (hosts.isNotEmpty() && host.isEmpty()) throw wrong("begin path with one of ${hosts.joinToString(", ")}, such as ${hosts.first()}:/…")
            val parts = checkedPath(split?.groupValues?.get(2) ?: path)
            var body = given["body"]
            if (body is JsonPrimitive && body.isString && body.content.trim().take(1) in listOf("{", "[")) {
                body = parsed(body.content) ?: throw wrong("body is not valid JSON.")
            }
            if (body == null && !text.isNullOrEmpty()) body = JsonPrimitive(text)
            val query = connectorArguments(asked)
            if ((query.keys + (body as? JsonObject)?.keys.orEmpty()).any { it.lowercase(Locale.ROOT) in setOf("_method", "_httpmethod", "x-http-method-override") }) {
                throw wrong("the method cannot be replaced by a field.")
            }
            // Which known action is this? The one with the most fixed text wins; among equals the strictest.
            val prefix = if (host.isEmpty()) "" else "$host:"
            val plain = (prefix + "/" + parts.joinToString("/") { it.replace('/', '\u0001') }).trimEnd('/').ifEmpty { "/" }
            var best = -1
            val found = mutableListOf<Pair<ConnectorOp, Map<String, JsonElement>>>()
            for (op in service.near(method, plain)) {
                val matcher = op.matcher
                if (matcher.literal < best) continue
                val match = matcher.pattern.matchEntire(plain) ?: continue
                if (matcher.literal > best) { found.clear(); best = matcher.literal }
                found += op to matcher.names.mapIndexedNotNull { index, name ->
                    match.groups[index + 1]?.let { name to JsonPrimitive(it.value.replace('\u0001', '/')) }
                }.toMap()
            }
            var kind: ActionKind? = null
            var area = "Other"
            for ((op, captured) in found) {
                val known = (body as? JsonObject).orEmpty() + captured
                // What decides may not be visible here. Then it counts as the strictest.
                val seen = op.spec["by"].items.all { template -> BY.findAll(template.text.orEmpty()).all { it.groupValues[1] in known } }
                val own = if (seen) kindOf(op, known) else ActionKind.SECRETS
                if (kind == null || own > kind) { kind = own; area = op.area }
            }
            if (kind == null) {
                kind = service.classify(method, "/" + parts.joinToString("/"))
                if (service.strict && kind == ActionKind.READ) kind = ActionKind.DELETE
                if (method != "GET" && kind == ActionKind.READ) kind = ActionKind.CHANGE
            }
            val shown = buildMap {
                if (query.isNotEmpty()) put("query", query as JsonElement)
                body?.takeIf { it !is JsonNull && (it as? JsonObject)?.isEmpty() != true }?.let { put("body", it) }
            }
            return ConnectorCall(service, found.firstOrNull()?.first, JsonObject(shown), kind, area, REQUEST, method,
                prefix + "/" + parts.joinToString("/") { percentEncoded(it) }, query, body)
        }
    }
}

private val BYTES = "0123456789ABCDEF"

/** Everything except letters, digits, `_.-~` and [safe] is encoded. */
internal fun percentEncoded(text: String, safe: String = ""): String = buildString {
    for (byte in text.encodeToByteArray()) {
        val c = (byte.toInt() and 0xff).toChar()
        if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "_.-~" || c in safe) append(c)
        else append('%').append(BYTES[c.code shr 4]).append(BYTES[c.code and 15])
    }
}

/** Leaves a % that encodes nothing as it is. */
internal fun percentDecoded(text: String): String {
    if ('%' !in text) return text
    val bytes = text.encodeToByteArray()
    val out = java.io.ByteArrayOutputStream(bytes.size)
    var i = 0
    while (i < bytes.size) {
        val code = if (bytes[i] == '%'.code.toByte() && i + 2 < bytes.size) String(bytes, i + 1, 2, Charsets.ISO_8859_1).takeIf { pair -> pair.all { it.digitToIntOrNull(16) != null } }?.toInt(16) else null
        if (code != null) { out.write(code); i += 3 } else out.write(bytes[i++].toInt())
    }
    return out.toByteArray().decodeToString()
}

/** The user's choices for one connection. Whatever is missing or strange gets the careful default. */
@kotlinx.serialization.Serializable
internal data class ConnectorPermissions(val kinds: Map<String, String> = emptyMap(), val areas: Map<String, String> = emptyMap()) {
    fun of(kind: ActionKind): String = kinds[kind.code]?.takeIf { it in MODES } ?: DEFAULTS.getValue(kind)
    fun of(area: String): String? = areas[area]?.takeIf { it in AREA_MODES }

    /** allow, ask or off. The stricter of the two settings counts. */
    fun allowed(kind: ActionKind, area: String): String {
        val own = of(area)
        val base = of(kind)
        return when {
            base == OFF || own == OFF || own == READ && kind != ActionKind.READ -> OFF
            own == ASK -> ASK
            else -> base
        }
    }

    companion object {
        const val ALLOW = "allow"
        const val ASK = "ask"
        const val OFF = "off"
        const val READ = "read"
        val MODES = listOf(ALLOW, ASK, OFF)
        val AREA_MODES = listOf(ASK, READ, OFF)
        val DEFAULTS = ActionKind.entries.associateWith { if (it == ActionKind.READ) ALLOW else if (it == ActionKind.SECRETS) OFF else ASK }
    }
}

internal fun ConnectorCall.refusal() = "Error: the user does not allow this for ${service.title} (${kind.title.lowercase(Locale.ROOT)}, area $area). " +
    "It was not done. They can change it under Settings, Connectors, ${service.title}."
