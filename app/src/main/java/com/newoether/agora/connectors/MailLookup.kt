package com.newoether.agora.connectors

import com.newoether.agora.connectors.ConnectorException.Kind
import java.net.IDN
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** What the catalogue knows about one mail provider. Without [servers], [hint] says what to do instead. */
internal class MailProvider(data: JsonElement) {
    val name = data["name"].text.orEmpty()
    val domains = data["domains"].items.mapNotNull { it.text }.toSet()
    val servers = data["servers"].text
    /** Where the user can make an app password. */
    val link = data["link"].text
    val hint = data["hint"].text.orEmpty()

    companion object {
        fun of(address: String, known: List<MailProvider>): MailProvider? {
            val domain = address.trim().substringAfterLast('@', "").lowercase()
            return known.firstOrNull { domain in it.domains }
        }
    }
}

/** Finds the servers for a mail address, so that the user only enters address and password. */
internal class MailLookup(
    private val http: ConnectorHttp,
    private val answers: suspend (MailHost, Boolean) -> Boolean = MailLine::answers,
) {
    /** From the catalogue, from the domain itself, or by trying the usual names. No password is sent here. */
    suspend fun find(address: String, known: List<MailProvider>): MailServers {
        MailProvider.of(address, known)?.let { provider ->
            return MailServers.of(provider.servers ?: throw ConnectorException(Kind.OTHER, provider.hint))
        }
        val typed = address.trim().substringAfterLast('@', "").trimEnd('.')
        val domain = try { IDN.toASCII(typed).lowercase() } catch (_: IllegalArgumentException) { "" }
        if (!DOMAIN.matches(domain) || domain.length > 240) {
            throw ConnectorException(Kind.OTHER, "Enter your whole e-mail address, or write the servers yourself, such as imap.example.org, smtp.example.org.")
        }
        published(domain)?.let { return it }
        val hosts = listOf("imap." to 993, "mail." to 993, "smtp." to 465, "mail." to 465, "smtp." to 587, "mail." to 587)
            .map { (name, port) -> MailHost(name + domain, port) }
        val good = coroutineScope { hosts.map { async { answers(it, it.port != 993) } }.awaitAll() }
        val found = hosts.filterIndexed { index, _ -> good[index] }
        val reading = found.firstOrNull { it.port == 993 } ?: throw ConnectorException(Kind.OTHER,
            "The mail servers of $domain were not found. Your provider lists them; write the one for reading and the one for sending, such as imap.example.org, smtp.example.org.")
        return MailServers(reading, found.firstOrNull { it.port != 993 })
    }

    /** Only the domain is asked for, never the address. */
    private suspend fun published(domain: String): MailServers? {
        for (url in listOf("https://autoconfig.$domain/mail/config-v1.1.xml", "https://$domain/.well-known/autoconfig/mail/config-v1.1.xml")) {
            val reply = try {
                withTimeoutOrNull(10_000) { url.toHttpUrlOrNull()?.let { http.send(domain, it) } }
            } catch (_: ConnectorException) { null }
            if (reply?.status == 200 && reply.body.size <= 100_000) read(reply.text)?.let { return it }
        }
        return null
    }

    companion object {
        private val DOMAIN = Regex("""(?:[a-z0-9_](?:[a-z0-9_-]*[a-z0-9])?\.)+[a-z][a-z0-9-]*[a-z0-9]""")

        /** Some of these want only the part before the @, at least from some of their users. */
        private val SHORT = setOf("imap.mail.me.com", "imap.free.fr", "smtp.free.fr", "imap.laposte.net", "smtp.laposte.net", "imap.uol.com.br",
            "smtps.uol.com.br", "imap.wp.pl", "smtp.wp.pl", "poczta.o2.pl", "imap.web.de", "smtp.web.de")

        /** The names to sign in with at [host], in this order. */
        fun names(host: String, user: String): List<String> =
            if (host in SHORT && '@' in user) listOf(user, user.substringBefore('@')) else listOf(user)

        /** Reads what a domain says about its servers, or null if none for reading is encrypted. */
        fun read(text: String): MailServers? {
            fun best(name: String, kind: String, sure: Int): String? =
                Regex("<${name}Server\\s+type=\"$kind\"\\s*>(.*?)</${name}Server>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).findAll(text).mapNotNull { block ->
                    fun of(key: String) = Regex("<$key>\\s*([^<\\s]+)\\s*</$key>", RegexOption.IGNORE_CASE).find(block.groupValues[1])?.groupValues?.get(1).orEmpty()
                    val port = of("port").toIntOrNull() ?: return@mapNotNull null
                    // Another port than the usual one is taken for STARTTLS, see MailLine.
                    if (of("socketType").uppercase() == if (port == sure) "SSL" else "STARTTLS") port to of("hostname") else null
                }.minByOrNull { it.first != sure }?.let { (port, host) -> "$host:$port" }
            val reading = best("incoming", "imap", 993) ?: return null
            return try { MailServers.of(listOfNotNull(reading, best("outgoing", "smtp", 465)).joinToString(", ")) } catch (_: ConnectorException) { null }
        }
    }
}
