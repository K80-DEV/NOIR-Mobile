package com.newoether.agora.helper

import com.newoether.agora.connectors.ActionKind
import com.newoether.agora.connectors.ConnectorCall
import com.newoether.agora.connectors.ConnectorEntry
import com.newoether.agora.connectors.ConnectorPermissions
import com.newoether.agora.connectors.Connectors
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.concurrent.ConcurrentHashMap

/** New mail in the mailboxes that are connected and that the user chose here. Reading does not mark anything as read. */
internal class HelperMail(private val connectors: Connectors, private val now: () -> Long = System::currentTimeMillis) {
    fun boxes(): List<Pair<String, String>> = connectors.entries.value.filterValues { it.enabled && it.service in SERVICES }.keys.map { it to name(it) }.sortedBy { it.second }

    fun name(id: String) = connectors.active(id)?.let { entry ->
        listOfNotNull(connectors.title(id), entry.user.takeIf { "@" in it }, entry.account.takeIf { "@" in it }).distinct().joinToString(" ")
    } ?: id

    private fun entry(id: String, kind: ActionKind): ConnectorEntry? = connectors.active(id)?.takeIf { entry ->
        entry.service in SERVICES && entry.permissions.allowed(kind, if (entry.service in LINES && kind == ActionKind.SEND) "Drafts and sending" else "Mail") != ConnectorPermissions.OFF
    }

    private suspend fun run(id: String, entry: ConnectorEntry, action: String, args: Map<String, JsonElement>, text: String? = null): String =
        connectors.run(id, ConnectorCall.resolve(connectors.service(entry), action, JsonObject(args), text), null)

    /** The newest unread mails in the inbox: their ids, and what the list says about them. */
    suspend fun unread(id: String): Map<String, JsonObject> {
        val entry = entry(id, ActionKind.READ) ?: return emptyMap()
        val since = Instant.ofEpochMilli(now()).minus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS)
        fun words(vararg all: Pair<String, String>) = all.associate { (key, value) -> key to JsonPrimitive(value) }
        val answer = when (entry.service) {
            in GOOGLE -> run(id, entry, "gmail_search", words("query" to "is:unread in:inbox newer_than:2d -category:promotions -category:social", "max" to "$MOST"))
            in MICROSOFT -> run(id, entry, "request", mapOf("method" to JsonPrimitive("GET"), "path" to JsonPrimitive("/me/mailFolders/inbox/messages"), "query" to JsonObject(words(
                "\$filter" to "receivedDateTime ge $since and isRead eq false", "\$orderby" to "receivedDateTime desc", "\$top" to "$MOST", "\$select" to "id,subject,from"))))
            in LINES -> run(id, entry, "search", words("unread" to "true", "since" to LocalDate.ofInstant(since, ZoneOffset.UTC).toString(), "max" to "$MOST"))
            else -> {
                // Without its folder, the search would also look through spam.
                val inbox = inboxes[id] ?: inbox(run(id, entry, "folders", emptyMap()))?.also { inboxes[id] = it } ?: return emptyMap()
                run(id, entry, "mail_search", words("unread" to "true", "folder" to inbox, "after" to since.toString(), "max" to "$MOST"))
            }
        }
        return MailText.whole(answer)?.let(MailText::rows).orEmpty().mapNotNull { row -> (row["id"] as? JsonPrimitive)?.contentOrNull?.let { it to row } }.toMap()
    }

    private val inboxes = ConcurrentHashMap<String, String>()

    private fun inbox(folders: String) = MailText.whole(folders)?.let(MailText::rows).orEmpty()
        .firstOrNull { (it["role"] as? JsonPrimitive)?.contentOrNull == "inbox" }?.let { (it["id"] as? JsonPrimitive)?.contentOrNull }

    /** [row] is what the list said, for a mail that is too long to come back whole. */
    suspend fun read(id: String, mail: String, row: JsonObject): Incoming? {
        val entry = entry(id, ActionKind.READ) ?: return null
        val action = when (entry.service) { in GOOGLE -> "gmail_read"; in MICROSOFT -> "outlook_read"; in LINES -> "read"; else -> "mail_read" }
        val made = MailText.message(run(id, entry, action, mapOf("id" to JsonPrimitive(mail))), row) ?: return null
        val may = made.address.isNotEmpty() && !MACHINE.containsMatchIn(made.address) && entry(id, ActionKind.SEND) != null
        return Incoming(
            SourceKind.MAIL, id, name(id), made.sender, made.sender, made.text, now(), mail, made.subject.ifEmpty { "-" }, made.address,
            answerable = may, stamp = mail, thread = made.thread, answers = made.messageId,
        )
    }

    suspend fun isUnread(source: Incoming): Boolean? = try {
        val newest = unread(source.app).keys
        // With more unread mail than was asked for, a missing one says nothing.
        if (source.ref in newest) true else if (newest.size >= MOST) null else false
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    /** A reply goes to the address that the mail came from, and nowhere else. */
    suspend fun send(source: Incoming, text: String): String? {
        val entry = entry(source.app, ActionKind.SEND) ?: return "Error: this mailbox may not send."
        val subject = if (source.subject.startsWith("Re:", true)) source.subject else "Re: ${source.subject}"
        val args = linkedMapOf<String, JsonElement>("to" to JsonPrimitive(source.address), "subject" to JsonPrimitive(subject))
        val answers = if (source.answers.isEmpty()) emptyMap() else mapOf("in_reply_to" to JsonPrimitive(source.answers))
        val answer = when (entry.service) {
            in MICROSOFT -> run(source.app, entry, "mail_reply", mapOf("id" to JsonPrimitive(source.ref)), text)
            in GOOGLE -> run(source.app, entry, "gmail_send", if (source.thread.isEmpty()) args else args + ("thread_id" to JsonPrimitive(source.thread)) + answers, text)
            in LINES -> run(source.app, entry, "send", args + ("reply_to" to JsonPrimitive(source.ref)), text)
            else -> run(source.app, entry, "mail_send", args + answers, text)
        }
        return if (REFUSED.containsMatchIn(answer)) "Error: the mail was not sent. The server says: ${answer.take(300)}" else null
    }

    private companion object {
        const val MOST = 15
        val GOOGLE = setOf("google", "gmail")
        val MICROSOFT = setOf("microsoft", "outlook")
        /** Read and sent over IMAP and SMTP. */
        val LINES = setOf("email", "proton")
        val SERVICES = GOOGLE + MICROSOFT + LINES + setOf("fastmail", "stalwart")
        val MACHINE = Regex("^(no|do[-_.]?not|donot)[-_.]?reply|^(notifications?|newsletter|mailer-daemon|postmaster|bounces?|alerts?|news)([-+_.@])", RegexOption.IGNORE_CASE)
        val REFUSED = Regex(""""notCreated"\s*:\s*\{\s*"|\[\s*"error"\s*,|^Error""")
    }
}
