package com.newoether.agora.connectors

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.connectors.ConnectorException.Kind
import com.newoether.agora.sync.noir.NoirCertificate
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.time.ZoneId
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ConnectorsTest {
    private class Asked(val method: String, val path: String, val query: String, val authorization: String?, val body: String)

    private val asked = CopyOnWriteArrayList<Asked>()
    private val answers = ConcurrentHashMap<String, (HttpExchange, Asked) -> Pair<Int, String>>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = java.util.concurrent.Executors.newCachedThreadPool()
        createContext("/") { exchange ->
            val request = Asked(exchange.requestMethod, exchange.requestURI.rawPath, URLDecoder.decode(exchange.requestURI.rawQuery.orEmpty(), "UTF-8"),
                exchange.requestHeaders.getFirst("Authorization"), exchange.requestBody.readBytes().decodeToString())
            asked += request
            val (status, body) = answers[request.path]?.invoke(exchange, request) ?: (404 to """{"message":"Not Found"}""")
            val bytes = body.encodeToByteArray()
            exchange.sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
        start()
    }
    private val base = "http://127.0.0.1:${server.address.port}"
    private val scope = CoroutineScope(Dispatchers.Default)
    private val http = ConnectorHttp({ OkHttpClient() }, limit = 100_000)
    private var saved: String? = null
    private var clock = 0L
    private var certificate = NoirCertificate("", byteArrayOf(1), trusted = true)
    private val opened = CopyOnWriteArrayList<String>()

    private fun connectors() = Connectors(
        ApplicationProvider.getApplicationContext(), scope, http,
        ConnectorSignIn(http, { opened += it }, ConnectorSignIn.GoogleHosts("$base/consent", "$base/google/token", "$base/google/revoke"), "$base/ms/TENANT/"),
        object : Connectors.Store {
            override fun read() = saved
            override fun write(text: String) { saved = text }
        },
        certificateOf = { certificate }, now = { clock },
        // The real services, with their fixed addresses leading to this test.
        catalogue = ConnectorCatalogue { name -> HOSTS.fold(File("src/main/assets/connectors/$name").readText()) { text, host -> text.replace(host, base) } },
        zone = { ZoneId.of("Europe/Berlin") },
        mailServers = MailLookup(http) { _, _ -> false },
    )

    private val connectors = connectors()

    @After fun tearDown() {
        scope.cancel()
        server.stop(0)
    }

    private fun on(path: String, status: Int = 200, body: String) { answers[path] = { _, _ -> status to body } }
    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(20_000, block) }
    private suspend fun Connectors.settled(of: String) = status.first { it[of]?.busy != true }[of]
    private suspend fun run(id: String, action: String, vararg args: Pair<String, String>): String {
        val call = ConnectorCall.resolve(connectors.catalogue.service(id.substringBefore('_')), action, JsonObject(args.associate { it.first to JsonPrimitive(it.second) }))
        return connectors.run(id, call, null)
    }

    private suspend fun refusal(id: String, action: String, vararg args: Pair<String, String>): ConnectorException = try {
        fail("not refused: " + run(id, action, *args))
        error("")
    } catch (refused: ConnectorException) { refused }

    private suspend fun connect(connector: String, entry: ConnectorEntry, accepted: NoirCertificate? = null): ConnectorStatus? {
        connectors.connect(connector, entry, accepted)
        return connectors.settled(connector)
    }

    @Test fun aTokenIsSavedOnlyIfItWorksAndIsNeverShown() = test {
        on("/user", 401, """{"message":"Bad credentials"}""")
        val failed = connect("github", ConnectorEntry(secret = "ghp_secret"))
        assertEquals(Kind.REFUSED, failed?.failure)
        assertFalse("ghp_secret" in failed.toString())
        assertNull(saved)
        on("/user", body = """{"login":"kat"}""")
        assertNull(connect("github", ConnectorEntry(secret = " ghp_secret ")))
        assertEquals("Bearer ghp_secret", asked.last().authorization)
        assertEquals("kat", connectors().entries.value["github"]?.account)
        assertFalse("ghp_secret" in connectors.entries.value.toString())

        on("/user/repos", body = """[{"full_name":"kat/noir","private":true,"language":"Python","pushed_at":"2026-12-24T10:00:00Z"}]""")
        val repos = run("github", "github_repos")
        assertTrue(repos, "kat/noir" in repos && "Python" in repos)
        assertEquals(Kind.OTHER, refusal("github", "github_runs", "owner" to "..", "repo" to "x").kind)

        connectors.setEnabled("github", false)
        connectors.entries.first { it["github"]?.enabled == false }
        assertEquals(Kind.REFUSED, refusal("github", "github_repos").kind)
        connectors.disconnect("github")
        connectors.entries.first { it.isEmpty() }
        assertFalse("ghp_secret" in saved.orEmpty())
    }

    @Test fun aRedirectNeverGetsTheToken() = test {
        on("/user", body = """{"login":"kat"}""")
        connect("github", ConnectorEntry(secret = "ghp_secret"))
        answers["/notifications"] = { exchange, _ -> exchange.responseHeaders.add("Location", "$base/elsewhere"); 302 to "" }
        assertEquals(Kind.ADDRESS, refusal("github", "github_notifications").kind)
        assertTrue(asked.none { it.path == "/elsewhere" })
        on("/notifications", body = "[" + " ".repeat(100_001) + "]")
        assertTrue("larger" in refusal("github", "github_notifications").message.orEmpty())
    }

    @Test fun aTokenNeverGoesOverPlainHttpToTheInternet() = test {
        assertEquals(Kind.ADDRESS, connect("homeassistant", ConnectorEntry(address = "http://example.com", secret = "t"))?.failure)
        assertEquals(Kind.ADDRESS, connect("homeassistant", ConnectorEntry(address = "https://a:b@example.com", secret = "t"))?.failure)
        assertNull(saved)
    }

    @Test fun anUnknownCertificateIsAQuestionBeforeAnythingSecretIsSent() = test {
        certificate = NoirCertificate("https://127.0.0.1", byteArrayOf(9), trusted = false)
        val question = connect("opnsense", ConnectorEntry(address = "https://127.0.0.1:${server.address.port}", user = "k", secret = "s"))
        assertEquals(certificate, question?.certificate)
        assertTrue(asked.isEmpty())
        assertNull(saved)
        // Another one than the user accepted asks again.
        val again = connect("opnsense", ConnectorEntry(address = "https://127.0.0.1:${server.address.port}", user = "k", secret = "s"),
            NoirCertificate("https://127.0.0.1", byteArrayOf(8), trusted = false))
        assertEquals(certificate, again?.certificate)
    }

    @Test fun homeNextcloudAndFirewall() = test {
        on("/ha/api/config", body = """{"location_name":"Home","version":"2026.12"}""")
        assertNull(connect("homeassistant", ConnectorEntry(address = "$base/ha", secret = "t")))
        assertEquals("Home", connectors.entries.value["homeassistant"]?.account)
        on("/ha/api/states", body = """[{"entity_id":"light.kitchen","state":"on","attributes":{"friendly_name":"Kitchen"}},{"entity_id":"sensor.x","state":"1"}]""")
        val states = run("homeassistant", "ha_states", "filter" to "kitch")
        assertTrue(states, "light.kitchen" in states && "sensor.x" !in states)
        assertEquals(Kind.OTHER, refusal("homeassistant", "ha_state", "entity_id" to "../config").kind)

        fun folder(vararg files: String) = """<?xml version="1.0"?><d:multistatus xmlns:d="DAV:"><d:response><d:href>/remote.php/dav/files/kat/</d:href>
            <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response>${files.joinToString("")}</d:multistatus>"""
        on("/ocs/v2.php/cloud/user", body = """{"ocs":{"data":{"display-name":"Kat"}}}""")
        assertNull(connect("nextcloud", ConnectorEntry(address = base, user = "kat", secret = "app-pw")))
        assertEquals("Basic " + Base64.getEncoder().encodeToString("kat:app-pw".encodeToByteArray()), asked.last().authorization)
        on("/remote.php/dav/files/kat/", 207, folder("<d:response><d:href>/remote.php/dav/files/kat/My%20list.md</d:href><d:propstat><d:prop>" +
            "<d:getcontentlength>12</d:getcontentlength><d:resourcetype/></d:prop></d:propstat></d:response>"))
        val files = run("nextcloud", "nextcloud_list")
        assertTrue(files, "My%20list.md" in files && "12" in files)
        on("/remote.php/dav/files/kat/My%20list.md", body = "Milk")
        assertEquals("Milk", run("nextcloud", "nextcloud_read", "path" to "/My list.md"))
        assertEquals(Kind.OTHER, refusal("nextcloud", "nextcloud_read", "path" to "../other/file").kind)

        on("/api/core/firmware/status", body = """{"product":{"product_version":"26.7"},"status_msg":"There are 2 updates","all_packages":{"a":{},"b":{}}}""")
        assertNull(connect("opnsense", ConnectorEntry(address = base, user = "key", secret = "secret")))
        on("/api/core/service/search", body = """{"rows":[{"name":"unbound","running":1,"description":"DNS"},{"name":"dhcpd","running":0,"description":"DHCP"}]}""")
        val services = run("opnsense", "opnsense_services")
        assertTrue(services, "unbound" in services && "DHCP" in services)
        assertTrue("2 updates" in run("opnsense", "opnsense_status"))
    }

    @Test fun microsoftShowsACodeAndItsTokenIsReplacedOnce() = test {
        on("/ms/common/devicecode", body = """{"device_code":"d","user_code":"ABCD-1234","interval":1,"verification_uri":"https://evil.example/login"}""")
        on("/ms/common/token", body = """{"error":"authorization_pending"}""")
        on("/v1.0/me", body = """{"userPrincipalName":"kat@example.com"}""")
        connectors.connect("microsoft", ConnectorEntry(user = "client"))
        assertEquals("ABCD-1234", connectors.status.first { it["microsoft"]?.code != null }["microsoft"]?.code)
        // Only a page of Microsoft is opened, whatever the answer says.
        while (opened.isEmpty()) kotlinx.coroutines.delay(20)
        assertEquals(listOf("https://microsoft.com/devicelogin"), opened.toList())
        on("/ms/common/token", body = """{"access_token":"a1","refresh_token":"r1","expires_in":3600}""")
        assertNull(connectors.settled("microsoft"))
        assertEquals("kat@example.com", connectors.entries.value["microsoft"]?.account)

        val id = "A".repeat(150) + "/+="
        on("/v1.0/me/messages", body = """{"value":[{"id":"$id","subject":"Hi","from":{"emailAddress":{"address":"a@example.com"}}}]}""")
        asked.clear()
        assertTrue(id in run("microsoft", "outlook_search", "query" to "hi"))
        assertEquals(1, asked.size)
        assertFalse("orderby" in asked.single().query)
        answers["/v1.0/me/messages/" + "A".repeat(150) + "%2F%2B%3D"] = { _, _ -> 200 to """{"subject":"Hi","body":{"contentType":"html","content":"<style>x</style><p>Hello</p>"}}""" }
        assertTrue("Hello" in run("microsoft", "outlook_read", "id" to id))

        // Both requests need a new token. Microsoft accepts the old one only once.
        clock += 3600_000
        var renewals = 0
        answers["/ms/common/token"] = { _, request ->
            if (request.body.contains("refresh_token=r1") && renewals++ == 0) 200 to """{"access_token":"a2","refresh_token":"r2","expires_in":3600}"""
            else 400 to """{"error":"invalid_grant"}"""
        }
        List(4) { async { run("microsoft", "outlook_search", "query" to "hi") } }.awaitAll()
        assertEquals(1, renewals)
        assertEquals("Bearer a2", asked.last().authorization)
        assertEquals("r2", connectors().entries.value["microsoft"]?.refresh)
        clock += 3600_000
        val ended = refusal("microsoft", "outlook_search", "query" to "hi")
        assertEquals(Kind.REFUSED, ended.kind)
        assertFalse("r2" in ended.message.orEmpty())
    }

    @Test fun googleComesBackToThePhoneAndGivesItsAccessBack() = test {
        on("/google/token", body = """{"access_token":"g1","refresh_token":"gr","expires_in":3600}""")
        on("/gmail/v1/users/me/profile", body = """{"emailAddress":"kat@example.com"}""")
        on("/google/revoke", body = "{}")
        connectors.connect("google", ConnectorEntry(user = "client", secret = "client-secret"))
        while (opened.isEmpty()) kotlinx.coroutines.delay(20)
        val consent = java.net.URI(opened.single())
        val query = consent.rawQuery.split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        assertEquals("S256", query["code_challenge_method"])
        assertTrue(query.getValue("scope").split(' ').all { it.endsWith(".readonly") })
        java.net.URL(query["redirect_uri"] + "?code=c&state=" + java.net.URLEncoder.encode(query["state"], "UTF-8")).openStream().close()
        assertNull(connectors.settled("google"))
        val exchange = asked.first { it.path == "/google/token" }.body
        assertTrue("code_verifier=" in exchange && "client_secret=client-secret" in exchange)

        on("/calendar/v3/calendars/primary/events", body = """{"items":[{"summary":"Tea","start":{"dateTime":"2026-12-24T16:00:00+01:00"},"end":{"dateTime":"2026-12-24T17:00:00+01:00"}}]}""")
        assertTrue("Tea" in run("google", "calendar_today"))
        connectors.disconnect("google")
        connectors.entries.first { it.isEmpty() }
        while (asked.none { it.path == "/google/revoke" }) kotlinx.coroutines.delay(20)
        assertTrue("token=gr" in asked.last().body)
    }

    @Test fun aPersonalMicrosoftAccountSignsInAtItsOwnAddressAndTheNextOneNeedsOnlyAButton() = test {
        on("/ms/consumers/devicecode", body = """{"device_code":"d","user_code":"ABCD","interval":1}""")
        on("/ms/consumers/token", body = """{"access_token":"a1","refresh_token":"r1","expires_in":3600}""")
        on("/v1.0/me", body = """{"userPrincipalName":"anna@outlook.com"}""")
        assertTrue("missing" in connect("outlook", ConnectorEntry(scope = "full"))?.detail.orEmpty())
        assertTrue(asked.isEmpty())
        assertNull(connectors.registration("microsoft"))
        assertNull(connect("outlook", ConnectorEntry(user = "my-app", scope = "full")))
        assertEquals("anna@outlook.com", connectors.entries.value["outlook"]?.account)
        assertTrue(asked.none { "/common/" in it.path || "Teams" in it.body || "Chat." in it.body })

        assertEquals("outlook_2", connectors.freeId("outlook"))
        assertEquals("my-app" to "", connectors.registration("microsoft"))
        assertNull(connect("outlook_2", ConnectorEntry(service = "outlook", scope = "read")))
        assertEquals("my-app", connectors.entries.value["outlook_2"]?.user)
        clock += 3600_000
        asked.clear()
        assertTrue(runCatching { connectors.token("outlook_2") }.isSuccess)
        assertEquals("/ms/consumers/token", asked.single().path)
        // The assistant may send with the first one; the second one is only for reading.
        assertEquals(listOf("outlook"), com.newoether.agora.assistant.DeviceMail(connectors).accounts("").map { it.id })
    }

    @Test fun gmailAsksForMailOnly() = test {
        on("/google/token", body = """{"access_token":"g1","refresh_token":"gr","expires_in":3600}""")
        on("/gmail/v1/users/me/profile", body = """{"emailAddress":"anna@gmail.com"}""")
        connectors.connect("gmail", ConnectorEntry(user = "client", scope = "full"))
        while (opened.isEmpty()) kotlinx.coroutines.delay(20)
        val query = java.net.URI(opened.single()).rawQuery.split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        assertEquals(setOf("gmail.modify", "gmail.settings.basic"), query.getValue("scope").split(' ').map { it.substringAfterLast('/') }.toSet())
        java.net.URL(query["redirect_uri"] + "?code=c&state=" + java.net.URLEncoder.encode(query["state"], "UTF-8")).openStream().close()
        assertNull(connectors.settled("gmail"))
        assertEquals("anna@gmail.com", connectors.entries.value["gmail"]?.account)
        assertNull(connectors.freeId("google").takeIf { it != "google" })
    }

    @Test fun mailServersAreFoundFromTheAddress() = test {
        val known = connectors.catalogue.mail
        assertEquals(known.sumOf { it.domains.size }, known.flatMap { it.domains }.toSet().size)
        known.forEach { assertTrue(it.name, it.servers?.let { text -> MailServers.of(text).smtp != null } ?: it.hint.isNotEmpty()) }
        val tried = CopyOnWriteArrayList<String>()
        // No name of this test can be reached, so only the pretended servers answer.
        val lookup = MailLookup(ConnectorHttp({ OkHttpClient.Builder().dns { throw java.net.UnknownHostException(it) }.build() })) { host, _ ->
            tried += host.toString()
            host.toString() in setOf("mail.example.org:993", "mail.example.org:587")
        }
        assertEquals("imap.gmail.com:993, smtp.gmail.com:465", lookup.find("Anna@GMAIL.com", known).toString())
        for (refused in listOf("a@hotmail.com", "a@proton.me", "a@tuta.com", "anna", "a@", "a@localhost", "a@x.org/..", "a@1.2.3.4", "a@b c.org")) {
            assertTrue(refused, runCatching { lookup.find(refused, known) }.exceptionOrNull() is ConnectorException)
        }
        assertTrue(tried.isEmpty())
        assertEquals("mail.example.org:993, mail.example.org:587", lookup.find("anna@example.org", known).toString())
        assertTrue(runCatching { lookup.find("anna@example.com", known) }.exceptionOrNull() is ConnectorException)

        fun server(way: String, type: String, host: String, port: Int, safe: String) =
            "<${way}Server type=\"$type\"><hostname>$host</hostname><port>$port</port><socketType>$safe</socketType></${way}Server>"
        val text = server("incoming", "pop3", "pop.example.net", 995, "SSL") + server("incoming", "imap", "in.example.net", 143, "STARTTLS") +
            server("incoming", "imap", "in.example.net", 993, "SSL") + server("outgoing", "smtp", "plain.example.net", 25, "plain") +
            server("outgoing", "smtp", "out.example.net", 587, "STARTTLS")
        assertEquals("in.example.net:993, out.example.net:587", MailLookup.read(text).toString())
        assertNull(MailLookup.read("<html>not that</html>"))
        assertEquals(listOf("anna@icloud.com", "anna"), MailLookup.names("imap.mail.me.com", "anna@icloud.com"))
        assertEquals(listOf("anna@example.org"), MailLookup.names("imap.example.org", "anna@example.org"))
        val refused = connect("email", ConnectorEntry(user = "anna@hotmail.com", secret = "s"))
        assertTrue("Personal" in refused?.detail.orEmpty())
        assertNull(saved)
    }

    @Test fun aConnectionFromTheServerKeepsWhatThePhoneDecided() = test {
        on("/ha/api/config", body = """{"location_name":"Home"}""")
        connect("homeassistant", ConnectorEntry(address = "$base/ha", secret = "t"))
        connectors.setEnabled("homeassistant", false)
        connectors.entries.first { it["homeassistant"]?.enabled == false }
        connectors.receive("homeassistant", ConnectorEntry(service = "homeassistant", address = "$base/ha/", secret = "t2"))
        val entry = connectors.entries.value.getValue("homeassistant")
        assertEquals("t2" to false, entry.secret to entry.enabled)
        assertTrue(runCatching { connectors.receive("opnsense", ConnectorEntry(service = "opnsense", address = "ftp://x", secret = "s")) }.isFailure)
        assertNull(connectors.entries.value["opnsense"])
    }

    @Test fun olderConnectionsAreStillThere() = test {
        saved = """{"HOME_ASSISTANT":{"address":"$base/ha","secret":"t","account":"Home","enabled":false},"GITHUB":{"secret":"g","account":"kat"}}"""
        val entries = connectors().entries.value
        assertEquals(setOf("homeassistant", "github"), entries.keys)
        assertEquals("homeassistant" to "t", entries.getValue("homeassistant").let { it.service to it.secret })
        assertFalse(entries.getValue("homeassistant").enabled)
        // Reading as before, and a question before every change.
        assertEquals(listOf("allow", "ask", "ask", "ask", "off"), ActionKind.entries.map { entries.getValue("github").permissions.of(it) })
    }

    @Test fun aSavedKeyNeverGoesToAnotherAddress() = test {
        on("/ha/api/config", body = """{"location_name":"Home"}""")
        connect("homeassistant", ConnectorEntry(address = "$base/ha", secret = "t"))
        asked.clear()
        assertEquals(Kind.ADDRESS, connect("homeassistant", ConnectorEntry(address = "$base/other"))?.failure)
        assertTrue(asked.isEmpty())
        assertNull(connect("homeassistant", ConnectorEntry(address = "$base/ha", label = "Cabin")))
        assertEquals("Home Assistant (Cabin)", connectors.title("homeassistant"))
    }

    @Test fun aConnectionCanBeSavedWithoutACheckAndHaveASibling() = test {
        assertEquals(Kind.OTHER, connect("homeassistant", ConnectorEntry(address = "$base/away", secret = "t"))?.failure)
        connectors.connect("homeassistant", ConnectorEntry(address = "$base/away", secret = "t"), anyway = true)
        assertNull(connectors.settled("homeassistant"))
        assertEquals("homeassistant_2", connectors.freeId("homeassistant"))
        on("/ha/api/config", body = """{"location_name":"Home"}""")
        assertNull(connect("homeassistant_2", ConnectorEntry(service = "homeassistant", address = "$base/ha", secret = "t2")))
        assertEquals("Bearer t2", asked.last().authorization)
        assertEquals("t", connectors().entries.value.getValue("homeassistant").secret)
    }

    @Test fun anAddressFromAnAnswerNeverLeadsIntoTheHomeNetwork() = test {
        for (inside in listOf("http://127.0.0.1:${server.address.port}/x", "http://localhost:${server.address.port}/x", "http://192.168.1.1/", "http://[::1]/", "http://100.100.1.1/", "http://2130706433/")) {
            assertTrue(inside, runCatching { http.send("Test", inside.toHttpUrl(), outside = true) }.isFailure)
        }
        assertTrue(asked.isEmpty())
        assertTrue(listOf("1.1.1.1", "100.128.0.1", "2606:4700::1111").all { ConnectorHttp.isOutside(java.net.InetAddress.getByName(it)) })
        http.send("Test", "$base/x".toHttpUrl())
        assertEquals(1, asked.size)
    }

    private companion object {
        val HOSTS = listOf("https://api.github.com", "https://www.googleapis.com", "https://gmail.googleapis.com", "https://graph.microsoft.com")
    }
}
