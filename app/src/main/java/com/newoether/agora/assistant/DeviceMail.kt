package com.newoether.agora.assistant

import com.newoether.agora.connectors.ActionKind
import com.newoether.agora.connectors.ConnectorCall
import com.newoether.agora.connectors.ConnectorEntry
import com.newoether.agora.connectors.ConnectorException
import com.newoether.agora.connectors.ConnectorPermissions
import com.newoether.agora.connectors.Connectors
import java.util.Locale
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Sends mail through an account that is connected under Connectors, without opening a mail app. */
internal class DeviceMail(private val connectors: Connectors) {
    /** [asks] if the user chose to be asked before this account sends. */
    class Account(val id: String, val name: String, val asks: Boolean)

    fun accounts(from: String): List<Account> {
        val all = connectors.entries.value.filterValues { it.enabled }.mapNotNull { (id, entry) ->
            val area = connectors.service(entry.takeIf { it.service in ACTIONS } ?: return@mapNotNull null).let { service ->
                runCatching { ConnectorCall.resolve(service, ACTIONS.getValue(entry.service), arguments("a@example.org", "-"), "-").area }.getOrNull()
            } ?: return@mapNotNull null
            // Signed in only to read.
            if (entry.scope == "read" && connectors.service(entry).data["oauth"] != null) return@mapNotNull null
            if (entry.permissions.allowed(ActionKind.SEND, area) == ConnectorPermissions.OFF) return@mapNotNull null
            // "Ask" is also what applies while nothing was chosen. Then the assistant's own rule decides.
            val asks = entry.permissions.kinds[ActionKind.SEND.code] == ConnectorPermissions.ASK || entry.permissions.of(area) == ConnectorPermissions.ASK
            Account(id, name(id, entry), asks)
        }
        val wanted = from.trim().lowercase(Locale.ROOT)
        return if (wanted.isEmpty()) all else all.filter { wanted in it.name.lowercase(Locale.ROOT) }
    }

    private fun name(id: String, entry: ConnectorEntry) =
        listOf(connectors.title(id), entry.user.takeIf { "@" in it }, entry.account.takeIf { "@" in it }).filterNotNull().distinct().joinToString(" ")

    /** Null once it was sent, else what went wrong. */
    suspend fun send(account: Account, to: String, subject: String, text: String): String? {
        val entry = connectors.active(account.id) ?: return "Error: this account is not connected any more."
        return try {
            connectors.run(account.id, ConnectorCall.resolve(connectors.service(entry), ACTIONS.getValue(entry.service), arguments(to, subject), text), null)
                .let { answer -> if (REFUSED.containsMatchIn(answer)) "Error: the mail was not sent. The server says: ${answer.take(600)}" else null }
        } catch (failed: ConnectorException) {
            failed.message ?: "Error: the mail was not sent."
        }
    }

    private fun arguments(to: String, subject: String) = JsonObject(mapOf("to" to JsonPrimitive(to), "subject" to JsonPrimitive(subject)))

    private companion object {
        /** JMAP servers answer 200 even if they did not take the mail. */
        val REFUSED = Regex(""""notCreated"\s*:\s*\{\s*"|\[\s*"error"\s*,|^Error""")

        /** How each mail service calls the action that sends. */
        val ACTIONS = mapOf(
            "google" to "gmail_send", "gmail" to "gmail_send", "microsoft" to "mail_send", "outlook" to "mail_send", "fastmail" to "mail_send", "stalwart" to "mail_send",
            "email" to "send", "proton" to "send",
        )
    }
}
