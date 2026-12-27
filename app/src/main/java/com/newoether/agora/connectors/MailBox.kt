package com.newoether.agora.connectors

import com.newoether.agora.connectors.ConnectorException.Kind
import java.io.Closeable
import java.io.IOException
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.Base64
import java.util.Locale
import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * E-mail over IMAP and SMTP, for every provider that offers them. The actions and their answers are
 * those of the server's `connectors/mail.py`. One box does one action.
 */
internal class MailBox(private val service: String, private val entry: ConnectorEntry, private val zone: ZoneId, private val pauseMs: Long = 1500) {
    private val servers = MailServers.of(entry.address)
    private val lines = mutableListOf<Closeable>()
    private var line: MailLine? = null
    private var count = 0
    private var abilities = emptySet<String>()

    /** An untagged answer. Each literal in it is replaced by [LITERAL]. */
    private class Row(val text: String, val literals: List<ByteArray>)
    private class Folder(val shown: String, val name: String, val flags: List<String>)

    suspend fun run(message: JsonObject): JsonElement = try {
        MailLine.blocking(lines) { act(message) }
    } catch (known: ConnectorException) {
        throw known
    } catch (failure: IOException) {
        throw ConnectorException(Kind.UNREACHABLE, "Error: $service: the connection to the mail server broke off (${failure.javaClass.simpleName}).")
    } finally {
        synchronized(lines) { lines.forEach(Closeable::close) }
    }

    private fun act(m: JsonObject): JsonElement = when (val action = m["do"].text) {
        "folders" -> folders()
        "status" -> status(m)
        "search" -> search(m)
        "read" -> read(m)
        "attachment" -> attachment(m)
        "mark" -> mark(m)
        "move" -> said { val to = folder(m.of("to")); val ids = ids(m); enter(m, true); move(ids, to) }
        "trash" -> said {
            val trash = folder("trash")
            val ids = ids(m)
            if (enter(m, true) == trash) throw wrong("this is already in the trash. delete removes it for good.")
            move(ids, trash)
        }
        "delete" -> said {
            val ids = ids(m)
            enter(m, true)
            command("UID STORE $ids +FLAGS.SILENT (\\Deleted)", "mark")
            expunge(ids) ?: "Deleted for good."
        }
        "folder_new" -> said { command("CREATE " + quoted(encodedFolder(m.of("name"))), "create the folder"); "Created." }
        "folder_rename" -> said { command("RENAME ${quoted(folder(m.of("name")))} ${quoted(encodedFolder(m.of("to")))}", "rename the folder"); "Renamed." }
        "folder_delete" -> said {
            val name = folder(m.of("name"))
            if (name.equals("INBOX", true)) throw wrong("the inbox cannot be deleted.")
            command("DELETE " + quoted(name), "delete the folder")
            "Deleted."
        }
        "draft" -> said { append(folder("drafts"), compose(m, needed = false).bytes, "\\Draft \\Seen", "save the draft"); "The draft is saved." }
        "send" -> said { send(m) }
        else -> throw wrong("unknown action $action.")
    }

    private fun said(work: () -> String): JsonElement = JsonPrimitive(work())
    private fun JsonObject.of(name: String): String = this[name]?.plain.orEmpty()

    // --- IMAP
    private fun imap(): MailLine = line ?: MailLine.open(service, servers.imap, false, entry.certificate, lines).also { new ->
        line = new
        // A server on port 993 greets first. With STARTTLS the greeting came before.
        if (servers.imap.port == 993 && !new.line().startsWith("* OK")) throw wrong("the mail server does not want to talk.")
        learn(command("CAPABILITY", "say what it can do"))
        val signedIn = MailLookup.names(servers.imap.name, entry.user).any { name ->
            try {
                if ("AUTH=PLAIN" in abilities) command("AUTHENTICATE PLAIN", "sign in", "\u0000$name\u0000${entry.secret}".base64().encodeToByteArray())
                else command("LOGIN ${quoted(name)} ${quoted(entry.secret)}", "sign in")
                true
            } catch (_: MailRefusal) { false }
        }
        if (!signedIn) {
            throw ConnectorException(Kind.REFUSED, "Error: $service: the mail server did not accept the login. Many providers want an app password or the one that Proton Bridge shows.")
        }
        learn(command("CAPABILITY", "say what it can do"))
    }

    private fun learn(rows: List<Row>) {
        rows.firstOrNull { it.text.startsWith("CAPABILITY", true) }?.let { abilities = it.text.uppercase(Locale.ROOT).split(" ").toSet() }
    }

    private class MailRefusal(message: String) : IOException(message)

    /** Sends one command and collects the untagged answers. [literal] goes out when the server is ready for it. */
    private fun command(text: String, doing: String, literal: ByteArray? = null): List<Row> {
        val line = line ?: imap()
        val tag = "n${++count}"
        line.write("$tag $text")
        val rows = mutableListOf<Row>()
        var waiting = literal
        while (true) {
            var part = line.line()
            if (part.startsWith("+")) {
                line.write(waiting ?: ByteArray(0))
                line.write("")
                waiting = null
                continue
            }
            val literals = mutableListOf<ByteArray>()
            val whole = StringBuilder()
            while (true) {
                val size = SIZE.find(part)
                if (size == null) { whole.append(part); break }
                whole.append(part, 0, size.range.first).append(LITERAL)
                literals += line.bytes(size.groupValues[1].toIntOrNull() ?: throw IOException("literal"))
                part = line.line()
            }
            val answer = whole.toString()
            if (answer.startsWith("* ")) rows += Row(answer.drop(2), literals)
            else if (answer.startsWith("$tag ")) {
                val said = answer.drop(tag.length + 1)
                if (said.startsWith("OK", true)) return rows
                throw MailRefusal("Error: $service: the server refused to $doing: ${said.substringAfter(' ', "").take(300)}")
            }
            if (rows.size > 200_000) throw IOException("answer too long")
        }
    }

    private val known: List<Folder> by lazy {
        command("LIST \"\" \"*\"", "list the folders").mapNotNull { row ->
            val match = LIST.matchEntire(row.text) ?: return@mapNotNull null
            val written = match.groupValues[2].trim()
            val name = when {
                written == LITERAL -> row.literals.last().decodeToString()
                written.startsWith("\"") -> written.removeSurrounding("\"").replace(Regex("""\\(.)"""), "$1")
                else -> written
            }
            Folder(decodedFolder(name), name, match.groupValues[1].lowercase(Locale.ROOT).split(" "))
        }
    }

    /** The real name of a folder, also for sent, trash, drafts, archive and spam in every language. */
    private fun folder(wanted: String): String {
        val name = wanted.trim().ifEmpty { "INBOX" }
        known.firstOrNull { it.shown == name }?.let { return it.name }
        known.firstOrNull { it.shown.equals(name, true) }?.let { return it.name }
        if (name.equals("inbox", true)) return "INBOX"
        val signs = SPECIAL[name.lowercase(Locale.ROOT)].orEmpty()
        return (known.firstOrNull { signs.firstOrNull() in it.flags } ?: signs.drop(1).firstNotNullOfOrNull { sign ->
            known.firstOrNull { it.shown.lowercase(Locale.ROOT).split('/', '.').last() == sign }
        })?.name ?: throw wrong("there is no folder '${name.take(80)}'. folders shows all.")
    }

    private fun enter(m: JsonObject, write: Boolean = false): String {
        val name = folder(m.of("folder"))
        command((if (write) "SELECT " else "EXAMINE ") + quoted(name), "open the folder")
        return name
    }

    private fun ids(m: JsonObject, name: String = "id"): String = m.of(name).takeIf { IDS.matches(it) }?.filterNot { it.isWhitespace() }
        ?: throw wrong("$name is the number that search shows, or several with commas, at most 100.")

    private fun folders() = buildJsonArray {
        for (folder in known) if ("\\noselect" !in folder.flags) add(buildJsonObject {
            put("name", folder.shown)
            SPECIAL.entries.firstOrNull { it.value.first() in folder.flags }?.let { put("is", it.key) }
        })
    }

    private fun status(m: JsonObject): JsonElement {
        val name = folder(m.of("folder"))
        val text = command("STATUS ${quoted(name)} (MESSAGES UNSEEN)", "count").joinToString(" ") { it.text }
        fun number(what: String) = Regex("""\b$what (\d+)""").findAll(text).lastOrNull()?.groupValues?.get(1)?.toLongOrNull()
        return buildJsonObject {
            put("folder", decodedFolder(name))
            put("mails", number("MESSAGES"))
            put("unread", number("UNSEEN"))
        }
    }

    /** Words with other than plain letters go one by one, because a line can hold only one of them. */
    private fun find(criteria: List<String>, words: List<Pair<String, String>>): List<Long> {
        val (plain, special) = words.partition { (_, value) -> value.all { it.code < 128 } }
        val line = (criteria + plain.map { (key, value) -> "$key ${quoted(value)}" }).joinToString(" ").ifEmpty { "ALL" }
        fun hits(rows: List<Row>) = rows.filter { it.text.startsWith("SEARCH", true) }.flatMap { it.text.split(" ").mapNotNull(String::toLongOrNull) }
        var found = hits(command("UID SEARCH $line", "search"))
        for ((key, value) in special) {
            val bytes = value.encodeToByteArray()
            val own = hits(command("UID SEARCH CHARSET UTF-8 $key {${bytes.size}}", "search", bytes)).toSet()
            found = found.filter { it in own }
        }
        return found.sorted()
    }

    private fun day(text: String): String = try {
        IMAP_DAY.format(LocalDate.parse(text.trim().take(10)))
    } catch (_: DateTimeParseException) {
        throw wrong("'${text.take(40)}' is not a day. Use 2026-05-01.")
    }

    private fun search(m: JsonObject): JsonElement {
        enter(m)
        val criteria = buildList {
            if (m["unread"]?.let(::yes) == true) add("UNSEEN")
            if (m["flagged"]?.let(::yes) == true) add("FLAGGED")
            m.of("since").takeIf { it.isNotEmpty() }?.let { add("SINCE " + day(it)) }
            m.of("before").takeIf { it.isNotEmpty() }?.let { add("BEFORE " + day(it)) }
        }
        val words = listOf("from" to "FROM", "to" to "TO", "subject" to "SUBJECT", "words" to "TEXT")
            .map { (name, key) -> key to m.of(name).trim() }.filter { it.second.isNotEmpty() }
        val found = find(criteria, words)
        val most = (m.of("max").toIntOrNull() ?: 20).coerceIn(1, 100)
        return buildJsonObject {
            put("found", found.size)
            put("mails", heads(found.takeLast(most)))
        }
    }

    private fun heads(ids: List<Long>): JsonArray {
        if (ids.isEmpty()) return JsonArray(emptyList())
        val rows = command("UID FETCH ${ids.joinToString(",")} (UID FLAGS RFC822.SIZE BODY.PEEK[HEADER.FIELDS (FROM TO CC SUBJECT DATE MESSAGE-ID)])", "read")
        return JsonArray(rows.mapNotNull { row ->
            val uid = UID.find(row.text)?.groupValues?.get(1)?.toLongOrNull() ?: return@mapNotNull null
            val head = MailPart(row.literals.firstOrNull() ?: return@mapNotNull null)
            val flags = FLAGS.find(row.text)?.groupValues?.get(1)?.lowercase(Locale.ROOT)
            uid to buildJsonObject {
                put("id", uid)
                put("from", head.header("from"))
                put("to", head.header("to").take(300))
                put("subject", head.header("subject"))
                put("date", head.header("date"))
                put("unread", flags != null && "\\seen" !in flags)
                put("flagged", flags != null && "\\flagged" in flags)
                put("size", BYTES.find(row.text)?.groupValues?.get(1)?.toLongOrNull())
            }
        }.sortedByDescending { it.first }.map { it.second })
    }

    /** One mail, and whether only its beginning was read because it is very large. */
    private fun raw(uid: String): Pair<ByteArray, Boolean> {
        fun missing(): Nothing = throw wrong("there is no mail $uid in this folder.")
        val size = command("UID FETCH $uid (RFC822.SIZE)", "read").firstNotNullOfOrNull { BYTES.find(it.text) }?.groupValues?.get(1)?.toLongOrNull() ?: missing()
        val cut = size > WHOLE_MAIL
        val rows = command("UID FETCH $uid (BODY.PEEK[]${if (cut) "<0.2000000>" else ""})", "read")
        return (rows.firstNotNullOfOrNull { it.literals.firstOrNull() } ?: missing()) to cut
    }

    private fun read(m: JsonObject): JsonElement {
        val ids = ids(m).split(",")
        if (ids.size > 5) throw wrong("read at most 5 mails at once.")
        enter(m)
        val mails = ids.map { uid ->
            val (data, cut) = raw(uid)
            val mail = MailPart(data)
            val (text, files) = mail.read()
            buildJsonObject {
                put("id", uid.toLong())
                if (cut) put("note", "This mail is very large; only its beginning was read.")
                for (name in listOf("from", "to", "cc", "reply-to", "date", "subject")) {
                    if (mail.raw(name).isNotEmpty()) put(name.replace('-', '_'), mail.header(name))
                }
                put("text", text)
                put("attachments", buildJsonArray { files.forEach { add(buildJsonObject { put("name", it.name); put("type", it.type); put("size", it.size) }) } })
            }
        }
        return mails.singleOrNull() ?: JsonArray(mails)
    }

    private fun attachment(m: JsonObject): JsonElement {
        enter(m)
        val file = MailPart(raw(ids(m).substringBefore(",")).first).read().second.firstOrNull { it.name == m.of("name") }
            ?: throw wrong("this mail has no attachment with this name.")
        val readable = Regex("""^(text/|message/|application/(json|xml|csv|x-yaml|ics))""").containsMatchIn(file.type)
        if (!readable || file.part.content.take(4000).any { it.toInt() == 0 }) {
            throw wrong("${file.name.take(120)} is a file (${file.type}, ${file.size} bytes), which cannot be shown here.")
        }
        return JsonPrimitive(if (file.type == "text/html") htmlText(file.part.text) else file.part.text)
    }

    private fun mark(m: JsonObject): JsonElement {
        val change = when (m.of("as").lowercase(Locale.ROOT)) {
            "read" -> "+FLAGS.SILENT (\\Seen)"
            "unread" -> "-FLAGS.SILENT (\\Seen)"
            "flagged" -> "+FLAGS.SILENT (\\Flagged)"
            "unflagged" -> "-FLAGS.SILENT (\\Flagged)"
            else -> throw wrong("as is read, unread, flagged or unflagged.")
        }
        val ids = ids(m)
        enter(m, true)
        command("UID STORE $ids $change", "mark")
        return JsonPrimitive("Marked.")
    }

    private fun move(ids: String, target: String): String {
        if ("MOVE" in abilities) {
            command("UID MOVE $ids ${quoted(target)}", "move")
            return "Moved."
        }
        command("UID COPY $ids ${quoted(target)}", "copy")
        command("UID STORE $ids +FLAGS.SILENT (\\Deleted)", "mark")
        return expunge(ids) ?: "Moved."
    }

    private fun expunge(ids: String): String? {
        // A plain EXPUNGE would also remove what others marked.
        if ("UIDPLUS" !in abilities) return "Marked as deleted. This server removes them when the folder is cleaned up."
        command("UID EXPUNGE $ids", "delete")
        return null
    }

    private fun append(folder: String, mail: ByteArray, flags: String, doing: String) {
        command("APPEND ${quoted(folder)} ($flags) {${mail.size}}", doing, mail)
    }

    // --- sending
    private class Composed(val bytes: ByteArray, val id: String, val from: String, val people: List<String>)

    private fun people(m: JsonObject, name: String, needed: Boolean = false) =
        MailPerson.list(m[name].let { value -> (value as? JsonArray)?.joinToString(",") { it.plain } ?: value?.plain.orEmpty() }, name, needed)

    private fun compose(m: JsonObject, needed: Boolean = true): Composed {
        val from = MailPerson.list(m.of("from").ifEmpty { entry.user.takeIf { '@' in it }.orEmpty() }, "from", needed = true).singleOrNull()
            ?: throw wrong("from is one address.")
        val to = people(m, "to", needed)
        val cc = people(m, "cc")
        val bcc = people(m, "bcc")
        val references = if (m.of("reply_to").isEmpty()) emptyList() else {
            enter(m)
            val old = MailPart(raw(ids(m, "reply_to").substringBefore(",")).first)
            Regex("""<[^<>\s]{1,300}>""").findAll(old.raw("references") + " " + old.raw("message-id")).map { it.value }.toList()
        }
        val id = "<${UUID.randomUUID()}@${from.address.substringAfterLast('@')}>"
        return Composed(composedMail(from, to, cc, m.of("subject"), m.of("text"), ZonedDateTime.now(zone), id, references), id, from.address,
            (to + cc + bcc).map { it.address }.distinct())
    }

    private fun send(m: JsonObject): String {
        val host = servers.smtp ?: throw wrong("no server for sending is set. The user can add it to the address under Settings, Connectors.")
        val mail = compose(m)
        val refused = mutableListOf<String>()
        MailLine.open(service, host, true, entry.certificate, lines).use { line ->
            fun tell(text: String): Pair<Int, List<String>> { line.write(text); return line.smtpReply() }
            fun must(answer: Pair<Int, List<String>>) {
                if (answer.first !in 200..399) throw wrong("nothing was sent. The server said: ${answer.second.joinToString(" ").take(300)}")
            }
            if (host.port == 465) must(line.smtpReply())
            val offers = tell("EHLO localhost").also(::must).second.map { it.uppercase(Locale.ROOT) }
            val kinds = offers.firstOrNull { it.startsWith("AUTH") }.orEmpty()
            val signedIn = MailLookup.names(host.name, entry.user).any { name ->
                if ("LOGIN" in kinds && "PLAIN" !in kinds) {
                    tell("AUTH LOGIN").first == 334 && tell(name.base64()).first == 334 && tell(entry.secret.base64()).first == 235
                } else tell("AUTH PLAIN " + "\u0000$name\u0000${entry.secret}".base64()).first == 235
            }
            if (!signedIn) throw ConnectorException(Kind.REFUSED, "Error: $service: the server for sending did not accept the login.")
            must(tell("MAIL FROM:<${mail.from}>"))
            for (person in mail.people) if (tell("RCPT TO:<$person>").first !in 200..299) refused += person
            if (refused.size == mail.people.size) throw wrong("nothing was sent. The server refused: ${refused.joinToString(", ").take(500)}")
            must(tell("DATA"))
            // The mail is base64 after its headers, and no header starts with a dot, so nothing needs to be escaped.
            line.write(mail.bytes)
            must(tell("."))
            line.write("QUIT")
        }
        var said = "Sent." + if (refused.isEmpty()) "" else " But the server refused: ${refused.joinToString(", ")}"
        try {
            // Many providers keep a copy by themselves. Only the others need one from here.
            Thread.sleep(pauseMs)
            val sent = folder("sent")
            command("SELECT " + quoted(sent), "open the folder")
            if (find(emptyList(), listOf("HEADER Message-ID" to mail.id)).isEmpty()) append(sent, mail.bytes, "\\Seen", "keep a copy")
        } catch (_: IOException) {
            said += " A copy in the folder for sent mail was not possible."
        }
        return said
    }

    companion object {
        private const val LITERAL = "\u0001"
        private const val WHOLE_MAIL = 20L * 1024 * 1024
        private val SIZE = Regex("""\{(\d+)\}$""")
        private val LIST = Regex("""(?i)LIST \(([^)]*)\) (?:"(?:\\.|[^"])*"|NIL) (.*)""")
        private val IDS = Regex("""\s*\d{1,10}(\s*,\s*\d{1,10}){0,99}\s*""")
        private val UID = Regex("""\bUID (\d+)""")
        private val FLAGS = Regex("""\bFLAGS \(([^)]*)\)""")
        private val BYTES = Regex("""\bRFC822\.SIZE (\d+)""")
        private val IMAP_DAY = DateTimeFormatter.ofPattern("d-MMM-yyyy", Locale.ENGLISH)
        private val SPECIAL = linkedMapOf(
            "sent" to listOf("\\sent", "sent", "sent items", "sent messages", "gesendet"),
            "trash" to listOf("\\trash", "trash", "deleted items", "deleted messages", "bin", "papierkorb"),
            "drafts" to listOf("\\drafts", "drafts", "draft"), "archive" to listOf("\\archive", "archive"),
            "spam" to listOf("\\junk", "spam", "junk", "junk e-mail"),
        )

        internal fun quoted(text: String): String {
            if (text.any { it in "\r\n\u0000" }) throw wrong("a value holds a line break.")
            return "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        }

        /** Folder names travel in a UTF-7 of their own. */
        internal fun encodedFolder(name: String): String = Regex("[^ -~]+").replace(name.replace("&", "&-")) {
            "&" + Base64.getEncoder().withoutPadding().encodeToString(it.value.toByteArray(Charsets.UTF_16BE)).replace('/', ',') + "-"
        }

        internal fun decodedFolder(name: String): String = Regex("&([^-]*)-").replace(name) { part ->
            if (part.groupValues[1].isEmpty()) "&"
            else runCatching { String(Base64.getDecoder().decode(part.groupValues[1].replace(',', '/')), Charsets.UTF_16BE) }.getOrDefault(part.value)
        }
    }
}
