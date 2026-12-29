package com.newoether.agora.connectors

import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.api.ToolFunction
import com.newoether.agora.api.ToolParameters
import com.newoether.agora.api.ToolProperty
import com.newoether.agora.connectors.ConnectorException.Kind
import java.net.URI
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** What has to be kept between the calls of one connection: its login and a few ids of the service. */
internal class ConnectorSession {
    @Volatile var token: String? = null
    val found = java.util.concurrent.ConcurrentHashMap<String, JsonElement>()
}

/** How a [ConnectorRunner] reaches the service. It decides nothing about permissions. */
internal interface ConnectorLine {
    suspend fun send(method: String, url: String, headers: Map<String, String>, body: ByteArray?): ConnectorReply
    /** One command of Home Assistant's WebSocket and its answer. */
    suspend fun socket(url: String, token: String, message: JsonObject): JsonElement
    suspend fun mail(message: JsonObject): JsonElement
}

/** Runs the calls of one connection. For Google and Microsoft, [secret] is the current token. */
internal class ConnectorRunner(
    private val service: ConnectorService, private val address: String, private val user: String, private val secret: String,
    private val line: ConnectorLine, private val session: ConnectorSession = ConnectorSession(),
    private val zone: ZoneId = ZoneId.systemDefault(), private val now: Instant = Instant.now(),
    private val newId: () -> String = { UUID.randomUUID().toString() },
) {
    private val data = service.data
    private val secrets = mutableListOf<String>().apply { if (secret.length >= 6) add(secret) }

    // --- context and addresses
    private fun context(args: Map<String, JsonElement> = emptyMap(), found: Map<String, JsonElement> = emptyMap()): TemplateContext {
        val pair = data["basicof"].text?.replace("{secret}", secret) ?: "$user:$secret"
        return TemplateContext(args, mapOf(
            "@uuid" to newId(), "@salt" to newId().take(8), "user" to user.ifEmpty { null }, "secret" to secret.ifEmpty { null },
            "session" to session.token, "@base" to base(raw = true), "basic" to pair.base64().takeIf { user.isNotEmpty() || secret.isNotEmpty() },
        ), zone, now, found)
    }

    fun base(raw: Boolean = false): String {
        var base = data["base"].text.orEmpty()
        if ("{secret}" in base) {
            val link = if (secret.startsWith("webcal://")) "https" + secret.drop(6) else secret
            base = if (base == "{secret}") link else base.replace("{secret}", percentEncoded(link, ":"))
        }
        return if (base.startsWith("http")) base else address.trimEnd('/') + if (raw) "" else base
    }

    private fun url(path: String, query: List<Pair<String, String>> = emptyList()): String {
        val host = HOST.find(path)
        val whole = when {
            host == null -> base() + path
            host.groupValues[1] == "origin" -> URI(base(raw = true)).let { "${it.scheme}://${it.rawAuthority}" } + host.groupValues[2]
            else -> data["hosts"][host.groupValues[1]].text.orEmpty() + host.groupValues[2]
        }
        return if (query.isEmpty()) whole else whole + (if ("?" in whole) "&" else "?") + form(query)
    }

    private fun form(fields: List<Pair<String, String>>) =
        fields.joinToString("&") { (key, value) -> percentEncoded(key, " ").replace(' ', '+') + "=" + percentEncoded(value, " ").replace(' ', '+') }

    private fun pairs(fields: Map<String, JsonElement>): List<Pair<String, String>> = fields.flatMap { (key, value) ->
        when {
            value is JsonArray && (key.endsWith("[]") || key in REPEATED) -> value.map { key to it.plain }
            value is JsonArray -> listOf(key to value.joinToString(",") { it.plain })
            else -> listOf(key to value.plain)
        }
    }

    /** Headers and query that prove who we are. */
    private fun proof(context: TemplateContext): Pair<Map<String, String>, List<Pair<String, String>>> {
        val auth = data["auth"]
        if (auth["custom"].text == "true") {
            val name = user.trim()
            return when {
                secret.isEmpty() && name.isEmpty() -> emptyMap<String, String>() to emptyList()
                name.startsWith("?") -> emptyMap<String, String>() to listOf(name.drop(1) to secret)
                name.endsWith(":") -> mapOf(name.dropLast(1) to secret) to emptyList()
                else -> mapOf("Authorization" to if (name.isEmpty()) "Bearer $secret" else "Basic " + "$user:$secret".base64()) to emptyList()
            }
        }
        fun filled(part: JsonElement?) = (part as? JsonObject).orEmpty().mapNotNull { (key, value) -> fill(value, context)?.let { key to it.plain } }
        return filled(auth["headers"]).toMap() to filled(auth["query"])
    }

    // --- one request
    private suspend fun exchange(
        method: String, path: String, query: List<Pair<String, String>> = emptyList(), body: JsonElement? = null,
        headers: Map<String, String> = emptyMap(), form: Boolean = false, type: String? = null, sign: Boolean = true,
    ): ConnectorReply {
        suspend fun once(): ConnectorReply {
            val (proof, extra) = if (sign) proof(context()) else emptyMap<String, String>() to emptyList()
            val head = linkedMapOf("Accept" to "application/json, */*;q=0.5")
            head += proof
            val bytes = if (body != null && body !is JsonNull) {
                val (text, kind) = when {
                    body is JsonPrimitive && body.isString -> body.content to "text/plain; charset=utf-8"
                    form && body is JsonObject -> form(pairs(body)) to "application/x-www-form-urlencoded"
                    else -> body.toString() to "application/json"
                }
                head["Content-Type"] = type ?: kind
                text.encodeToByteArray()
            } else if (method in WITH_BODY) ByteArray(0) else null
            head += headers
            if (head.values.any { value -> value.any { it in "\r\n\u0000" } }) throw wrong("a header holds a line break.")
            return line.send(method, url(path, query + extra), head, bytes)
        }
        val login = data["login"].takeIf { sign }
        val fresh = login != null && session.token == null
        if (fresh) login(login)
        val reply = once()
        if (login == null || fresh || reply.status !in setOf(401, 403, 409)) return reply
        session.token = null
        login(login)
        return once()
    }

    private suspend fun login(login: JsonElement?) {
        val context = context()
        val take = login["take"].text.orEmpty()
        val query = login["q"]?.let { fill(it, context) } as? JsonObject
        val form = login["form"]
        val headers = if (take.startsWith("header:") && (user.isNotEmpty() || secret.isNotEmpty())) mapOf("Authorization" to "Basic " + context.lookup("basic")!!.plain) else emptyMap()
        val reply = exchange(login["m"].text!!, login["p"].text!!, pairs(query.orEmpty()), (form ?: login["b"])?.let { fill(it, context) }, headers, form != null, sign = false)
        var token: String? = null
        if (reply.status < 400 || login["ok"].items.any { it.text == reply.status.toString() }) token = when {
            take == "cookie" -> reply.headers.filter { it.first.equals("set-cookie", true) }.joinToString("; ") { it.second.substringBefore(';') }
            take.startsWith("header:") -> reply.header(take.substringAfter(':')) ?: "-".takeIf { reply.status < 400 }
            else -> pointer(reply.json(), take)?.plain
        }
        if (token.isNullOrEmpty()) throw ConnectorException(Kind.REFUSED,
            "Error: ${service.title} did not accept the login (HTTP ${reply.status}). The user can check it under Settings, Connectors.")
        session.token = token
    }

    private fun refused(reply: ConnectorReply): ConnectorException {
        val status = reply.status
        var text = reply.text.take(200_000).trim()
        if (text.startsWith("<")) text = ""
        val json = parsed(text)
        PROBLEMS.firstNotNullOfOrNull { path -> pointer(json, path)?.takeIf { it.isSomething } }?.let { text = it.plain }
        text = hidden(text).take(800)
        val hint = when {
            status == 401 -> " The key or login is wrong or has expired. The user can enter it again under Settings, Connectors."
            status == 403 && data["oauth"].text != null -> " If the connection was made for reading only, the user has to connect it again under Settings, Connectors, to allow changes."
            status == 403 -> " The key may not do this. The user can give it more rights at the service."
            status in 300..399 -> " The service sends requests elsewhere (${hidden(reply.header("location") ?: "?").take(200)}). The address in the settings may need https or another path."
            else -> ""
        }
        return ConnectorException(if (status == 401 || status == 403) Kind.REFUSED else if (status in 300..399) Kind.ADDRESS else Kind.OTHER,
            "Error: ${service.title} answered HTTP $status${if (text.isEmpty()) "" else ": $text"}.$hint")
    }

    /** Some services answer 200 even when they refuse. */
    private fun checkOwnError(answer: JsonElement) {
        val rule = data["error"]
        if (rule == null || answer !is JsonObject) return
        val eq = rule["eq"].items
        val bad = rule["ok"] != null && pointer(answer, rule["ok"].text)?.let { it is JsonPrimitive && !it.isString && it.content == "false" } == true ||
            eq.isNotEmpty() && pointer(answer, eq[0].text)?.let { it != eq[1] } == true ||
            listOf("one", "list").any { rule[it] != null && pointer(answer, rule[it].text).isSomething }
        if (!bad) return
        val said = pointer(answer, (rule["message"] ?: rule["list"] ?: rule["one"]).text) ?: return
        throw wrong("${service.title} refused this: ${hidden(said.plain).take(800)}")
    }

    fun hidden(text: String): String {
        var out = text
        for (own in secrets + listOfNotNull(session.token?.takeIf { it.length >= 8 })) {
            for (form in setOf(own, percentEncoded(own), own.base64())) out = out.replace(form, "•••")
        }
        return out
    }

    // --- one action
    suspend fun run(call: ConnectorCall, fields: String? = null): String {
        val op = call.op
        val spec = op?.spec?.takeIf { !call.isRequest }
        val args = call.args.filterValues { it !is JsonNull }
        val reply: ConnectorReply
        when {
            call.isRequest -> reply = exchange(call.method, call.path, pairs(call.query), call.body, form = data["form"].text == "true" && call.body is JsonObject)
            spec != null -> {
                val context = context(args, before(spec, args))
                val body = spec["b"]?.let { fill(it, context) }
                val method = op.method
                if (method == "WS") return socket(spec, body as? JsonObject ?: JsonObject(emptyMap()), fields)
                if (method == "MAIL") return show(line.mail(body as JsonObject), spec, fields)
                val headers = (spec["headers"] as? JsonObject).orEmpty().mapNotNull { (key, value) ->
                    (if (key == "Destination") fillPath(value.text!!, context) else fill(value, context)?.plain)?.let { key to it }
                }.toMap()
                val raw = spec["raw"]?.let { fill(it, context) }?.let { JsonPrimitive(it.plain) }
                val content = raw ?: body ?: if ("raw" !in spec && "b" in spec) JsonObject(emptyMap()) else null
                val path = if (spec["out"].text == "ics") "" else fillPath(op.path, context)
                reply = exchange(method, path, pairs(spec["q"]?.let { fill(it, context) as? JsonObject }.orEmpty()), content, headers,
                    data["form"].text == "true" && content is JsonObject, spec["type"]?.let { fill(it, context)?.plain })
            }
            else -> reply = plainAction(op!!, args)
        }
        var last = reply
        if (spec["follow"].text == "true" && reply.status in setOf(301, 302, 303, 307, 308)) {
            // Without our key.
            val target = try { URI(url(op!!.path.let { fillPath(it, context(args)) })).resolve(reply.header("location").orEmpty()).toString() } catch (_: IllegalArgumentException) { "" }
            last = line.send("GET", target, mapOf("Accept" to "*/*"), null)
        }
        if (last.status >= 300) throw refused(last)
        return answer(spec, last, args, fields)
    }

    private suspend fun plainAction(op: ConnectorOp, args: Map<String, JsonElement>): ConnectorReply {
        val path = fillPath(op.path, context(args))
        val used = ConnectorCall.pathNames(op.path).map { it.first }
        val inQuery = op.query.map { it.trimEnd('!') } - "*"
        val inBody = op.body.orEmpty().map { it.trimEnd('!') }
        val query = linkedMapOf<String, JsonElement>()
        val body = linkedMapOf<String, JsonElement>()
        for ((key, value) in args) {
            val own = op.body != null && key in inBody && key !in used
            when {
                key in inQuery && !own -> query[key] = value
                key in used && !own -> Unit
                op.body != null -> body[key] = value
                else -> query[key] = value
            }
        }
        val form = data["form"].text == "true"
        val content = when {
            op.body == null || body.isEmpty() && op.method == "DELETE" -> null
            data["form"] == null && body.keys == setOf("*") -> body.getValue("*")
            else -> JsonObject(body)
        }
        return exchange(op.method, path, pairs(query), content, form = form && content is JsonObject)
    }

    /** What an action has to ask first, such as the version of a file that it replaces. */
    private suspend fun before(spec: JsonObject, args: Map<String, JsonElement>): Map<String, JsonElement> {
        val found = mutableMapOf<String, JsonElement>()
        for (step in spec["pre"].items) {
            val take = step["take"] as JsonObject
            val keep = step["cache"].text == "true"
            if (keep && session.found.keys.containsAll(take.keys)) {
                take.keys.forEach { found[it] = session.found.getValue(it) }
                continue
            }
            val context = context(args, found)
            val query = step["q"]?.let { fill(it, context) as? JsonObject }.orEmpty()
            val reply = exchange(step["m"].text!!, fillPath(step["p"].text!!, context), pairs(query), step["b"]?.let { fill(it, context) })
            if (reply.status == 404 && step["may404"].text == "true") continue
            if (reply.status >= 300) throw refused(reply)
            val json = reply.json() ?: throw wrong("${service.title} answered with something unexpected.")
            for ((name, path) in take) {
                val value = pointer(json, path.text) ?: throw wrong("${service.title} did not tell $name.")
                found[name] = value
                if (keep) session.found[name] = value
            }
        }
        return found
    }

    private suspend fun socket(spec: JsonObject, message: JsonObject, fields: String?): String {
        val reply = line.socket(base(raw = true).replaceFirst("http", "ws") + spec["p"].text, secret, message)
        if (reply["success"].text == "false") {
            throw wrong("${service.title} refused this: ${hidden((pointer(reply, "/error/message") ?: reply["error"])?.plain.orEmpty()).take(800)}")
        }
        return show(reply["result"] ?: JsonNull, spec, fields)
    }

    private suspend fun answer(spec: JsonObject?, reply: ConnectorReply, args: Map<String, JsonElement>, fields: String?): String {
        val out = spec["out"].text
        val body = reply.body
        when (out) {
            "dav" -> return if (body.isEmpty()) "Done." else show(davRows(body), spec, fields)
            "docker" -> return hidden(shortened(dockerLog(body), tail = true)).ifEmpty { "(nothing written)" }
            "ics" -> {
                if ("BEGIN:VCALENDAR" !in reply.text.take(2000)) throw wrong("this link is not a calendar.")
                val rows = icsEvents(reply.text, context(args))
                return if (rows.isEmpty()) "No events in this time." else show(rows, spec, fields)
            }
        }
        if (body.all { it.toInt().toChar().isWhitespace() }) return "Done (HTTP ${reply.status})."
        val type = reply.header("content-type").orEmpty().lowercase(Locale.ROOT)
        val binary = body.take(2000).any { it.toInt() == 0 }
        if (binary || FILES.containsMatchIn(type) && out != "text") {
            return "Done. The answer is a file (${type.substringBefore(';').ifEmpty { "unknown" }}, ${body.size} bytes), which cannot be shown here."
        }
        val text = reply.text
        if (out == "text") return hidden(shortened(text, spec["tail"].text == "true"))
        var json = parsed(text) ?: run {
            if (text.trimStart().startsWith("<") && "html" in text.take(500).lowercase(Locale.ROOT)) throw ConnectorException(Kind.ADDRESS,
                "Error: ${service.title} answered with a web page instead of data. The address in the settings may be wrong, or a login page is in front of it.")
            return hidden(shortened(text))
        }
        checkOwnError(json)
        if (spec["each"] != null) json = each(spec!!, pointer(json, spec["pick"].text).items, args)
        else if (out == "gmail") json = gmailMessage(json)
        return show(json, spec, fields, args)
    }

    /** Asks for every row of a list that holds nothing but ids. */
    private suspend fun each(spec: JsonObject, rows: List<JsonElement>, args: Map<String, JsonElement>) = JsonArray(rows.take(20).map { row ->
        val context = context(args + ("id" to (row["id"] ?: JsonNull)))
        val query = spec["each"]["q"]?.let { fill(it, context) as? JsonObject }.orEmpty()
        val reply = exchange("GET", fillPath(spec["each"]["p"].text!!, context), pairs(query))
        if (reply.status >= 300) throw refused(reply)
        val json = reply.json() ?: throw wrong("${service.title} answered with something unexpected.")
        if (spec["out"].text == "gmail") gmailMessage(json) else json
    })

    private fun show(answer: JsonElement, spec: JsonObject?, fields: String?, args: Map<String, JsonElement> = emptyMap()): String {
        var value = answer
        if (spec["pick"] != null && spec["each"] == null) value = pointer(value, spec["pick"].text) ?: if (value.isSomething) value else JsonNull
        value = pruned(value, data["drop"].text?.let { Regex(it) })
        val own = spec["fields"].text
        if (own != null && fields.isNullOrBlank()) value = picked(value, own.split(","))
        for (template in spec["where"].items) {
            val word = fill(template, context(args))?.plain?.lowercase(Locale.ROOT) ?: continue
            (value as? JsonArray)?.let { rows -> value = JsonArray(rows.filter { word in it.toString().lowercase(Locale.ROOT) }) }
        }
        val names = fields.orEmpty().split(",").map { it.trim().lowercase(Locale.ROOT) }.filter { it.isNotEmpty() }.toSet()
        if (names.isNotEmpty()) kept(value, names)?.let { value = it }
        return hidden(shortened((value as? JsonPrimitive)?.takeIf { it.isString }?.content ?: value.toString()))
    }

    /** Tries the connection. Returns whom or what it belongs to. */
    suspend fun check(): String {
        val check = data["check"] ?: return ""
        val text = run(ConnectorCall.resolve(service, check["op"].text!!, check["args"] as? JsonObject ?: JsonObject(emptyMap())))
        val show = check["show"].text ?: return if (text.length < 60 && text.take(1) !in listOf("[", "{")) text else ""
        return (pointer(parsed(text), show) as? JsonPrimitive)?.content.orEmpty().take(120)
    }

    private companion object {
        val HOST = Regex("""^([a-z]+):(/.*)$""", RegexOption.DOT_MATCHES_ALL)
        val REPEATED = setOf("metadataHeaders", "labelIds", "ranges", "fields[]")
        val WITH_BODY = setOf("POST", "PUT", "PATCH")
        val FILES = Regex("""^((image|audio|video|font)/|application/(pdf|zip|gzip|x-tar|octet-stream))""")
        val PROBLEMS = listOf("/error/message", "/message", "/error_description", "/error", "/errors", "/detail", "/errorMessage", "/errorMessages", "/title")
    }
}

/** What the model is told about one connected service. */
internal fun connectorTool(service: ConnectorService, name: String, permissions: ConnectorPermissions, label: String = ""): ToolDefinition {
    fun open(op: ConnectorOp) = permissions.allowed(op.kind, op.area) != ConnectorPermissions.OFF
    val custom = service.data["custom"].items.map { it["n"].text!! to it["d"].text!! }
    val rows = (custom + service.main.toList()).mapNotNull { (id, about) ->
        val op = service.ops.getValue(id)
        if (!open(op) && op.spec["by"].items.isEmpty()) return@mapNotNull null
        val needed = if (op.spec != null) op.arguments else ConnectorCall.pathNames(op.path).map { (key, optional) -> if (optional) key else "$key!" } +
            (op.query + op.body.orEmpty()).filter { it.endsWith("!") }
        "$id(${needed.distinct().joinToString(", ")}) $about"
    } + if (service.ops.size <= 60 && service.main.isEmpty()) service.ops.values.filter { it.spec == null && open(it) }.map { it.signature } else emptyList()
    val off = ActionKind.entries.filter { permissions.of(it) == ConnectorPermissions.OFF }.map { it.title.lowercase(Locale.ROOT) } +
        permissions.areas.toSortedMap().filter { permissions.of(it.key).let { mode -> mode != null && mode != ConnectorPermissions.ASK } }
            .map { (area, mode) -> if (mode == ConnectorPermissions.READ) "$area (only reading)" else area }
    val text = buildString {
        append("The user's ${service.title}").append(if (label.isEmpty()) "." else " ($label).")
        if (rows.isNotEmpty()) append(" Actions, with ! for what is needed:\n").append(rows.joinToString("\n") { if (it.length < 400) it else it.take(400) + "…" })
        if (service.ops.size > rows.size) append("\nfind(words) searches all ${service.ops.size} actions and shows what they take.")
        if (service.data["mail"] == null) append("\nrequest(method, path!, query, body) calls any other address of this service.")
        service.data["notes"].text?.let { append('\n').append(it) }
        if (service.ops.values.any { it.kind == ActionKind.SEND && it.area in ConnectorToolProvider.MAIL_AREAS }) {
            append("\nNOIR puts the user's sign-off under every mail, so do not write one. signoff in args changes it for one mail: line, both, name, none, or own words.")
        }
        if (off.isNotEmpty()) append("\nSwitched off by the user: ${off.joinToString(", ")}.")
    }
    return ToolDefinition(function = ToolFunction(name, text, ToolParameters(
        properties = mapOf(
            "action" to ToolProperty("string", "Name of the action"),
            "args" to ToolProperty("string", "Its arguments as a JSON object, such as {\"id\":\"42\"}"),
            "text" to ToolProperty("string", "A long text for the action as it is, such as a message or the content of a file"),
            "fields" to ToolProperty("string", "Only these keys of the answer, separated by commas. Keeps large answers short"),
        ),
        required = listOf("action"),
    )))
}
