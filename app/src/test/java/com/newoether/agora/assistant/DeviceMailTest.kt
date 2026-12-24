package com.newoether.agora.assistant

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.connectors.ConnectorCatalogue
import com.newoether.agora.connectors.ConnectorHttp
import com.newoether.agora.connectors.Connectors
import com.newoether.agora.viewmodel.AskUserController
import com.newoether.agora.viewmodel.GenerationContext
import com.sun.net.httpserver.HttpServer
import io.mockk.every
import io.mockk.mockk
import java.io.File
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DeviceMailTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val askUser = AskUserController()
    private val scope = CoroutineScope(Dispatchers.Default)
    private val chat = mockk<GenerationContext>(relaxed = true) { every { conversationId } returns "chat" }
    private val posted = CopyOnWriteArrayList<String>()
    private var submission = """{"created":{"s":{"id":"1"}}}"""
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") { exchange ->
            val body = exchange.requestBody.readBytes().decodeToString()
            val answer = when {
                exchange.requestURI.path == "/jmap/session" -> """{"primaryAccounts":{"urn:ietf:params:jmap:mail":"acc"}}"""
                "Identity/get" in body ->
                    """{"methodResponses":[["Identity/get",{"list":[{"id":"i","email":"me@example.org"}]},"a"],["Mailbox/query",{"ids":["d"]},"b"]]}"""
                else -> {
                    posted += body
                    """{"methodResponses":[["Email/set",{"created":{"m":{"id":"1"}}},"a"],["EmailSubmission/set",$submission,"b"]]}"""
                }
            }.encodeToByteArray()
            exchange.responseHeaders.add("Content-Type", "application/json")
            exchange.sendResponseHeaders(200, answer.size.toLong())
            exchange.responseBody.use { it.write(answer) }
        }
        start()
    }

    @After fun tearDown() {
        scope.cancel()
        server.stop(0)
    }

    private fun entry(id: String, more: String = "", service: String = "stalwart") =
        """"$id":{"service":"$service","address":"http://127.0.0.1:${server.address.port}","user":"me@example.org","secret":"t"$more}"""

    private fun messages(vararg entries: String): DeviceMessages {
        val connectors = Connectors(app, scope, ConnectorHttp({ OkHttpClient() }), store = object : Connectors.Store {
            override fun read() = entries.joinToString(",", "{", "}")
            override fun write(text: String) = Unit
        }, catalogue = ConnectorCatalogue { File("src/main/assets/connectors/$it").readText() })
        val component = ComponentName("com.example.mail", "com.example.mail.Main")
        shadowOf(app.packageManager).addActivityIfNotPresent(component)
        shadowOf(app.packageManager).addIntentFilterForActivity(component, IntentFilter(Intent.ACTION_SENDTO).apply {
            addDataScheme("mailto"); addCategory(Intent.CATEGORY_DEFAULT)
        })
        return DeviceMessages(
            app, DeviceContacts(app), { _, _, _ -> AppSender.Result.SENT },
            DeviceQuestion(null, askUser, { false }) { id, arguments -> app.getString(id, *arguments) }, DeviceMail(connectors), opened = {},
        )
    }

    private suspend fun DeviceMessages.mail(from: String = "") = run(
        "device_message", JSONObject().put("to", "tom@example.org").put("text", "Hi Tom\nSee you").put("from", from), chat,
    )

    @Test
    fun aConnectedAccountSendsWithoutAnApp() = runBlocking {
        val result = messages(entry("stalwart")).mail()
        assertTrue(result, result.startsWith("Sent to tom@example.org from"))
        assertTrue(posted.single(), "tom@example.org" in posted.single() && "\"subject\":\"Hi Tom\"" in posted.single())
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun withoutAnAccountTheMailAppOpens() = runBlocking {
        for (entries in listOf(emptyArray(), arrayOf(entry("stalwart", ""","enabled":false""")), arrayOf(entry("stalwart", ""","permissions":{"kinds":{"s":"off"}}""")),
            arrayOf(entry("google", service = "google")))) {
            assertTrue(messages(*entries).mail().startsWith("Sent to"))
            assertNotNull(shadowOf(app).nextStartedActivity)
        }
        assertTrue(posted.isEmpty())
    }

    @Test
    fun severalAccountsHaveToBeNamed() = runBlocking {
        val both = messages(entry("stalwart", ""","label":"Work""""), entry("stalwart_2", ""","label":"Home""""))
        assertTrue(both.mail().startsWith("Error: say in from"))
        assertTrue(posted.isEmpty())
        assertTrue(both.mail("home").contains("Home"))
        assertEquals(1, posted.size)
    }

    @Test
    fun aRefusedMailIsNotCalledSent() = runBlocking {
        submission = """{"notCreated":{"s":{"type":"forbiddenToSend","description":"no"}}}"""
        val result = messages(entry("stalwart")).mail()
        assertTrue(result, result.startsWith("Error"))
    }

    @Test
    fun anAccountThatAsksKeepsAsking() = runBlocking {
        val asks = messages(entry("stalwart", ""","permissions":{"kinds":{"s":"ask"}}"""))
        val answer = async(Dispatchers.Default) { asks.mail() }
        val question = askUser.requests.first { it.isNotEmpty() }.single()
        assertTrue(question.question, "Hi Tom" in question.question)
        askUser.submit(question.id, listOf(question.options[1]))
        assertTrue(answer.await().startsWith("Not done"))
        assertTrue(posted.isEmpty())
    }
}
