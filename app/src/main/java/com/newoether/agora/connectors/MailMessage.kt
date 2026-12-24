package com.newoether.agora.connectors

import java.nio.charset.Charset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale

/** One mail or one part of it, as far as reading its text and naming its attachments needs. */
internal class MailPart(raw: ByteArray) {
    private val headers: List<Pair<String, String>>
    private val body: ByteArray

    init {
        val text = String(raw, Charsets.ISO_8859_1)
        val end = Regex("\r?\n\r?\n").find(text)
        val head = String(raw, 0, end?.range?.first ?: raw.size, Charsets.UTF_8)
        body = end?.let { raw.copyOfRange(it.range.last + 1, raw.size) } ?: ByteArray(0)
        headers = head.replace(Regex("\r?\n[ \t]+"), " ").lines().filter { ':' in it }
            .map { it.substringBefore(':').trim().lowercase(Locale.ROOT) to it.substringAfter(':').trim() }
    }

    fun raw(name: String): String = headers.firstOrNull { it.first == name.lowercase(Locale.ROOT) }?.second.orEmpty()
    fun header(name: String): String = decodedWords(raw(name)).replace(Regex("""\s+"""), " ").trim()

    private val type = raw("content-type").substringBefore(';').trim().lowercase(Locale.ROOT).ifEmpty { "text/plain" }
    private val fileName: String? = parameter("content-disposition", "filename") ?: parameter("content-type", "name")
    private val isAttachment get() = fileName != null || raw("content-disposition").startsWith("attachment", true)

    /** A parameter such as charset, also in the two ways to write other letters. */
    private fun parameter(header: String, name: String): String? {
        val text = raw(header)
        Regex("""(?i);\s*${Regex.escape(name)}\*(?:0\*)?\s*=\s*"?([^;"]+)""").find(text)?.groupValues?.get(1)?.let { value ->
            val parts = value.trim().split("'", limit = 3)
            return if (parts.size == 3) percentDecoded(parts[2]) else percentDecoded(value.trim())
        }
        val plain = Regex("""(?i);\s*${Regex.escape(name)}\s*=\s*(?:"((?:\\.|[^"\\])*)"|([^\s;]+))""").find(text) ?: return null
        return decodedWords(plain.groups[1]?.value?.replace(Regex("""\\(.)"""), "$1") ?: plain.groupValues[2])
    }

    val content: ByteArray by lazy {
        when (raw("content-transfer-encoding").trim().lowercase(Locale.ROOT)) {
            "base64" -> Base64.getMimeDecoder().runCatching { decode(body) }.getOrDefault(ByteArray(0))
            "quoted-printable" -> unquoted(body, underscores = false)
            else -> body
        }
    }

    val text: String get() = String(content, charset(parameter("content-type", "charset"), content))

    private val parts: List<MailPart> by lazy {
        if (type == "message/rfc822" && !isAttachment) return@lazy listOf(MailPart(content))
        val boundary = parameter("content-type", "boundary")?.takeIf { type.startsWith("multipart/") && it.isNotEmpty() } ?: return@lazy emptyList()
        val whole = String(body, Charsets.ISO_8859_1)
        val cuts = Regex("(?m)^--${Regex.escape(boundary)}(--)?[ \t]*\r?$\n?").findAll(whole).toList()
        cuts.mapIndexedNotNull { index, cut ->
            if (cut.groups[1] != null) return@mapIndexedNotNull null
            val end = cuts.getOrNull(index + 1)?.range?.first ?: whole.length
            MailPart(whole.substring(minOf(cut.range.last + 1, end), end).removeSuffix("\n").removeSuffix("\r").toByteArray(Charsets.ISO_8859_1))
        }
    }

    class Attachment(val name: String, val type: String, val part: MailPart) { val size get() = part.content.size }

    /** The readable text and what is attached. */
    fun read(): Pair<String, List<Attachment>> {
        val plain = mutableListOf<String>()
        val rich = mutableListOf<String>()
        val files = mutableListOf<Attachment>()
        fun walk(part: MailPart, depth: Int) {
            if (part.parts.isNotEmpty() && depth < 20) return part.parts.forEach { walk(it, depth + 1) }
            when {
                part.type.startsWith("multipart/") -> Unit
                part.isAttachment || !part.type.startsWith("text/") ->
                    files += Attachment((part.fileName ?: "unnamed").filter { it >= ' ' }, part.type, part)
                part.type == "text/html" -> rich += part.text
                else -> plain += part.text
            }
        }
        walk(this, 0)
        val text = plain.joinToString("\n").replace("\r\n", "\n").trim()
        return text.ifEmpty { rich.joinToString("\n\n") { htmlText(it) } } to files
    }

    companion object {
        private fun charset(name: String?, bytes: ByteArray): Charset = try {
            if (name.isNullOrBlank()) Charsets.UTF_8 else Charset.forName(name.trim())
        } catch (_: IllegalArgumentException) {
            if (bytes.any { it < 0 }) Charsets.ISO_8859_1 else Charsets.UTF_8
        }

        private fun unquoted(data: ByteArray, underscores: Boolean): ByteArray {
            val out = java.io.ByteArrayOutputStream(data.size)
            var i = 0
            while (i < data.size) {
                val c = data[i].toInt().toChar()
                if (c == '=' && i + 1 < data.size) {
                    if (data[i + 1] == '\n'.code.toByte()) { i += 2; continue }
                    if (data[i + 1] == '\r'.code.toByte()) { i += 3; continue }
                    val code = if (i + 2 < data.size) String(data, i + 1, 2, Charsets.ISO_8859_1).toIntOrNull(16) else null
                    if (code != null) { out.write(code); i += 3; continue }
                }
                out.write(if (underscores && c == '_') 32 else data[i].toInt())
                i++
            }
            return out.toByteArray()
        }

        private val WORD = Regex("""=\?([^?\s]+)\?([bBqQ])\?([^?\s]*)\?=""")

        /** Headers write other letters as =?utf-8?B?…?=. */
        fun decodedWords(text: String): String {
            if ("=?" !in text) return text
            return WORD.replace(text.replace(Regex("""(\?=)\s+(=\?)"""), "$1$2")) { word ->
                val (name, how, value) = word.destructured
                val bytes = if (how.equals("b", true)) Base64.getMimeDecoder().runCatching { decode(value) }.getOrNull()
                else unquoted(value.toByteArray(Charsets.ISO_8859_1), underscores = true)
                bytes?.let { String(it, charset(name.substringBefore('*'), it)) } ?: word.value
            }
        }
    }
}

/** A person in a mail header. */
internal class MailPerson(val name: String, val address: String) {
    override fun toString() = when {
        name.isEmpty() -> address
        name.all { it.isLetterOrDigit() && it.code < 128 || it == ' ' } -> "$name <$address>"
        name.any { it.code > 127 } -> "${encodedWords(name)} <$address>"
        else -> "\"${name.replace("\\", "\\\\").replace("\"", "\\\"")}\" <$address>"
    }

    companion object {
        private val ADDRESS = Regex("""[^\s@<>,;:"()\[\]\\]+@[^\s@<>,;:"()\[\]\\]+""")
        private val ENTRY = Regex("""\s*(?:(?:"((?:\\.|[^"\\])*)"\s*|([^<>,"]*))<([^<>]*)>\s*|\s*([^,<>"]+?)\s*)(?=,|$)""")

        /** Reads a list such as `Anna <a@example.org>, b@example.org`; [what] names it in the refusal. */
        fun list(value: String, what: String, needed: Boolean = false): List<MailPerson> {
            if (value.any { it in "\r\n\u0000" }) throw wrong("$what holds a line break.")
            val out = mutableListOf<MailPerson>()
            var at = 0
            while (at < value.length) {
                if (value[at] == ',' || value[at] == ' ') { at++; continue }
                val match = ENTRY.matchAt(value, at)
                    ?: throw wrong("'${value.drop(at).take(80)}' in $what is not an e-mail address.")
                val name = (match.groups[1]?.value?.replace(Regex("""\\(.)"""), "$1") ?: match.groups[2]?.value.orEmpty()).trim()
                val address = (match.groups[3]?.value ?: match.groupValues[4]).trim()
                if (!ADDRESS.matches(address)) throw wrong("'${address.take(80)}' in $what is not an e-mail address.")
                if (address.any { it.code > 127 }) throw wrong("the app cannot send to addresses with other than plain letters.")
                out += MailPerson(name, address)
                at = match.range.last + 1
            }
            if (needed && out.isEmpty()) throw wrong("$what is missing.")
            if (out.size > 100) throw wrong("more than 100 people in $what.")
            return out
        }
    }
}

/** At most 75 characters per word, as the rules for mail want it. */
internal fun encodedWords(text: String): String {
    if (text.all { it.code in 32..126 } && "=?" !in text) return text
    val words = mutableListOf<String>()
    val current = StringBuilder()
    var size = 0
    var i = 0
    while (i < text.length) {
        val letter = String(Character.toChars(text.codePointAt(i)))
        val length = letter.encodeToByteArray().size
        if (size + length > 42) { words += current.toString(); current.clear(); size = 0 }
        current.append(letter)
        size += length
        i += letter.length
    }
    words += current.toString()
    return words.joinToString("\r\n ") { "=?utf-8?B?${it.base64()}?=" }
}

internal val MAIL_DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("EEE, d MMM yyyy HH:mm:ss Z", Locale.ENGLISH)

/** A plain text mail. No value can add a header line. */
internal fun composedMail(
    from: MailPerson, to: List<MailPerson>, cc: List<MailPerson>, subject: String, text: String, now: ZonedDateTime, id: String, references: List<String>,
): ByteArray = buildString {
    fun line(name: String, value: String) { append(name).append(": ").append(value).append("\r\n") }
    line("From", from.toString())
    if (to.isNotEmpty()) line("To", to.joinToString(",\r\n "))
    if (cc.isNotEmpty()) line("Cc", cc.joinToString(",\r\n "))
    line("Subject", encodedWords(subject.replace(Regex("""\s+"""), " ").trim()))
    line("Date", MAIL_DATE.format(now))
    line("Message-ID", id)
    if (references.isNotEmpty()) {
        line("In-Reply-To", references.last())
        line("References", references.takeLast(20).joinToString("\r\n "))
    }
    line("MIME-Version", "1.0")
    line("Content-Type", "text/plain; charset=\"utf-8\"")
    line("Content-Transfer-Encoding", "base64")
    append("\r\n")
    text.replace("\r\n", "\n").replace("\n", "\r\n").base64().chunked(76).forEach { append(it).append("\r\n") }
}.encodeToByteArray()
