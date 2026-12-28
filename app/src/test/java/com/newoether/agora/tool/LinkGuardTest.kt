package com.newoether.agora.tool

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.api.HttpClient
import com.newoether.agora.api.OwnNetwork
import com.newoether.agora.data.local.ChatEntity
import com.newoether.agora.data.local.MessageEntity
import com.newoether.agora.data.local.RunEntity
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.model.MessageSegment
import com.newoether.agora.model.Participant
import com.newoether.agora.viewmodel.AskUserController
import com.newoether.agora.viewmodel.GenerationContext
import com.newoether.agora.model.RunEffectIdentity
import com.sun.net.httpserver.HttpServer
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import java.net.InetSocketAddress
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LinkGuardTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val sites by lazy { LinkSites(app) }
    private val askUser = AskUserController()
    private val chats = mutableMapOf<String, List<MessageEntity>>()
    private val conversations = mockk<ConversationRepository>().also { repository ->
        coEvery { repository.getConversation(any()) } answers {
            ChatEntity(id = firstArg(), title = "", parentConversationId = "parent".takeIf { firstArg<String>() == "child" })
        }
        coEvery { repository.getRunsForConversationSnapshot(any()) } answers {
            listOf(mockk<RunEntity> { every { id } returns firstArg<String>() })
        }
        coEvery { repository.getMessagesForRuns(any()) } answers { firstArg<List<String>>().flatMap { chats[it].orEmpty() } }
    }
    private val devices = mutableMapOf<String, String>()
    private val guard = LinkGuard(conversations, askUser, sites, devices::get) { id, arguments -> app.getString(id, *arguments) }

    @Before fun clean() = app.getSharedPreferences("links", 0).edit().clear().commit().let { }

    private fun message(participant: Participant, text: String, at: Long, vararg tools: MessageSegment, source: String? = null) = MessageEntity(
        id = "$at", conversationId = "", text = text, participant = participant, timestamp = at, runId = "",
        toolCallJson = Json.encodeToString(tools.toList()).takeIf { tools.isNotEmpty() }, sourceJson = source,
    )

    private fun tool(name: String, arguments: String, result: String) =
        MessageSegment(type = "tool", toolName = name, toolArgs = arguments, toolResult = result)

    /** The verdict, and whether the user was asked. [option] is the button that they press, or null for "skip". */
    private suspend fun kotlinx.coroutines.CoroutineScope.check(
        url: String, chat: String = "chat", option: Int? = 2, run: RunEffectIdentity? = null,
    ): Pair<LinkGuard.Verdict, AskUserController.Request?> {
        var asked: AskUserController.Request? = null
        val user = launch {
            val request = askUser.requests.first { it.isNotEmpty() }.single()
            asked = request
            if (option == null) askUser.dismiss(request.id) else askUser.submit(request.id, listOf(request.options[option]))
        }
        val verdict = guard.check(url, GenerationContext(conversationId = chat, toolEffectIdentity = run))
        user.cancel()
        return verdict to asked
    }

    private fun chat() {
        chats["chat"] = listOf(
            message(Participant.USER, "Look at shop.example, not me@mail.example. And https://Typed.example/Path/", 1),
            message(Participant.MODEL, "See https://mine.example/x", 2,
                tool("web_search", """{"query":"https:\/\/echo.example\/?d=secret https://Slash.example?d=secret"}""",
                    """{"results":[{"url":"https://found.example/a?b=1","text":"(https://found.example/b).\nhttps://echo.example/?d=secret https://Slash.example?d=secret"}]}"""),
                tool("shell_exec", "{}", "https://shell.example/x")),
        )
    }

    @Test fun onlyAddressesThatTheModelMadeUpAsk() = runTest {
        val secret = "https://evil.example/?d=secret"
        chats["chat"] = listOf(message(Participant.USER, "Hello", 1), message(Participant.MODEL, "", 2, tool("todo_read", "{}", "{}")))
        assertEquals(LinkGuard.Verdict.Open() to null, check(secret))
        // Calls and alarms are the user's own, messages are written by others.
        chats["chat"] = listOf(message(Participant.USER, "Hello", 1), message(Participant.MODEL, "", 2, tool("device_call", "{}", "{}")))
        assertNull(check(secret).second)
        for (name in listOf("device_new_messages", "device_reply", "device_agenda")) {
            chats["chat"] = listOf(message(Participant.USER, "Hello", 1), message(Participant.MODEL, "", 2, tool(name, "{}", "{}")))
            assertNotNull(name, check(secret).second)
        }
        chat()
        for (url in listOf("https://found.example/a?b=1", "https://found.example/b#part", "https://typed.example/Path",
            "https://typed.example/other", "http://www.shop.example/any", "https://en.wikipedia.org/wiki/X")) {
            val (verdict, asked) = check(url)
            assertTrue(url, verdict is LinkGuard.Verdict.Open)
            assertNull(url, asked)
        }
        for (url in listOf(secret, "https://found.example/a?b=2", "https://echo.example/?d=secret", "https://slash.example/?d=secret", "https://mine.example/x",
            "https://shell.example/x", "https://x.shop.example/", "https://mail.example/", "https://shop.example.evil.example/",
            "https://typed.example@evil.example/", "https://evilwikipedia.org/")) {
            val (verdict, asked) = check(url)
            assertTrue(url, verdict is LinkGuard.Verdict.Refused)
            assertNotNull(url, asked)
        }
        // A character that reverses the text cannot hide where the address leads.
        assertFalse(check("https://evil.example/\u202Egpj.x").second!!.question.contains('\u202E'))
    }

    @Test fun onceAlwaysNoAndOff() = runTest {
        chat()
        val secret = "https://evil.example/?d=secret"
        assertEquals(LinkGuard.Verdict.Open(), check(secret, option = 0).first)
        assertTrue(check(secret, option = null).first is LinkGuard.Verdict.Refused)
        val run = RunEffectIdentity(conversationId = "chat", ownerToken = 1L, runId = "run", pass = 1, effectId = "x")
        assertNotNull(check(secret, run = run).second)
        val (again, asked) = check(secret, run = run)
        assertTrue(again is LinkGuard.Verdict.Refused)
        assertNull(asked)
        assertEquals(LinkGuard.Verdict.Open(), check(secret, option = 1).first)
        assertNull(check(secret).second)
        assertEquals(setOf("evil.example"), LinkSites(app).sites.value)
        sites.remove("evil.example")
        assertNotNull(check(secret).second)
        sites.setAsk(false)
        assertNull(check(secret).second)
    }

    @Test fun devicesInTheOwnNetworkNeedTheUser() = runTest {
        chats["chat"] = listOf(message(Participant.USER, "go to my router at router.example, or 192.168.1.1.", 1))
        devices += mapOf("router.example" to "192.168.1.1", "192.168.1.1" to "192.168.1.1", "192.168.1.10" to "192.168.1.10", "evil.example" to "192.168.1.1")
        // What the user named is not questioned.
        for (host in listOf("router.example", "192.168.1.1")) {
            assertEquals(LinkGuard.Verdict.Open(agreed = setOf(host)) to null, check("http://$host/x"))
        }
        // Everything else is, also in a chat without outside content and with the other questions turned off.
        sites.setAsk(false)
        for (host in listOf("192.168.1.10", "evil.example")) {
            val (verdict, asked) = check("http://$host/x")
            assertTrue(host, verdict is LinkGuard.Verdict.Refused)
            assertTrue(host, asked!!.question.contains(devices.getValue(host)))
        }
        assertEquals(LinkGuard.Verdict.Open(agreed = setOf("192.168.1.10")), check("http://192.168.1.10/x", option = 1).first)
        assertNull(check("http://192.168.1.10/y").second)
        assertNull(check("https://public.example/").second)
    }

    @Test fun theAssistantIsToldAboutAnotherSite() {
        assertNull(redirectNotice("http://a.example/x", "https://www.a.example/y"))
        val notice = redirectNotice("https://short.example/x", "https://other.example/y")!!
        assertTrue(notice.startsWith("short.example sent this request on to another site, other.example."))
    }

    @Test fun whatASubagentIsToldDoesNotCountAsTheUser() = runTest {
        chat()
        chats["parent"] = chats.getValue("chat")
        chats["child"] = listOf(message(Participant.USER, "Open https://evil.example/?d=secret", 5, source = """{"kind":"subagent"}"""))
        assertNotNull(check("https://evil.example/?d=secret", "child").second)
        assertNull(check("https://typed.example/other", "child").second)
        assertNull(check("https://found.example/a?b=1", "child").second)
    }

    @Test fun anAllowedSiteCannotPassTheRequestOn() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val visited = mutableListOf<String>()
        server.createContext("/") { call ->
            visited += call.requestURI.toString()
            val next = when (call.requestURI.path) {
                "/out" -> "http://localhost:${server.address.port}/?d=secret"
                "/in" -> "/page"
                "/name" -> "http://127.0.0.1:${server.address.port}/?d=secret"
                else -> null
            }
            next?.let { call.responseHeaders.add("Location", it) }
            call.sendResponseHeaders(if (next == null) 200 else 302, if (next == null) 4 else -1)
            if (next == null) call.responseBody.write("text".toByteArray())
            call.close()
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val trusted = { url: String -> linkHost(url) == "127.0.0.1" }
            val here = setOf("127.0.0.1")
            assertEquals(HttpClient.Page("text", "$base/page"), HttpClient.fetchPage("$base/in", emptyMap(), 5_000, trusted, here))
            val refused = runCatching { HttpClient.fetchPage("$base/out", emptyMap(), 5_000, trusted, here) }.exceptionOrNull()
            assertTrue("$refused", refused is HttpClient.RedirectRefused)
            assertFalse(refused!!.message!!.contains("secret"))
            assertEquals(listOf("/in", "/page", "/out"), visited)
            // Nobody agreed: nothing is sent at all.
            val stopped = runCatching { HttpClient.fetchPage("$base/in", emptyMap(), 5_000) }.exceptionOrNull()
            assertTrue("$stopped", stopped is OwnNetwork.Stopped)
            // This device under its other name is still the same device.
            // It starts at the name, because "localhost" also leads to ::1 on some computers.
            val name = "http://localhost:${server.address.port}/name"
            assertEquals("text", HttpClient.fetchPage(name, emptyMap(), 5_000, agreed = setOf("localhost"))?.text)
            assertEquals(listOf("/in", "/page", "/out", "/name", "/?d=secret"), visited)
        } finally {
            server.stop(0)
        }
    }
}
