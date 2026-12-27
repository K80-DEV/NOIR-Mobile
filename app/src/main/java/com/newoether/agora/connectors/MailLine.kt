package com.newoether.agora.connectors

import android.annotation.SuppressLint
import com.newoether.agora.connectors.ConnectorException.Kind
import com.newoether.agora.sync.noir.NoirCertificate
import com.newoether.agora.sync.noir.NoirSyncApi
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Base64
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient

internal class MailHost(val name: String, val port: Int) {
    override fun toString() = if (':' in name) "[$name]:$port" else "$name:$port"
}

/** The server for reading and the one for sending. */
internal class MailServers(val imap: MailHost, val smtp: MailHost?) {
    override fun toString() = listOfNotNull(imap, smtp).joinToString(", ")

    companion object {
        private val HOST = Regex("""(?:(?:imaps?|smtps?|ssl|tls)://)?(\[[0-9a-fA-F:.]+\]|[A-Za-z0-9_](?:[A-Za-z0-9._-]*[A-Za-z0-9_])?)(?::(\d{1,5}))?/?""")

        /** `imap.example.org, smtp.example.org:587`. Ports are only needed if they are unusual. */
        fun of(typed: String): MailServers {
            val parts = typed.trim().trim(',', ';').split(Regex("""[,;\s]+"""))
            val hosts = parts.mapIndexed { index, part ->
                val match = HOST.matchEntire(part)
                val port = match?.groups?.get(2)?.value?.toInt() ?: if (index == 0) 993 else 465
                if (match == null || parts.size > 2 || port !in 1..65535 || match.groupValues[1].length > 253) throw ConnectorException(Kind.ADDRESS,
                    "Error: write the server for reading and the one for sending, such as imap.example.org, smtp.example.org.")
                MailHost(match.groupValues[1].trim('[', ']').lowercase(), port)
            }
            return MailServers(hosts[0], hosts.getOrNull(1))
        }
    }
}

/**
 * One encrypted connection to a mail server. Nothing but the request for encryption is ever sent in
 * the open, and a server without it is refused.
 */
internal class MailLine private constructor(private var socket: Socket, private val host: MailHost) : Closeable {
    private var input = BufferedInputStream(socket.getInputStream())
    private var left = LIMIT

    private fun read(): Int {
        if (--left < 0) throw ConnectorException(Kind.OTHER, "Error: the answer of ${host.name} is larger than ${LIMIT / 1048576} MB.")
        return input.read()
    }

    fun line(): String {
        val out = java.io.ByteArrayOutputStream()
        while (true) {
            val c = read()
            if (c < 0) throw IOException("closed")
            if (c == '\n'.code) return out.toString("UTF-8").trimEnd('\r')
            if (out.size() > 1_000_000) throw IOException("line too long")
            out.write(c)
        }
    }

    fun bytes(count: Int): ByteArray {
        if (count > left) throw ConnectorException(Kind.OTHER, "Error: the answer of ${host.name} is larger than ${LIMIT / 1048576} MB.")
        left -= count
        val out = ByteArray(count)
        var at = 0
        while (at < count) {
            val got = input.read(out, at, count - at)
            if (got < 0) throw IOException("closed")
            at += got
        }
        return out
    }

    fun write(bytes: ByteArray) = socket.getOutputStream().run { write(bytes); flush() }
    fun write(text: String) = write((text + "\r\n").encodeToByteArray())

    override fun close() { try { socket.close() } catch (_: IOException) { } }

    private fun encrypt(factory: SSLSocketFactory, pinned: X509Certificate?) {
        val plain = socket
        val secure = factory.createSocket(plain, host.name, host.port, true) as SSLSocket
        socket = secure
        // With a certificate that the user confirmed, exactly that one counts, whatever name it was made for.
        if (pinned == null) secure.sslParameters = secure.sslParameters.apply { endpointIdentificationAlgorithm = "HTTPS" }
        secure.startHandshake()
        if (pinned != null && secure.session.peerCertificates.firstOrNull() != pinned) throw SSLException("another certificate")
        input = BufferedInputStream(secure.inputStream)
    }

    companion object {
        private const val LIMIT = 40 * 1024 * 1024
        private const val WAIT = 30_000
        private const val SHORT_WAIT = 8_000

        /** Does [work] on a line of its own. If the chat stops, the line is closed and nothing waits for it. */
        suspend fun <T> blocking(open: MutableList<Closeable>, work: () -> T): T = coroutineScope {
            val job = CoroutineScope(Dispatchers.IO).async { work() }
            try {
                job.await()
            } catch (cancelled: CancellationException) {
                job.cancel()
                synchronized(open) { open.forEach(Closeable::close) }
                throw cancelled
            }
        }

        private fun start(host: MailHost, sending: Boolean, factory: SSLSocketFactory, pinned: X509Certificate?, open: MutableList<Closeable>, wait: Int = WAIT): MailLine {
            val address = InetAddress.getAllByName(host.name).onEach {
                if (it.isLinkLocalAddress || it.isAnyLocalAddress || it.isMulticastAddress) throw ConnectorException(Kind.ADDRESS, "Error: ${host.name} does not lead to an address that can be used.")
            }.first()
            val socket = Socket().apply { soTimeout = wait }
            synchronized(open) { open += Closeable { socket.close() } }
            try {
                socket.connect(InetSocketAddress(address, host.port), wait)
                val line = MailLine(socket, host)
                if (host.port != 993 && host.port != 465) line.askForEncryption(sending)
                line.encrypt(factory, pinned)
                return line
            } catch (failure: Exception) {
                socket.close()
                throw failure
            }
        }

        /**
         * The usual authorities come first. The certificate that the user confirmed is only for a
         * server that they do not know.
         */
        fun open(service: String, host: MailHost, sending: Boolean, certificate: String, open: MutableList<Closeable>): MailLine = try {
            try {
                start(host, sending, SSLContext.getDefault().socketFactory, null, open)
            } catch (unknown: SSLException) {
                if (certificate.isEmpty()) throw unknown
                val encoded = Base64.getDecoder().decode(certificate)
                val pinned = java.security.cert.CertificateFactory.getInstance("X.509").generateCertificate(encoded.inputStream()) as X509Certificate
                start(host, sending, NoirSyncApi.pinned(OkHttpClient(), host.name, encoded).sslSocketFactory, pinned, open)
            }
        } catch (known: ConnectorException) {
            throw known
        } catch (failure: SSLException) {
            throw ConnectorException(Kind.UNREACHABLE, "Error: $service: the certificate of ${host.name} is not trusted. The user can check it under Settings, Connectors.")
        } catch (failure: Exception) {
            throw ConnectorException(Kind.UNREACHABLE, "Error: $service: no secure connection to $host (${failure.javaClass.simpleName}).")
        }

        /** Whether [host] answers with encryption and a certificate that Android trusts for its name. */
        suspend fun answers(host: MailHost, sending: Boolean): Boolean {
            val lines = mutableListOf<Closeable>()
            return blocking(lines) {
                try { start(host, sending, SSLContext.getDefault().socketFactory, null, lines, SHORT_WAIT).close(); true } catch (_: Exception) { false }
            }
        }

        /** The certificate of the first server that Android does not trust, or null if it trusts all. */
        suspend fun certificate(servers: MailServers): NoirCertificate? {
            val lines = mutableListOf<Closeable>()
            return blocking(lines) {
                try {
                    var unknown: X509Certificate? = null
                    for ((host, sending) in listOfNotNull(servers.imap to false, servers.smtp?.let { it to true })) {
                        try {
                            start(host, sending, SSLContext.getDefault().socketFactory, null, lines).close()
                            continue
                        } catch (_: SSLException) { }
                        val look = Look()
                        val tls = SSLContext.getInstance("TLS").apply { init(null, arrayOf(look), null) }
                        try { start(host, sending, tls.socketFactory, null, lines).close() } catch (failure: IOException) { if (look.seen == null) throw failure }
                        if (unknown != null && unknown != look.seen) throw ConnectorException(Kind.UNREACHABLE,
                            "Error: the two servers use two different certificates that Android does not know. That is not possible here.")
                        unknown = look.seen
                    }
                    unknown?.let { NoirCertificate(servers.toString(), it.encoded, trusted = false) }
                } catch (known: ConnectorException) {
                    throw known
                } catch (failure: Exception) {
                    throw ConnectorException(Kind.UNREACHABLE, "Error: no secure connection to the mail server (${failure.javaClass.simpleName}).")
                } finally {
                    synchronized(lines) { lines.forEach(Closeable::close) }
                }
            }
        }

        /** Only looks at the certificate; the connection always fails. */
        @SuppressLint("CustomX509TrustManager")
        private class Look : X509TrustManager {
            var seen: X509Certificate? = null
            override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                seen = chain.first()
                throw CertificateException("Not confirmed yet")
            }
            override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw CertificateException()
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
    }

    private fun askForEncryption(sending: Boolean) {
        fun refused(): Nothing = throw ConnectorException(Kind.UNREACHABLE, "Error: ${host.name} offers no encryption.")
        if (sending) {
            if (smtpReply().first != 220) refused()
            write("EHLO localhost")
            smtpReply()
            write("STARTTLS")
            if (smtpReply().first != 220) refused()
        } else {
            if (!line().startsWith("* OK")) refused()
            write("s0 STARTTLS")
            while (true) {
                val answer = line()
                if (answer.startsWith("s0 ")) { if (answer.startsWith("s0 OK")) break else refused() }
            }
        }
        // Whatever was sent along before the encryption could come from anyone.
        if (input.available() > 0) refused()
    }

    /** The code and the lines of one answer. */
    fun smtpReply(): Pair<Int, List<String>> {
        val lines = mutableListOf<String>()
        while (true) {
            val line = line()
            lines += line.drop(4)
            if (line.length < 4 || line[3] != '-') return (line.take(3).toIntOrNull() ?: 0) to lines
            if (lines.size > 200) throw IOException("answer too long")
        }
    }
}
