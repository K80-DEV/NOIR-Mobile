package com.newoether.agora.connectors

import java.security.MessageDigest
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Base64
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What the templates of one action are filled with. [extra] is what NOIR knows, [args] what the model sent. */
internal class TemplateContext(
    val args: Map<String, JsonElement>, private val extra: Map<String, String?>, val zone: ZoneId, val now: Instant,
    private val found: Map<String, JsonElement> = emptyMap(),
) {
    fun lookup(name: String): JsonElement? {
        if (!name.startsWith("@")) {
            return args[name]?.takeIf { it !is JsonNull } ?: found[name] ?: extra[name]?.let(::JsonPrimitive)
        }
        return when (name) {
            "@mail" -> JsonPrimitive(mail())
            "@now" -> JsonPrimitive(UTC.format(now))
            "@today" -> JsonPrimitive(day(0))
            "@tomorrow" -> JsonPrimitive(day(1))
            "@subtoken" -> JsonPrimitive(MessageDigest.getInstance("MD5").digest((extra["secret"].orEmpty() + extra["@salt"]).encodeToByteArray())
                .joinToString("") { "%02x".format(it) })
            else -> extra[name]?.let(::JsonPrimitive)
        }
    }

    val today: LocalDate get() = now.atZone(zone).toLocalDate()
    private fun day(later: Long) = UTC.format(today.plusDays(later).atStartOfDay(zone))

    /** A whole mail for Gmail. No value can add a header line. */
    private fun mail(): String {
        fun line(name: String) = args[name]?.plain.orEmpty().replace(Regex("[\r\n]+"), " ").trim()
        val rows = mutableListOf<String>()
        for ((name, title) in listOf("to" to "To", "cc" to "Cc", "bcc" to "Bcc")) {
            val value = args[name]?.takeIf { it.plain.isNotEmpty() && (it as? JsonArray)?.isEmpty() != true } ?: continue
            rows += "$title: " + mailAddresses(value).joinToString(", ")
        }
        val subject = line("subject")
        rows += "Subject: " + if (subject.all { it.code < 128 }) subject else "=?UTF-8?B?${subject.base64()}?="
        line("in_reply_to").takeIf { it.isNotEmpty() }?.let { rows += "In-Reply-To: $it"; rows += "References: $it" }
        rows += listOf("MIME-Version: 1.0", "Content-Type: text/plain; charset=\"UTF-8\"", "Content-Transfer-Encoding: base64", "")
        rows += args["text"]?.plain.orEmpty().base64().chunked(76)
        return rows.joinToString("\r\n") + "\r\n"
    }

    companion object {
        val UTC: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC)
    }
}

internal fun String.base64(): String = Base64.getEncoder().encodeToString(encodeToByteArray())

private val MAIL_ADDRESS = Regex("""[^\s<>\r\n,;]+@[^\s<>\r\n,;]+""")

private fun mailAddresses(value: JsonElement): List<String> =
    (if (value is JsonArray) value.map { it.plain } else value.plain.split(",")).map { it.trim() }.filter { it.isNotEmpty() }
        .onEach { if (!MAIL_ADDRESS.matches(it)) throw wrong("'${it.take(80)}' is not an e-mail address.") }

/** A day ([LocalDate]), a time with its offset, or a time without one. */
internal fun connectorTime(text: String): Any {
    val value = text.trim()
    val tries = listOf<(String) -> Any>(LocalDate::parse, OffsetDateTime::parse, LocalDateTime::parse,
        { OffsetDateTime.parse(it, SPACED) })
    for (read in tries) try { return read(value) } catch (_: DateTimeParseException) { }
    throw wrong("'${value.take(40)}' is not a time. Use 2026-05-01T09:00:00+02:00 or 2026-05-01.")
}

private val SPACED = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm[:ss][XX]", Locale.ROOT)
private val ICS_UTC = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'", Locale.ROOT).withZone(ZoneOffset.UTC)
internal val ICS_DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd", Locale.ROOT)

private fun icsUtc(text: String, zone: ZoneId): String = when (val time = connectorTime(text)) {
    is LocalDate -> ICS_UTC.format(time.atStartOfDay(zone))
    is LocalDateTime -> ICS_UTC.format(time.atZone(zone))
    else -> ICS_UTC.format(time as OffsetDateTime)
}

private fun jsonValue(value: JsonElement): JsonElement =
    if (value is JsonPrimitive && value.isString) parsed(value.content) ?: throw wrong("values must be valid JSON.") else value

internal fun yes(value: JsonElement) = value.plain.trim().lowercase(Locale.ROOT) in setOf("true", "1", "yes", "on")

private fun transform(how: String, value: JsonElement?, context: TemplateContext): JsonElement? {
    if (how == "account") {
        val own = value?.let(::jsonValue) ?: JsonObject(emptyMap())
        if (own !is JsonObject) throw wrong("values must be an object.")
        return JsonObject(mapOf("accountId" to (context.lookup("account") ?: JsonNull)) + own)
    }
    checkNotNull(value)
    val text = value.plain
    fun said(result: String) = JsonPrimitive(result)
    return when (how) {
        "json" -> jsonValue(value)
        "list" -> JsonArray(when {
            value is JsonArray -> value.map { said(it.plain) }
            text.trim().startsWith("[") -> jsonValue(value).items.map { said(it.plain) }
            else -> text.split(",").map { it.trim() }.filter { it.isNotEmpty() }.map(::said)
        })
        "int" -> JsonPrimitive(text.trim().toLongOrNull() ?: throw wrong("'${text.take(40)}' is not a whole number."))
        "bool" -> JsonPrimitive(yes(value))
        "unseen" -> if (yes(value)) said("\$seen") else null
        "jmail" -> JsonArray(mailAddresses(value).map { buildJsonObject { put("email", it) } })
        "msmail" -> JsonArray(mailAddresses(value).map { buildJsonObject { put("emailAddress", buildJsonObject { put("address", it) }) } })
        "b64" -> said(text.base64())
        "b64url" -> said(Base64.getUrlEncoder().encodeToString(text.encodeToByteArray()))
        "quote" -> said(text.replace("'", "''"))
        "squote" -> said(text.replace("\\", "\\\\").replace("'", "\\'"))
        "noquote" -> said(text.replace("\\", " ").replace('"', '\''))
        "xml" -> said(text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;"))
        "icstext" -> said(text.replace("\\", "\\\\").replace("\r", "").replace("\n", "\\n").replace(",", "\\,").replace(";", "\\;"))
        "icsutc" -> said(icsUtc(text, context.zone))
        "ics" -> said(connectorTime(text).let { if (it is LocalDate) ";VALUE=DATE:" + ICS_DAY.format(it) else ":" + icsUtc(text, context.zone) })
        else -> throw wrong("unknown transform $how.")
    }
}

private val EXPRESSION = Regex("""\{(@?[A-Za-z_][\w.\-]*)([*?]?)(?::(\w+))?(?:\|(\{\}|\[\]|[^{}]*))?\}""")

private fun MatchResult.value(context: TemplateContext): JsonElement? {
    val how = groups[3]?.value
    val default = groups[4]?.value
    val value = context.lookup(groupValues[1])
    if (value == null || default != null && value is JsonPrimitive && value.isString && value.content.isEmpty()) {
        if (how == "account" && value == null) return transform(how, null, context)
        if (default == null) return null
        if (default.isEmpty()) return JsonPrimitive("")
        val chosen = if (default == "{}" || default == "[]") Json.parseToJsonElement(default) else JsonPrimitive(default)
        return if (how == null) chosen else transform(how, chosen, context)
    }
    return if (how == null) value else transform(how, value, context)
}

/** Puts the arguments into a template. What stays empty is left out, and null if that is everything. */
internal fun fill(template: JsonElement, context: TemplateContext): JsonElement? = when {
    template is JsonPrimitive && template.isString -> fill(template.content, context)
    template is JsonArray -> JsonArray(template.mapNotNull { fill(it, context) }).takeIf { template.isEmpty() || it.isNotEmpty() }
    template is JsonObject && template.keys == setOf("=") -> template.getValue("=")
    template is JsonObject -> {
        val out = LinkedHashMap<String, JsonElement>()
        for ((key, inner) in template) {
            val value = fill(inner, context) ?: continue
            if (key == "*") {
                if (value !is JsonObject) throw wrong("values must be an object.")
                value.forEach { (name, own) -> if (name !in template) out[name] = own }
            } else (if ("{" in key) fill(key, context)?.plain else key)?.let { out[it] = value }
        }
        JsonObject(out).takeIf { template.isEmpty() || it.isNotEmpty() }
    }
    else -> template
}

internal fun fill(template: String, context: TemplateContext): JsonElement? {
    EXPRESSION.matchEntire(template)?.let { return it.value(context) }
    var lost = false
    val text = EXPRESSION.replace(template) { part -> part.value(context)?.plain ?: "".also { lost = true } }
    return if (lost) null else JsonPrimitive(text)
}

private val PATH_PART = Regex("""(/?)(\{[^{}]*(?:\{\})?[^{}]*\})""")

/** Only the arguments are encoded, so that they can never become another path. */
internal fun fillPath(template: String, context: TemplateContext): String = PATH_PART.replace(template) { match ->
    val slash = match.groupValues[1]
    val expression = EXPRESSION.matchEntire(match.groupValues[2]) ?: throw wrong("this path is not allowed.")
    val name = expression.groupValues[1]
    val mark = expression.groupValues[2]
    val value = expression.value(context)?.plain ?: return@replace when (mark) {
        "?" -> ""
        "*" -> slash
        else -> throw wrong("$name is missing.")
    }
    if (name.startsWith("@base")) return@replace slash + value
    if (mark == "*") {
        val parts = (if (template.startsWith("origin:")) percentDecoded(value) else value).split("/").filter { it.isNotEmpty() }
        if (parts.any { it == "." || it == ".." }) throw wrong("this path is not allowed.")
        val tail = if (value.endsWith("/") && parts.isNotEmpty() && match.range.last == template.lastIndex) "/" else ""
        return@replace slash + parts.joinToString("/") { percentEncoded(it) } + tail
    }
    if (value.isEmpty()) throw wrong("$name is empty and is not allowed here.")
    if (value == "." || value == "..") throw wrong("$name is not allowed here.")
    slash + percentEncoded(value, if (name == "words") "@!$'()*+,;=:" else "")
}
