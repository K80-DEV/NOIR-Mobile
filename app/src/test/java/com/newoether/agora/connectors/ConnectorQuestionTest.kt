package com.newoether.agora.connectors

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.model.RunEffectIdentity
import com.newoether.agora.viewmodel.AskUserController
import com.newoether.agora.viewmodel.GenerationContext
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What the assistant may do alone, what it has to ask, and what it cannot do. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ConnectorQuestionTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val asked = CopyOnWriteArrayList<String>()
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            asked += exchange.requestMethod + " " + exchange.requestURI.rawPath
            exchange.sendResponseHeaders(200, 2)
            exchange.responseBody.use { it.write("{}".encodeToByteArray()) }
        }
        start()
    }
    private val scope = CoroutineScope(Dispatchers.Default)
    private var saved: String? = """{"github":{"service":"github","secret":"t"},"homeassistant_2":{"service":"homeassistant","label":"Cabin","address":"http://127.0.0.1:${server.address.port}","secret":"t"}}"""
    private val connectors = Connectors(app, scope, ConnectorHttp({ OkHttpClient() }), store = object : Connectors.Store {
        override fun read() = saved
        override fun write(text: String) { saved = text }
    }, catalogue = ConnectorCatalogue { File("src/main/assets/connectors/$it").readText().replace("https://api.github.com", "http://127.0.0.1:${server.address.port}") })
    private val askUser = AskUserController()
    private var clock = 0L
    private val provider = ConnectorToolProvider(connectors, askUser, { id, arguments -> app.getString(id, *arguments) }, { clock })

    @After fun tearDown() {
        scope.cancel()
        server.stop(0)
    }

    private fun chat(run: String, id: String? = "chat") = GenerationContext(conversationId = id,
        toolEffectIdentity = if (id == null) null else RunEffectIdentity(runId = run, conversationId = id, ownerToken = 1, pass = 1, effectId = "e"))
    private fun test(block: suspend CoroutineScope.() -> Unit) = runBlocking { withTimeout(20_000, block) }

    private suspend fun CoroutineScope.act(arguments: String, run: String = "r", option: Int? = null, tool: String = "github", check: (AskUserController.Request) -> Unit = {}): String {
        val answer = async { provider.executeOneShotResult(tool, arguments, chat(run)).text }
        if (option != null) {
            val question = askUser.requests.first { it.isNotEmpty() }.single()
            check(question)
            askUser.submit(question.id, listOf(question.options[option]))
        }
        return answer.await().also { assertTrue(askUser.requests.value.isEmpty()) }
    }

    @Test fun readingIsFreeAndChangesNeedAYes() = test {
        act("""{"action":"repos/get","args":{"owner":"a","repo":"b"}}""")
        assertEquals("GET /repos/a/b", asked.last())
        val issue = """{"action":"issues/create","args":{"owner":"a","repo":"b","title":"Hi\u202e"}}"""
        assertTrue("did not allow" in act(issue, "r1", option = 2) {
            assertTrue(it.question, "GitHub" in it.question && "issues/create" in it.question && "\\u202e" in it.question && '\u202e' !in it.question)
            assertEquals(3, it.options.size)
        })
        // The same run is not asked twice, a later one is.
        assertTrue("earlier request" in act(issue, "r1"))
        assertEquals(1, asked.size)
        act(issue, "r2", option = 0)
        assertEquals("POST /repos/a/b/issues", asked.last())
        act(issue, "r2", option = 1)
        act(issue, "r3")
        assertEquals(4, asked.size)
        // The 15 minutes are for this action in this chat, and they end.
        act("""{"action":"issues/update","args":{"owner":"a","repo":"b","issue_number":1}}""", "r3", option = 0)
        clock += 15 * 60_000 + 1
        act(issue, "r4", option = 0)
        assertEquals(6, asked.size)
    }

    @Test fun deletingIsAskedEveryTimeAndSecretsAreOff() = test {
        val delete = """{"action":"repos/delete","args":{"owner":"a","repo":"b"}}"""
        act(delete, option = 0) { assertEquals(2, it.options.size) }
        act(delete, option = 0)
        assertEquals(2, asked.size)
        assertTrue("does not allow" in act("""{"action":"request","args":{"method":"PUT","path":"/repos/a/b/collaborators/eve"}}"""))
        assertEquals(2, asked.size)
    }

    @Test fun aFeatureCanBeSwitchedOffWhileAQuestionWaits() = test {
        val issue = """{"action":"issues/create","args":{"owner":"a","repo":"b","title":"x"}}"""
        val area = connectors.catalogue.service("github").op("issues/create")!!.area
        val answer = act(issue, option = 0) {
            connectors.permit("github", ConnectorPermissions(areas = mapOf(area to "off")))
            runBlocking { connectors.entries.first { all -> all.getValue("github").permissions.areas.isNotEmpty() } }
        }
        assertTrue(answer, "was changed" in answer)
        assertTrue("does not allow" in act(issue, "r9"))
        assertTrue(asked.isEmpty())
        connectors.permit("github", ConnectorPermissions(kinds = mapOf("w" to "allow", "s" to "allow", "r" to "nonsense")))
        connectors.entries.first { it.getValue("github").permissions.areas.isEmpty() }
        act(issue)
        assertEquals(1, asked.size)
    }

    @Test fun oneToolForEachConnectionThatIsOn() = test {
        val tools = provider.definitions(chat("r")).associate { it.function.name to it.function.description }
        assertEquals(setOf("github", "homeassistant_2"), tools.keys)
        assertTrue(tools.getValue("homeassistant_2"), "Cabin" in tools.getValue("homeassistant_2") && "Switched off by the user: access and secrets" in tools.getValue("homeassistant_2"))
        assertTrue("issues/create" in act("""{"action":"find","args":{"words":"create issue"}}"""))
        assertTrue("GET" !in act("""{"action":"ha_states"}""", tool = "homeassistant_2") && asked.last() == "GET /api/states")
        assertTrue("not valid JSON" in act("nonsense"))
        assertTrue("has no action" in act("""{"action":"nothing"}"""))
        assertTrue("cannot be asked" in provider.executeOneShotResult("github",
            """{"action":"issues/create","args":{"owner":"a","repo":"b","title":"x"}}""", chat("r", null)).text)
        connectors.setEnabled("github", false)
        connectors.entries.first { !it.getValue("github").enabled }
        assertEquals(1, provider.definitions(chat("r")).size)
        assertTrue("not connected" in act("""{"action":"repos/get","args":{"owner":"a","repo":"b"}}"""))
        assertFalse(provider.handles("gitlab"))
    }

    @Test fun keysOnlyTravelIfTheyMeanTheSameOnTheOtherSide() = test {
        val keys = com.newoether.agora.sync.noir.NoirSecretsSettings(io.mockk.mockk()) { connectors }
        assertEquals("GitHub", keys.title("connect:github"))
        assertEquals("Home Assistant (Cabin)", keys.title("connect:homeassistant_2"))
        for (no in listOf("connect:google", "connect:microsoft_2", "connect:nothing", "connect:../x", "model:nothing", "x")) assertEquals(no, null, keys.title(no))
        fun travels(address: String) = keys.travels("connect:sonarr", """{"address":"$address","secret":"s","user":""}""")
        // On the phone, the server's own address would lead to any app that listens there.
        for (own in listOf("http://127.0.0.1:8989", "http://localhost", "https://LOCALHOST:1/x", "http://[::1]:80", "127.0.0.1:1143, 127.0.0.1:1025", "http://a.localhost", "http://0.0.0.0:1")) assertFalse(own, travels(own))
        for (other in listOf("http://192.168.1.5:8989", "https://localhost.example.org", "", "imap.example.org:993, smtp.example.org:465")) assertTrue(other, travels(other))
        assertFalse(keys.travels("mcp:home", """{"headers":{},"url":"http://127.0.0.1:3000/mcp"}""") || keys.travels("provider:custom", """{"key":"","url":"http://localhost:1/v1"}"""))
        assertTrue(keys.travels("mcp:home", """{"headers":{},"url":"http://192.168.1.5:3000/mcp"}"""))
        keys.write("connect:gitea_2", """{"address":"https://git.example.org","label":"Work","secret":"s","user":""}""", true)
        assertEquals("Gitea and Forgejo (Work)".substringBefore(' '), connectors.title("gitea_2").substringBefore(' '))
        assertEquals("gitea", connectors.entries.value.getValue("gitea_2").service)
    }
}
