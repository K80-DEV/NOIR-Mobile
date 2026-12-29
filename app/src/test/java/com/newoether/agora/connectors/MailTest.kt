package com.newoether.agora.connectors

import java.io.BufferedReader
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.security.KeyStore
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class MailTest {
    /** A mail server that wants encryption and keeps what it gets. [smtp] is for sending, otherwise for reading. */
    private class Server(val smtp: Boolean, val offers: Boolean = true, val mail: String = "") : AutoCloseable {
        val lines = CopyOnWriteArrayList<Pair<Boolean, String>>()
        val mails = CopyOnWriteArrayList<String>()
        private val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
        val address = "127.0.0.1:${server.localPort}"

        init {
            thread(isDaemon = true) { while (true) { val line = try { server.accept() } catch (_: Exception) { break }; thread(isDaemon = true) { runCatching { serve(line) } } } }
        }

        private fun serve(plain: Socket) {
            var socket = plain
            var reader = socket.getInputStream().bufferedReader()
            fun say(text: String) = socket.getOutputStream().run { write((text + "\r\n").encodeToByteArray()); flush() }
            fun secure() {
                socket = (CONTEXT.socketFactory.createSocket(plain, null, plain.port, true) as SSLSocket).apply { useClientMode = false; startHandshake() }
                reader = socket.getInputStream().bufferedReader()
            }
            say(if (smtp) "220 test" else "* OK test")
            while (true) {
                val line = reader.readLine() ?: return
                lines += (socket is SSLSocket) to line
                if (smtp) sending(line, reader, ::say, ::secure) else reading(line, reader, ::say, ::secure)
            }
        }

        private fun sending(line: String, reader: BufferedReader, say: (String) -> Unit, secure: () -> Unit) = when {
            line.startsWith("EHLO") -> say("250-test\r\n250 " + if (offers) "STARTTLS AUTH" else "AUTH PLAIN")
            line == "STARTTLS" -> if (offers) { say("220 go"); secure() } else say("500 no")
            line.startsWith("AUTH") -> say(if (String(Base64.getDecoder().decode(line.substringAfterLast(' '))) == "\u0000anna@example.org\u0000$PASSWORD") "235 ok" else "535 no")
            line.startsWith("RCPT") -> say(if ("nobody@" in line) "550 unknown" else "250 ok")
            line == "DATA" -> { say("354 go"); mails += generateSequence { reader.readLine() }.takeWhile { it != "." }.joinToString("\r\n"); say("250 ok") }
            else -> say("250 ok")
        }

        private fun reading(line: String, reader: BufferedReader, say: (String) -> Unit, secure: () -> Unit) {
            val tag = line.substringBefore(' ')
            val command = line.substringAfter(' ')
            when {
                command == "STARTTLS" -> { say("$tag OK go"); secure(); return }
                command == "CAPABILITY" -> say("* CAPABILITY IMAP4rev1 AUTH=PLAIN MOVE UIDPLUS")
                command.startsWith("AUTHENTICATE") -> { say("+ "); reader.readLine() }
                command.startsWith("LIST") -> say("* LIST (\\HasNoChildren) \"/\" INBOX\r\n* LIST (\\Trash) \"/\" \"Gel&APY-scht\"\r\n* LIST (\\Sent) \"/\" {8}\r\nGesendet")
                command.startsWith("STATUS") -> say("* STATUS INBOX (MESSAGES 7 UNSEEN 2)")
                command.startsWith("UID SEARCH") -> { if (command.endsWith("}")) { say("+ go"); reader.readLine() }; say("* SEARCH 4 7") }
                "RFC822.SIZE)" in command -> say("* 1 FETCH (UID 7 RFC822.SIZE ${mail.length})")
                "BODY.PEEK" in command -> say("* 1 FETCH (UID 7 FLAGS (\\Seen) RFC822.SIZE ${mail.length} BODY[] {${mail.length}}\r\n$mail)")
                command.startsWith("APPEND") -> { say("+ go"); val size = command.substringAfterLast('{').dropLast(1).toInt(); mails += String(CharArray(size).also { reader.read(it) }); reader.readLine() }
            }
            say("$tag OK done")
        }

        override fun close() = server.close()
    }

    private val servers = mutableListOf<Server>()
    private fun server(smtp: Boolean, offers: Boolean = true, mail: String = "") = Server(smtp, offers, mail).also { servers += it }

    @After fun tearDown() = servers.forEach { it.close() }

    private fun box(imap: Server, smtp: Server?, trusted: Boolean = true, password: String = PASSWORD) = MailBox("Mail", ConnectorEntry(service = "email",
        address = listOfNotNull(imap.address, smtp?.address).joinToString(", "), user = "anna@example.org", secret = password,
        certificate = if (trusted) Base64.getEncoder().encodeToString(KEYS.getCertificate("one").encoded) else ""), ZoneId.of("Europe/Berlin"), pauseMs = 0)

    private fun run(box: MailBox, message: String) = runBlocking { box.run(Json.parseToJsonElement(message) as JsonObject) }
    private fun refused(work: () -> Any?): ConnectorException = try { work(); fail("not refused"); error("") } catch (known: ConnectorException) { known }

    @Test fun addressesAndFolders() {
        assertEquals("imap.example.org:993, smtp.example.org:587", MailServers.of(" imap.Example.org ,smtp.example.org:587 ").toString())
        assertEquals("127.0.0.1:1143, 127.0.0.1:1025", MailServers.of("127.0.0.1:1143 127.0.0.1:1025").toString())
        for (bad in listOf("", "a b c", "http://x", "x:0", "x:99999", "a@b", "x/../y", "x\r\ny z")) refused { MailServers.of(bad) }
        for (name in listOf("Büro & Co", "INBOX", "日本/語")) assertEquals(name, MailBox.decodedFolder(MailBox.encodedFolder(name)))
        assertEquals("B&APw-ro &- Co", MailBox.encodedFolder("Büro & Co"))
        refused { MailBox.quoted("a\r\nb") }
    }

    @Test fun peopleAndHeaders() {
        assertEquals(listOf("Müller, Bert" to "b@x.org", "" to "c@x.org", "Anna" to "a@x.org"),
            MailPerson.list("\"Müller, Bert\" <b@x.org>, c@x.org,Anna <a@x.org>", "to").map { it.name to it.address })
        for (bad in listOf("x", "b@x.org\r\nX: y", "a@b@c", "<b@x.org", "b@x.org c@x.org", "b@x.org>, <c@x.org")) refused { MailPerson.list(bad, "to") }
        refused { MailPerson.list("", "to", needed = true) }
        val long = "Grüße ".repeat(30).trim()
        assertTrue(encodedWords(long).split("\r\n ").all { it.length <= 75 })
        assertEquals(long, MailPart("Subject: ${encodedWords(long)}\r\n\r\n".encodeToByteArray()).header("subject"))
        assertEquals("=?x-none?Q?a?=".length, MailPart.decodedWords("=?x-none?Z?a?=").length)
        val mail = MailPart(composedMail(MailPerson("", "a@x.org"), MailPerson.list("Bert Ü <b@x.org>", "to"), emptyList(), "Hi\r\nBcc: evil@x.org",
            "Zeile ü\n.\n", ZonedDateTime.now(), "<1@x.org>", listOf("<0@x.org>")))
        assertEquals("Hi Bcc: evil@x.org", mail.header("subject"))
        assertEquals("", mail.raw("bcc"))
        assertEquals("Bert Ü <b@x.org>", mail.header("to"))
        assertEquals("Zeile ü\n.", mail.read().first)
    }

    @Test fun textAndAttachmentsOfAMail() {
        val (text, files) = MailPart(MAIL.encodeToByteArray()).read()
        assertEquals("Hi du", text.replace('\u00a0', ' '))
        assertEquals(listOf("ü.csv" to "a,b\n"), files.map { it.name to it.part.text })
        // Broken mails are shown as well as possible.
        assertEquals("äö", MailPart("Content-Type: text/plain; charset=nonsense\n\n".encodeToByteArray() + byteArrayOf(0xe4.toByte(), 0xf6.toByte())).read().first)
        assertEquals("", MailPart(ByteArray(0)).read().first)
        MailPart(("Content-Type: multipart/mixed; boundary=a\n\n--a\n").repeat(40).encodeToByteArray()).read()
    }

    @Test fun aMailIsOnlySentOverALineThatTheUserTrusts() {
        val smtp = server(true)
        val imap = server(false)
        refused { run(box(imap, smtp, trusted = false), SEND) }
        assertTrue(smtp.mails.isEmpty())
        val seen = runBlocking { MailLine.certificate(MailServers.of("${imap.address}, ${smtp.address}")) }
        assertNotNull(seen)
        assertFalse(seen!!.trusted)
        assertTrue(KEYS.getCertificate("one").encoded.contentEquals(seen.encoded))
        assertEquals("\"Sent.\"", run(box(imap, smtp), SEND).toString())
        val lines = smtp.lines.map { it.second }
        assertTrue("RCPT TO:<b@example.org>" in lines && "RCPT TO:<copy@example.org>" in lines)
        assertFalse(smtp.mails.single().contains("copy@example.org"))
        for (bad in listOf("nobody@example.org", "no address", "b@example.org\\r\\nX: y", "")) {
            refused { run(box(imap, smtp), """{"do":"send","to":"$bad","subject":"s","text":"t"}""") }
        }
        assertEquals(1, smtp.mails.size)
        assertEquals(ConnectorException.Kind.REFUSED, refused { run(box(imap, smtp, password = "wrong"), SEND) }.kind)
        // Only the request for encryption was ever readable.
        assertEquals(setOf("EHLO localhost", "STARTTLS"), smtp.lines.filter { !it.first }.map { it.second }.toSet())
        assertTrue(imap.lines.filter { !it.first }.all { it.second == "s0 STARTTLS" })
        val open = server(true, offers = false)
        assertTrue("no encryption" in refused { run(box(imap, open), SEND) }.message!!)
        assertTrue(open.lines.none { "AUTH" in it.second })
    }

    @Test fun readingAndMoving() {
        val imap = server(false, mail = MAIL)
        fun act(message: String) = run(box(imap, null), message).toString()
        assertEquals("""[{"name":"INBOX"},{"name":"Gelöscht","is":"trash"},{"name":"Gesendet","is":"sent"}]""", act("""{"do":"folders"}"""))
        assertEquals("""{"folder":"INBOX","mails":7,"unread":2}""", act("""{"do":"status"}"""))
        val found = act("""{"do":"search","subject":"grüße","since":"2026-05-01","unread":true}""")
        assertTrue(found, "\"found\":2" in found && "\"subject\":\"Grüße\"" in found && "\"unread\":false" in found)
        assertTrue(imap.lines.any { "UNSEEN SINCE 1-May-2026" in it.second })
        assertTrue("\"name\":\"ü.csv\"" in act("""{"do":"read","id":7}"""))
        assertEquals("\"a,b\\n\"", act("""{"do":"attachment","id":7,"name":"ü.csv"}"""))
        assertEquals("\"Moved.\"", act("""{"do":"trash","id":"4, 7"}"""))
        assertTrue(imap.lines.any { it.second.endsWith("UID MOVE 4,7 \"Gel&APY-scht\"") })
        for (bad in listOf("1:*", "", "7 FLAGS", "a")) refused { act("""{"do":"delete","id":"$bad"}""") }
        refused { act("""{"do":"read","id":7,"folder":"nowhere"}""") }
        assertTrue("no server for sending" in refused { act(SEND) }.message!!)
    }

    private companion object {
        const val PASSWORD = "pa\"ss"
        const val SEND = """{"do":"send","to":"Bert <b@example.org>","bcc":["copy@example.org"],"subject":"Hi","text":"."}"""
        val MAIL = "From: a@x.org\r\nSubject: =?iso-8859-1?q?Gr=FC=DFe?=\r\nContent-Type: multipart/mixed; boundary=\"b 1\"\r\n\r\n--b 1\r\n" +
            "Content-Type: text/html\r\nContent-Transfer-Encoding: quoted-printable\r\n\r\n<p>Hi&nbsp;<b>d=\r\nu</b></p><script>x</script>\r\n--b 1\r\n" +
            "Content-Type: text/csv\r\nContent-Disposition: attachment; filename*=utf-8''%C3%BC.csv\r\nContent-Transfer-Encoding: base64\r\n\r\nYSxiCg==\r\n--b 1--\r\n"

        /** Made for this run, so nobody trusts it. */
        val KEYS: KeyStore by lazy {
            val file = File(Files.createTempDirectory("mail").toFile(), "keys.p12")
            val made = ProcessBuilder(File(System.getProperty("java.home"), "bin/keytool").path, "-genkeypair", "-alias", "one", "-keyalg", "EC", "-dname", "CN=mail.test",
                "-validity", "30", "-storetype", "PKCS12", "-storepass", "secret", "-keystore", file.path).redirectErrorStream(true).start()
            made.inputStream.readBytes()
            check(made.waitFor() == 0)
            KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, "secret".toCharArray()) } }.also { file.parentFile!!.deleteRecursively() }
        }
        val CONTEXT: SSLContext by lazy {
            val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(KEYS, "secret".toCharArray()) }
            SSLContext.getInstance("TLS").apply { init(keys.keyManagers, null, null) }
        }
    }
}
