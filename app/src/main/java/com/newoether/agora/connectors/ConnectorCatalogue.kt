package com.newoether.agora.connectors

import com.newoether.agora.connectors.ConnectorException.Kind
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** What an action does. The order is from harmless to dangerous. */
internal enum class ActionKind(val code: String, val title: String) {
    READ("r", "Read"), CHANGE("w", "Change"), SEND("s", "Send to others"),
    DELETE("d", "Delete, stop or restart"), SECRETS("x", "Access and secrets");

    companion object {
        fun of(code: String): ActionKind = entries.first { it.code == code }
    }
}

internal class ActionRule(val kind: ActionKind, val pattern: Regex)

internal fun ruleList(list: JsonElement?): List<ActionRule> = list.items.map {
    ActionRule(ActionKind.of(it.items[0].text!!), Regex(it.items[1].text!!, RegexOption.DOT_MATCHES_ALL))
}

/** One service as the list shows it. */
internal class ServiceInfo(data: JsonElement) {
    val id = data["id"].text!!
    val title = data["title"].text!!
    val category = data["cat"].text.orEmpty()
    /** An example of the address, or null if the service has a fixed one. */
    val address = data["address"].text
    val user = data["user"].text
    val secret = data["secret"].text
    val optional = data["optional"].items.mapNotNull { it.text }
    val oauth = data["oauth"].text
    val words = data["words"].text.orEmpty()
    val link = data["link"].text
    val setup = data["setup"].text.orEmpty()
    val mail = data["mail"].text == "true"
    val areas = data["areas"].items.mapNotNull { it.text }
    val count = data["count"].text?.toIntOrNull() ?: 0
}

/**
 * The services in `assets/connectors`, the same files that the NOIR server reads. This engine must
 * turn a call into the same request as the server's `connectors/engine.py`; the calls in
 * `connector_calls.json` test both.
 */
internal class ConnectorCatalogue(private val read: (String) -> String) {
    private val index by lazy { Json.parseToJsonElement(read("index.json")) }
    val categories by lazy { index["categories"].items.mapNotNull { it.text } }
    val services by lazy { index["services"].items.map(::ServiceInfo).associateBy { it.id } }
    val common by lazy { ruleList(index["common"]) }
    val mail by lazy { index["mail"].items.map(::MailProvider) }
    private val loaded = ConcurrentHashMap<String, ConnectorService>()

    /** The client ID and secret that came with NOIR for "google" or "microsoft", or null. */
    fun registration(company: String): Pair<String, String>? = index["sign_in"][company].let { it["id"].text.orEmpty() to it["secret"].text.orEmpty() }
        .takeIf { it.first.isNotEmpty() }

    fun service(id: String): ConnectorService = loaded.getOrPut(id) {
        if (id !in services) throw ConnectorException(Kind.OTHER, "Error: there is no connector '$id'.")
        ConnectorService(Json.parseToJsonElement(read("$id.json")) as JsonObject, common)
    }
}

internal class ConnectorOp(
    val kind: ActionKind, val name: String, val area: String, val method: String, val path: String,
    val query: List<String> = emptyList(), val body: List<String>? = null,
    /** Set for actions that are described in detail. */
    val spec: JsonObject? = null,
) {
    val about: String get() = spec["d"].text.orEmpty()
    val byRules: List<ActionRule> by lazy { ruleList(spec["byrules"]) }
    val arguments: List<String> get() = spec["args"].text.orEmpty().split(",").filter { it.isNotEmpty() }

    val signature: String get() = if (spec != null) "$name(${arguments.joinToString(", ")})" else buildString {
        append(name).append(' ').append(method).append(' ').append(path)
        if (query.isNotEmpty()) append(" ?").append(query.joinToString(","))
        if (!body.isNullOrEmpty()) append(" +").append(body.joinToString(","))
    }

    class Matcher(val pattern: Regex, val names: List<String>, val literal: Int)

    val matcher: Matcher by lazy {
        val names = mutableListOf<String>()
        var literal = 0
        val plain = path.substringBefore('?').trimEnd('/').ifEmpty { "/" }
        val pattern = StringBuilder()
        var at = 0
        fun fixed(text: String) {
            if (text.isEmpty()) return
            pattern.append(Regex.escape(text.lowercase(Locale.ROOT)))
            literal += text.length
        }
        for (part in PART.findAll(plain)) {
            fixed(plain.substring(at, part.range.first))
            at = part.range.last + 1
            val name = part.groupValues[2].substringBefore(':').substringBefore('|')
            names += name.trimEnd('?', '*')
            val piece = "${part.groupValues[1]}(${if (name.endsWith("*")) ".+" else "[^/]+"})"
            pattern.append(if (name.endsWith("?")) "(?:$piece)?" else piece)
        }
        fixed(plain.substring(at))
        Matcher(Regex(pattern.toString(), setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), names, literal)
    }

    private companion object {
        val PART = Regex("""(/?)\{([^{}]*)\}""")
    }
}

internal class ConnectorService(val data: JsonObject, common: List<ActionRule>) {
    val id = data["id"].text!!
    val title = data["title"].text!!
    /** What the model is told right away, with a few words about each. */
    val main: Map<String, String> = (data["main"] as? JsonObject).orEmpty().mapValues { it.value.text.orEmpty() }
    val ops: Map<String, ConnectorOp> = buildMap {
        for (c in data["custom"].items) {
            val name = c["n"].text!!
            put(name, ConnectorOp(ActionKind.of(c["k"].text!!), name, c["a"].text!!, c["m"].text!!, c["p"].text.orEmpty(), spec = c as JsonObject))
        }
        for ((area, lines) in (data["ops"] as? JsonObject).orEmpty()) for (line in lines.items) {
            val parts = line.text!!.split(" ")
            fun named(sign: Char) = parts.drop(4).firstOrNull { it.startsWith(sign) }?.drop(1)?.split(",")
            put(parts[1], ConnectorOp(ActionKind.of(parts[0]), parts[1], area, parts[2], parts[3], named('?').orEmpty(), named('+')))
        }
    }
    private val rules = listOf(common.first()) + ruleList(data["rules"]) + common
    private val gets = data["gets"].text == "true"
    val strict = data["strict"].text == "true"

    private val loose by lazy { ops.keys.groupBy(::letters) }
    private val starts by lazy {
        ops.values.groupBy { op -> op.method to start(op.path.substringBefore('?')).let { if ('{' in it) "" else it } }
    }

    private fun letters(name: String) = name.lowercase(Locale.ROOT).filter { it in 'a'..'z' || it in '0'..'9' }
    private fun start(path: String) = START.find(path)!!.value.lowercase(Locale.ROOT).trimEnd('/')

    /** The actions whose address can match, by its first part. */
    fun near(method: String, path: String): List<ConnectorOp> {
        val first = start(path)
        return starts[method to first].orEmpty() + if (first.isEmpty()) emptyList() else starts[method to ""].orEmpty()
    }

    fun op(name: String): ConnectorOp? = ops[name.trim()] ?: loose[letters(name)]?.singleOrNull()?.let(ops::get)

    /** The kind of a request that no known action describes. */
    fun classify(method: String, path: String): ActionKind {
        val text = "${method.lowercase(Locale.ROOT)} ${path.lowercase(Locale.ROOT)} "
        val kind = rules.firstOrNull { it.pattern.containsMatchIn(text) }?.kind ?: return ActionKind.SECRETS
        val harmless = method == "GET" && !gets && kind != ActionKind.SECRETS
        return if (harmless) ActionKind.READ else kind
    }

    fun about(op: ConnectorOp): String = main[op.name] ?: op.about

    fun find(words: String, limit: Int = 40): String {
        val want = words.lowercase(Locale.ROOT).split(Regex("""[\s,]+""")).filter { it.isNotEmpty() }
        if (want.isEmpty()) {
            val areas = ops.values.groupingBy { it.area }.eachCount()
            val example = areas.keys.firstOrNull()?.substringBefore(' ')?.lowercase(Locale.ROOT) ?: "list"
            return "Areas of $title: ${areas.toSortedMap().entries.joinToString("; ") { "${it.key} (${it.value})" }}. " +
                "Search with words, such as find with {\"words\":\"$example\"}."
        }
        class Row(val op: ConnectorOp, val hits: Int, val named: Int)
        val rows = ops.values.mapNotNull { op ->
            val name = op.name.lowercase(Locale.ROOT)
            val text = "$name ${op.path} ${op.area} ${about(op)}".lowercase(Locale.ROOT)
            val hits = want.count { it in text || it.trimEnd('s') in text }
            if (hits == 0) null else Row(op, hits, want.count { it in name })
        }.sortedWith(compareBy<Row>({ -it.hits }, { -it.named }, { it.op.name !in main && it.op.spec == null }, { it.op.path.length }, { it.op.name }))
        if (rows.isEmpty()) {
            return "No action of $title matches '${want.joinToString(" ")}'. Try other words, or find without words for the areas."
        }
        val best = rows.filter { it.hits == rows.first().hits }.map { it.op }
        return best.take(limit).joinToString("\n") { op ->
            val signature = op.signature.let { if (it.length < 700) it else it.take(700) + "…" }
            "$signature [${op.kind.title.lowercase(Locale.ROOT)}, ${op.area}]" + about(op).let { if (it.isEmpty()) "" else " – $it" }
        } + if (best.size > limit) "\n… ${best.size - limit} more. Use more words." else ""
    }

    private companion object {
        val START = Regex("""^(?:[a-z]+:)?/?[^/]*""")
    }
}
