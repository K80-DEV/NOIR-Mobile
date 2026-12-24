package com.newoether.agora.connectors

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.util.Base64
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.w3c.dom.Element
import org.w3c.dom.Node

private const val ANSWER_CHARS = 30_000

/** Null for a missing value and for null itself. */
internal fun pointer(data: JsonElement?, path: String?): JsonElement? {
    if (path.isNullOrEmpty()) return data
    var at = data
    for (part in path.split("/").drop(1)) at = when (at) {
        is JsonObject -> at[part]
        is JsonArray -> part.toIntOrNull()?.let { at.getOrNull(if (it < 0) at.size + it else it) }
        else -> null
    }
    return at?.takeIf { it !is JsonNull }
}

/** Something that says more than null, false, 0 or an empty text, list or object. */
internal val JsonElement?.isSomething: Boolean get() = when (this) {
    null, is JsonNull -> false
    is JsonObject -> isNotEmpty()
    is JsonArray -> isNotEmpty()
    is JsonPrimitive -> if (isString) content.isNotEmpty() else content != "false" && content.toDoubleOrNull() != 0.0
}

internal fun pruned(value: JsonElement, drop: Regex?): JsonElement = when (value) {
    is JsonObject -> JsonObject(value.filter { (key, inner) -> inner !is JsonNull && drop?.containsMatchIn(key) != true }.mapValues { pruned(it.value, drop) })
    is JsonArray -> JsonArray(value.map { pruned(it, drop) })
    else -> value
}

/** What is left if only keys in [names] count, at any depth. */
internal fun kept(value: JsonElement, names: Set<String>): JsonElement? = when (value) {
    is JsonObject -> JsonObject(buildMap {
        for ((key, inner) in value) {
            if (key.lowercase(Locale.ROOT) in names) put(key, inner) else kept(inner, names)?.let { put(key, it) }
        }
    }).takeIf { it.isNotEmpty() }
    is JsonArray -> JsonArray(value.mapNotNull { kept(it, names) }).takeIf { it.isNotEmpty() }
    else -> null
}

/** Exactly these keys, such as name or owner.name. */
internal fun picked(value: JsonElement, paths: List<String>): JsonElement = when (value) {
    is JsonArray -> JsonArray(value.map { picked(it, paths) })
    is JsonObject -> JsonObject(buildMap { paths.forEach { path -> pointer(value, "/" + path.replace('.', '/'))?.let { put(path, it) } } })
    else -> value
}

internal fun shortened(text: String, tail: Boolean = false): String {
    // Counted as the server counts, where a character outside the basic plane is one.
    val length = text.codePointCount(0, text.length)
    if (length <= ANSWER_CHARS) return text
    if (tail) return "[${length - ANSWER_CHARS} characters before this were left out]\n" + text.substring(text.offsetByCodePoints(0, length - ANSWER_CHARS))
    return text.substring(0, text.offsetByCodePoints(0, ANSWER_CHARS)) +
        "\n[Cut after $ANSWER_CHARS of $length characters. Name fields, filter or ask for a smaller page.]"
}

/** The text of an HTML mail. */
internal fun htmlText(page: String): String {
    var text = page.replace(Regex("""<(script|style|head)\b.*?</\1\s*>|<!--.*?-->""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)), " ")
    text = text.replace(Regex("""<(br|/p|/div|/tr|/li|/h[1-6])\b[^>]*>""", RegexOption.IGNORE_CASE), "\n").replace(Regex("<[^>]*>"), "")
    for ((name, sign) in listOf("&nbsp;" to " ", "&lt;" to "<", "&gt;" to ">", "&quot;" to "\"", "&#39;" to "'", "&amp;" to "&")) text = text.replace(name, sign)
    return text.replace(Regex("[ \t]+"), " ").replace(Regex("""\s*\n\s*"""), "\n").trim()
}

/** One Gmail message without its wrapping. */
internal fun gmailMessage(message: JsonElement): JsonObject {
    val payload = message["payload"]
    val head = payload["headers"].items.associate { it["name"].text.orEmpty().lowercase(Locale.ROOT) to it["value"] }
    val texts = mutableMapOf<String, String>()
    val files = mutableListOf<JsonElement>()
    fun walk(part: JsonElement?) {
        val body = part["body"]
        val name = part["filename"].text.orEmpty()
        val type = part["mimeType"].text.orEmpty()
        val data = body["data"].text.orEmpty()
        if (name.isNotEmpty()) files += JsonObject(mapOf("name" to JsonPrimitive(name), "id" to (body["attachmentId"] ?: JsonNull), "size" to (body["size"] ?: JsonNull)))
        else if (data.isNotEmpty() && (type == "text/plain" || type == "text/html")) {
            texts.getOrPut(type) { runCatching { Base64.getUrlDecoder().decode(data.trimEnd('=')).decodeToString() }.getOrDefault("") }
        }
        part["parts"].items.forEach(::walk)
    }
    walk(payload)
    return JsonObject(buildMap {
        put("id", message["id"] ?: JsonNull)
        put("thread_id", message["threadId"] ?: JsonNull)
        for (key in listOf("date", "from", "to", "cc", "subject", "message-id")) head[key]?.takeIf { it.isSomething }?.let { put(key, it) }
        put("labels", message["labelIds"] ?: JsonNull)
        if (texts.isNotEmpty()) put("text", JsonPrimitive(texts["text/plain"]?.takeIf { it.isNotBlank() } ?: htmlText(texts["text/html"].orEmpty())))
        else message["snippet"]?.takeIf { it.isSomething }?.let { put("preview", it) }
        if (files.isNotEmpty()) put("attachments", JsonArray(files))
    })
}

private val DAV_NAMES = mapOf("getcontentlength" to "size", "getlastmodified" to "changed", "getcontenttype" to "type", "resourcetype" to "is")

/** The files or entries in a WebDAV or CalDAV answer. */
internal fun davRows(body: ByteArray): JsonArray {
    val start = body.decodeToString().lowercase(Locale.ROOT)
    if ("<!doctype" in start.take(4096) || "<!entity" in start) throw wrong("the answer is not a plain DAV answer.")
    val root = try {
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder().apply { setErrorHandler(null) }.parse(body.inputStream()).documentElement
    } catch (_: Exception) {
        throw wrong("the service answered with broken XML.")
    }
    fun Node.elements() = (0 until childNodes.length).mapNotNull { childNodes.item(it) as? Element }
    fun Element.child(name: String) = elements().firstOrNull { it.localName == name && it.namespaceURI == "DAV:" }
    val responses = root.getElementsByTagNameNS("DAV:", "response")
    return JsonArray((0 until responses.length).map { index ->
        val response = responses.item(index) as Element
        JsonObject(buildMap {
            put("href", JsonPrimitive(response.child("href")?.textContent.orEmpty().trim()))
            for (stat in response.elements().filter { it.localName == "propstat" }) {
                if (" 200 " !in (stat.child("status")?.textContent ?: " 200 ") + " ") continue
                for (property in stat.elements().filter { it.localName == "prop" }.flatMap { it.elements() }) {
                    val value: JsonElement = when (property.localName) {
                        "resourcetype" -> JsonArray(property.elements().map { JsonPrimitive(it.localName) })
                        "supported-calendar-component-set" -> JsonArray(property.elements().map { JsonPrimitive(it.getAttribute("name")) })
                        else -> JsonPrimitive(property.firstChild?.takeIf { it.nodeType == Node.TEXT_NODE || it.nodeType == Node.CDATA_SECTION_NODE }?.textContent.orEmpty().trim())
                    }
                    if (value.isSomething) put(DAV_NAMES[property.localName] ?: property.localName, value)
                }
            }
        })
    })
}

/** Docker frames each piece of a log. */
internal fun dockerLog(body: ByteArray): String {
    val out = java.io.ByteArrayOutputStream()
    var i = 0
    while (i + 8 <= body.size && body[i] in 0..2 && body[i + 1].toInt() == 0 && body[i + 2].toInt() == 0 && body[i + 3].toInt() == 0) {
        val size = (4..7).fold(0L) { sum, at -> sum shl 8 or (body[i + at].toLong() and 0xff) }
        val end = minOf(i + 8 + size, body.size.toLong()).toInt()
        out.write(body, i + 8, end - i - 8)
        i = end
    }
    return (if (i > 0) out.toByteArray() else body).decodeToString()
}

private val EVENT = Regex("""BEGIN:VEVENT\r?\n(.*?)END:VEVENT""", RegexOption.DOT_MATCHES_ALL)

/** The events of a calendar file in the days that were asked for. */
internal fun icsEvents(text: String, context: TemplateContext): JsonArray {
    val from = context.args["from"]?.takeIf { it.isSomething }?.let { connectorTime(it.plain) }
    val start = when (from) {
        null -> context.today
        is LocalDate -> from
        is LocalDateTime -> from.toLocalDate()
        else -> (from as OffsetDateTime).toLocalDate()
    }
    val asked = context.args["days"]?.takeIf { it.isSomething }?.plain ?: "30"
    val days = asked.trim().toLongOrNull() ?: throw wrong("'${asked.take(40)}' is not a whole number.")
    val end = ICS_DAY.format(start.plusDays(days.coerceIn(1, 3660)))
    val first = ICS_DAY.format(start)
    val words = context.args["words"]?.plain.orEmpty().lowercase(Locale.ROOT)
    val rows = EVENT.findAll(text.replace(Regex("""\r?\n[ \t]"""), "")).mapNotNull { event ->
        val fields = mutableMapOf<String, String>()
        for (line in event.groupValues[1].lines()) {
            val name = line.substringBefore(':').substringBefore(';').uppercase(Locale.ROOT)
            fields.getOrPut(name) { line.substringAfter(':', "").replace("\\n", " ").replace("\\,", ",").replace("\\;", ";").trim() }
        }
        val day = fields["DTSTART"].orEmpty().take(8)
        val repeats = fields["RRULE"].orEmpty()
        val until = if (repeats.isNotEmpty()) Regex("""UNTIL=(\d{8})""").find(repeats)?.groupValues?.get(1) ?: "99999999"
        else fields["DTEND"].orEmpty().ifEmpty { day }.take(8)
        if (day.isEmpty() || day >= end || until < first) return@mapNotNull null
        if (words.isNotEmpty() && words !in fields.values.joinToString(" ").lowercase(Locale.ROOT)) return@mapNotNull null
        val row = listOf("title" to fields["SUMMARY"], "start" to fields["DTSTART"], "end" to fields["DTEND"], "repeats" to repeats,
            "not_on" to fields["EXDATE"], "place" to fields["LOCATION"], "text" to fields["DESCRIPTION"]?.take(500))
        Triple(if (repeats.isEmpty()) day else "0", fields["DTSTART"].orEmpty(),
            JsonObject(row.filter { !it.second.isNullOrEmpty() }.associate { it.first to JsonPrimitive(it.second) }))
    }.toList()
    return JsonArray(rows.sortedWith(compareBy({ it.first }, { it.second })).map { it.third })
}
