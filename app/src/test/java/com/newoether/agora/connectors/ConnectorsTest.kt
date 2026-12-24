package com.newoether.agora.connectors

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.connectors.ConnectorException.Kind
import com.newoether.agora.sync.noir.NoirCertificate
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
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
        ConnectorSignIn(http, { opened += it }, ConnectorSignIn.GoogleHosts("$base/consent", "$base/google/token", "$base/google/revoke"), "$base/ms/"),
        object : Connectors.Store {
            override fun read() = saved
            override fun write(text: String) { saved = text }
        },
        certificateOf = { certificate }, now = { clock },
        checks = { ConnectorTools(it, http, ConnectorTools.Hosts(base, base, base, base)) { ZoneId.of("Europe/Berlin") } },
    )

    private val connectors = connectors()

    @After fun tearDown() {
        scope.cancel()
        server.stop(0)
    }

    private fun on(path: String, status: Int = 200, body: String) { answers[path] = { _, _ -> status to body } }
    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(20_000, block) }
    private suspend fun Connectors.settled(of: Connector) = status.first { it[of]?.busy != true }[of]
    private suspend fun run(name: String, vararg args: Pair<String, String>) =
        connectors.tools.run(name, JsonObject(args.associate { it.first to JsonPrimitive(it.second) }))

    private suspend fun refusal(name: String, vararg args: Pair<String, String>): ConnectorException = try {
        fail("not refused: " + run(name, *args))
        error("")
    } catch (refused: ConnectorException) { refused }

    private suspend fun connect(connector: Connector, entry: ConnectorEntry, accepted: NoirCertificate? = null): ConnectorStatus? {
        connectors.connect(connector, entry, accepted)
        return connectors.settled(connector)
    }

    @Test fun aTokenIsSavedOnlyIfItWorksAndIsNeverShown() = test {
        on("/user", 401, """{"message":"Bad credentials"}""")
        val failed = connect(Connector.GITHUB, ConnectorEntry(secret = "ghp_secret"))
        assertEquals(Kind.REFUSED, failed?.failure)
        assertFalse("ghp_secret" in failed.toString())
        assertNull(saved)
        on("/user", body = """{"login":"kat"}""")
        assertNull(connect(Connector.GITHUB, ConnectorEntry(secret = " ghp_secret ")))
        assertEquals("Bearer ghp_secret", asked.last().authorization)
        assertEquals("kat", connectors().entries.value[Connector.GITHUB]?.account)
        assertFalse("ghp_secret" in connectors.entries.value.toString())

        on("/user/repos", body = """[{"full_name":"kat/noir","private":true,"language":"Python","pushed_at":"2026-12-24T10:00:00Z"}]""")
        val repos = run("github_repos")
        assertTrue(repos, "kat/noir [private] | Python | pushed 2026-12-24" in repos)
        assertEquals(Kind.OTHER, refusal("github_runs", "owner" to "..", "repo" to "x").kind)

        connectors.setEnabled(Connector.GITHUB, false)
        connectors.entries.first { it[Connector.GITHUB]?.enabled == false }
        assertEquals(Kind.REFUSED, refusal("github_repos").kind)
        connectors.disconnect(Connector.GITHUB)
        connectors.entries.first { it.isEmpty() }
        assertFalse("ghp_secret" in saved.orEmpty())
    }

    @Test fun aRedirectNeverGetsTheToken() = test {
        on("/user", body = """{"login":"kat"}""")
        connect(Connector.GITHUB, ConnectorEntry(secret = "ghp_secret"))
        answers["/notifications"] = { exchange, _ -> exchange.responseHeaders.add("Location", "$base/elsewhere"); 302 to "" }
        assertEquals(Kind.ADDRESS, refusal("github_notifications").kind)
        assertTrue(asked.none { it.path == "/elsewhere" })
        on("/notifications", body = "[" + " ".repeat(100_001) + "]")
        assertTrue("larger" in refusal("github_notifications").message.orEmpty())
    }

    @Test fun aTokenNeverGoesOverPlainHttpToTheInternet() = test {
        assertEquals(Kind.ADDRESS, connect(Connector.HOME_ASSISTANT, ConnectorEntry(address = "http://example.com", secret = "t"))?.failure)
        assertEquals(Kind.ADDRESS, connect(Connector.HOME_ASSISTANT, ConnectorEntry(address = "https://a:b@example.com", secret = "t"))?.failure)
        assertNull(saved)
    }

    @Test fun anUnknownCertificateIsAQuestionBeforeAnythingSecretIsSent() = test {
        certificate = NoirCertificate("https://127.0.0.1", byteArrayOf(9), trusted = false)
        val question = connect(Connector.OPNSENSE, ConnectorEntry(address = "https://127.0.0.1:${server.address.port}", user = "k", secret = "s"))
        assertEquals(certificate, question?.certificate)
        assertTrue(asked.isEmpty())
        assertNull(saved)
        // Another one than the user accepted asks again.
        val again = connect(Connector.OPNSENSE, ConnectorEntry(address = "https://127.0.0.1:${server.address.port}", user = "k", secret = "s"),
            NoirCertificate("https://127.0.0.1", byteArrayOf(8), trusted = false))
        assertEquals(certificate, again?.certificate)
    }

    @Test fun homeNextcloudAndFirewall() = test {
        on("/ha/api/config", body = """{"location_name":"Home","version":"2026.12"}""")
        assertNull(connect(Connector.HOME_ASSISTANT, ConnectorEntry(address = "$base/ha", secret = "t")))
        assertEquals("Home 2026.12", connectors.entries.value[Connector.HOME_ASSISTANT]?.account)
        on("/ha/api/states", body = """[{"entity_id":"light.kitchen","state":"on","attributes":{"friendly_name":"Kitchen"}},{"entity_id":"sensor.x","state":"1"}]""")
        assertEquals("Home Assistant (1 of 2 entities):\n  light.kitchen = on (Kitchen)", run("ha_states", "filter" to "kitch"))
        assertEquals(Kind.OTHER, refusal("ha_state", "entity_id" to "../config").kind)

        fun folder(vararg files: String) = """<?xml version="1.0"?><d:multistatus xmlns:d="DAV:"><d:response><d:href>/remote.php/dav/files/kat/</d:href>
            <d:propstat><d:prop><d:resourcetype><d:collection/></d:resourcetype></d:prop></d:propstat></d:response>${files.joinToString("")}</d:multistatus>"""
        on("/remote.php/dav/files/kat", 207, folder())
        assertNull(connect(Connector.NEXTCLOUD, ConnectorEntry(address = base, user = "kat", secret = "app-pw")))
        assertEquals("Basic " + Base64.getEncoder().encodeToString("kat:app-pw".encodeToByteArray()), asked.last().authorization)
        on("/remote.php/dav/files/kat", 207, folder("<d:response><d:href>/remote.php/dav/files/kat/My%20list.md</d:href><d:propstat><d:prop>" +
            "<d:getcontentlength>12</d:getcontentlength><d:resourcetype/></d:prop></d:propstat></d:response>"))
        assertEquals("Nextcloud / (1 entries):\n  My list.md (12 bytes)", run("nextcloud_list"))
        on("/remote.php/dav/files/kat/My%20list.md", body = "Milk")
        assertEquals("Nextcloud /My list.md (4 bytes)\n---\nMilk", run("nextcloud_read", "path" to "/My list.md"))
        assertEquals(Kind.OTHER, refusal("nextcloud_read", "path" to "../other/file").kind)

        on("/api/core/firmware/status", body = """{"product":{"product_version":"26.7"},"status_msg":"There are 2 updates","all_packages":{"a":{},"b":{}}}""")
        assertNull(connect(Connector.OPNSENSE, ConnectorEntry(address = base, user = "key", secret = "secret")))
        on("/api/core/service/search", body = """{"rows":[{"name":"unbound","running":1,"description":"DNS"},{"name":"dhcpd","running":0,"description":"DHCP"}]}""")
        val services = run("opnsense_services")
        assertTrue(services, "(2, 1 not running)" in services && "unbound: running" in services)
        assertTrue("2 packages" in run("opnsense_status"))
    }

    @Test fun microsoftShowsACodeAndItsTokenIsReplacedOnce() = test {
        on("/ms/devicecode", body = """{"device_code":"d","user_code":"ABCD-1234","interval":1,"verification_uri":"https://evil.example/login"}""")
        on("/ms/token", body = """{"error":"authorization_pending"}""")
        on("/v1.0/me", body = """{"mail":"kat@example.com"}""")
        connectors.connect(Connector.MICROSOFT, ConnectorEntry(user = "client"))
        assertEquals("ABCD-1234", connectors.status.first { it[Connector.MICROSOFT]?.code != null }[Connector.MICROSOFT]?.code)
        // Only a page of Microsoft is opened, whatever the answer says.
        assertEquals(listOf("https://microsoft.com/devicelogin"), opened.toList())
        on("/ms/token", body = """{"access_token":"a1","refresh_token":"r1","expires_in":3600}""")
        assertNull(connectors.settled(Connector.MICROSOFT))
        assertEquals("kat@example.com", connectors.entries.value[Connector.MICROSOFT]?.account)

        val id = "A".repeat(150) + "/+="
        on("/v1.0/me/messages", body = """{"value":[{"id":"$id","subject":"Hi","from":{"emailAddress":{"address":"a@example.com"}}}]}""")
        asked.clear()
        assertTrue("[$id]" in run("outlook_search", "query" to "hi"))
        assertEquals(1, asked.size)
        assertFalse("orderby" in asked.single().query)
        answers["/v1.0/me/messages/" + "A".repeat(150) + "%2F+="] = { _, _ -> 200 to """{"subject":"Hi","body":{"contentType":"html","content":"<style>x</style><p>Hello</p>"}}""" }
        assertTrue(run("outlook_read", "id" to id).endsWith("---\nHello"))

        // Both requests need a new token. Microsoft accepts the old one only once.
        clock += 3600_000
        var renewals = 0
        answers["/ms/token"] = { _, request ->
            if (request.body.contains("refresh_token=r1") && renewals++ == 0) 200 to """{"access_token":"a2","refresh_token":"r2","expires_in":3600}"""
            else 400 to """{"error":"invalid_grant"}"""
        }
        List(4) { async { run("outlook_search", "query" to "hi") } }.awaitAll()
        assertEquals(1, renewals)
        assertEquals("Bearer a2", asked.last().authorization)
        assertEquals("r2", connectors().entries.value[Connector.MICROSOFT]?.refresh)
        clock += 3600_000
        val ended = refusal("outlook_search", "query" to "hi")
        assertEquals(Kind.REFUSED, ended.kind)
        assertFalse("r2" in ended.message.orEmpty())
    }

    @Test fun googleComesBackToThePhoneAndGivesItsAccessBack() = test {
        on("/google/token", body = """{"access_token":"g1","refresh_token":"gr","expires_in":3600}""")
        on("/gmail/v1/users/me/profile", body = """{"emailAddress":"kat@example.com"}""")
        on("/google/revoke", body = "{}")
        connectors.connect(Connector.GOOGLE, ConnectorEntry(user = "client", secret = "client-secret"))
        while (opened.isEmpty()) kotlinx.coroutines.delay(20)
        val consent = java.net.URI(opened.single())
        val query = consent.rawQuery.split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        assertEquals("S256", query["code_challenge_method"])
        assertTrue(query.getValue("scope").split(' ').all { it.endsWith(".readonly") })
        java.net.URL(query["redirect_uri"] + "?code=c&state=" + java.net.URLEncoder.encode(query["state"], "UTF-8")).openStream().close()
        assertNull(connectors.settled(Connector.GOOGLE))
        val exchange = asked.first { it.path == "/google/token" }.body
        assertTrue("code_verifier=" in exchange && "client_secret=client-secret" in exchange)

        on("/calendar/v3/calendars/primary/events", body = """{"items":[{"summary":"Tea","start":{"dateTime":"2026-12-24T16:00:00+01:00"},"end":{"dateTime":"2026-12-24T17:00:00+01:00"}}]}""")
        assertTrue("2026-12-24T16:00 -> 2026-12-24T17:00 | Tea" in run("calendar_today"))
        connectors.disconnect(Connector.GOOGLE)
        connectors.entries.first { it.isEmpty() }
        while (asked.none { it.path == "/google/revoke" }) kotlinx.coroutines.delay(20)
        assertTrue("token=gr" in asked.last().body)
    }

    @Test fun aConnectionFromTheServerKeepsWhatThePhoneDecided() = test {
        on("/ha/api/config", body = """{"location_name":"Home"}""")
        connect(Connector.HOME_ASSISTANT, ConnectorEntry(address = "$base/ha", secret = "t"))
        connectors.setEnabled(Connector.HOME_ASSISTANT, false)
        connectors.entries.first { it[Connector.HOME_ASSISTANT]?.enabled == false }
        connectors.receive(Connector.HOME_ASSISTANT, ConnectorEntry(address = "$base/ha/", secret = "t2"))
        val entry = connectors.entries.value.getValue(Connector.HOME_ASSISTANT)
        assertEquals("t2" to false, entry.secret to entry.enabled)
        assertTrue(runCatching { connectors.receive(Connector.OPNSENSE, ConnectorEntry(address = "ftp://x", secret = "s")) }.isFailure)
        assertNull(connectors.entries.value[Connector.OPNSENSE])
    }

    @Test fun theModelOnlySeesToolsOfConnectionsThatAreOn() = test {
        val provider = ConnectorToolProvider(connectors)
        val chat = io.mockk.mockk<com.newoether.agora.viewmodel.GenerationContext>()
        fun offered() = provider.definitions(chat).map { it.function.name }
        assertTrue(offered().isEmpty())
        on("/user", body = """{"login":"kat"}""")
        connect(Connector.GITHUB, ConnectorEntry(secret = "t"))
        assertEquals(listOf("github_repos", "github_notifications", "github_runs"), offered())
        assertFalse(provider.executeOneShotResult("github_repos", "not json", chat).text.isEmpty())
        assertTrue(provider.executeOneShotResult("ha_states", "{}", chat).isError)
        connectors.setEnabled(Connector.GITHUB, false)
        connectors.entries.first { it[Connector.GITHUB]?.enabled == false }
        assertTrue(offered().isEmpty())
    }
}
