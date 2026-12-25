package com.newoether.agora.group

import java.io.File
import java.net.InetAddress
import java.net.Socket
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The phone as host, over its real port. */
class GroupHomeTest {
    private val folder: File = Files.createTempDirectory("home").toFile()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var add = 0L
    private val now = { System.nanoTime() / 1_000_000 + add }
    private val silent = object : GroupBrain { override suspend fun answer(turn: GroupTurn): String? = "Hello from ${turn.seat.ai}." }
    private val all = mutableListOf<GroupChats>()

    private fun phone(name: String) = GroupChats(File(folder, name), scope, silent, now, { listOf("127.0.0.1") }, {}, { "x$it" }, { it.drop(1) }).also { all += it }

    @After
    fun close() {
        all.forEach { chats -> chats.home.groups.value.keys.forEach(chats.home::delete) }
        scope.cancel()
    }

    private suspend fun <T> soon(what: suspend () -> T?): T = withTimeout(15_000) {
        var got = what()
        while (got == null) { delay(50); got = what() }
        got
    }

    private suspend fun failure(what: suspend () -> Unit): String = try { what(); "" } catch (refused: GroupException) { refused.message.orEmpty() }

    private suspend fun hosted(chats: GroupChats, askJoin: Boolean = false): GroupSeat {
        val id = chats.create("Friends", "Kim", "Mara", internet = false, settings = GroupSettings())
        val seat = chats.find(id)!!
        chats.home.rules(seat.view.value.seat.group, askJoin = askJoin)
        chats.show(id)
        soon { open(chats) }
        return seat
    }

    private fun open(chats: GroupChats) = runCatching { Socket("127.0.0.1", chats.port().port).close() }.isSuccess.takeIf { it }

    @Test
    fun `two phones and their AIs`() = runBlocking {
        val host = phone("host")
        val kim = hosted(host, askJoin = true)
        val group = kim.view.value.seat.group
        kim.say("before Sam came")
        val link = host.invite(group, 1, 24)
        val guest = phone("guest")
        val sam = guest.find(guest.join(GroupInvite.read(link)!!, "Sam", "Nova", GroupSettings()))!!
        guest.show(sam.id)
        assertEquals("waits", sam.view.value.seat.state)
        assertTrue(failure { sam.say("early") }.contains("not let you in"))
        val waiting = kim.view.first { view -> view.people.any { it.state == "waits" } }.people.last()
        host.home.admit(group, waiting.id)
        withTimeout(15_000) { sam.view.first { it.seat.state == "in" && it.people.size == 2 } }
        // The invite was for one person, and names have to differ, also for the eye.
        assertEquals(GroupLink.UNKNOWN, failure { phone("late").join(GroupInvite.read(link)!!, "Lee", "", GroupSettings()) })
        val second = GroupInvite.read(host.invite(group, 3, 1))!!
        assertTrue(failure { phone("late").join(second, "K\u0456m", "", GroupSettings()) }.contains("alike"))
        assertTrue(failure { phone("late").join(second, "Lee", "N0va", GroupSettings()) }.contains("taken"))

        host.turn(kim.id, true)
        guest.turn(sam.id, true)
        sam.say("Hi @Mara")
        val answer = soon { sam.messages.value.find { it.kind == "ai" } }
        assertEquals(Triple("Mara", "Kim", "Hello from Mara."), Triple(answer.name, answer.aiOf, answer.text))
        assertFalse(sam.messages.value.any { "before Sam" in it.text })
        withTimeout(15_000) { kim.view.first { view -> view.people.any { it.name == "Sam" && it.aiState == "on" } } }

        host.home.mute(group, waiting.id, true)
        assertTrue(failure { GroupLinkOf(sam).ask(groupAsk("say") { put("as", "ai"); put("text", "x"); put("nonce", "a".repeat(32)) }) }.contains("muted"))
        // Closed: nobody gets in, and the port is gone.
        host.home.open(group, false)
        soon { if (open(host) == null) true else null }
        withTimeout(20_000) { sam.view.first { it.notice != null } }
        host.home.open(group, true)
        soon { open(host) }
        withTimeout(20_000) { sam.view.first { it.notice == null } }
        host.home.remove(group, waiting.id)
        withTimeout(20_000) { sam.view.first { it.ai == AiState.OFF && it.notice?.kind == GroupNotice.Kind.HOST } }
        // Everything is still there after a restart of the app.
        host.home.open(group, false)
        val again = phone("host")
        assertEquals(kim.messages.value, again.find(kim.id)!!.messages.value)
        assertEquals(listOf("Kim"), again.home.groups.value.getValue(group).members.map { it.name })
        assertEquals(host.port(), again.port())
    }

    @Suppress("FunctionName")
    private fun GroupLinkOf(seat: GroupSeat) = seat.view.value.seat.let { GroupLink(it.addresses, it.fingerprint, it.member, it.secret.fromBase64()) }

    @Test
    fun `a message counts once, and AIs stop after some rounds`() = runBlocking {
        val home = GroupHome(GroupHostFiles(folder, { it }, { it }), now)
        val made = home.create("Friends", "Kim", "Mara", false)
        home.rules(made.group, aiLimit = 2)
        suspend fun say(kind: String, nonce: Char) = home.ask(made.member, groupAsk("say") { put("as", kind); put("text", "x"); put("nonce", "$nonce".repeat(32)) })
            .jsonObject.getValue("seq").jsonPrimitive.long
        assertEquals(2, say("person", 'a'))
        assertEquals(2, say("person", 'a'))
        say("ai", 'b')
        say("ai", 'c')
        assertTrue(failure { say("ai", 'd') }.startsWith("limit:"))
        say("person", 'e')
        say("ai", 'f')
        val news = groupJson.decodeFromJsonElement<GroupNews>(home.ask(made.member, groupAsk("poll") { put("after", 5); put("ai", "on"); put("busy", true) }))
        assertEquals(listOf(6L), news.messages.map { it.seq })
        assertTrue(news.people.single().let { it.busy && it.here && it.aiState == "on" })
        add += 21_000
        // Somebody else asks: Kim gave no sign of life since.
        val other = home.invite(made.group, GroupPort.make(), listOf("127.0.0.1:1"), 1, 1)
        assertEquals("waits", GroupHomeAccess.people(home, made, other).first().aiState)
    }

    @Test
    fun `a stranger learns nothing`() = runBlocking {
        val host = phone("host")
        hosted(host)
        val port = host.port()
        fun raw(text: String): String = runCatching {
            Socket("127.0.0.1", port.port).use { it.soTimeout = 5_000; it.outputStream.write(text.toByteArray()); it.inputStream.readBytes().decodeToString() }
        }.getOrDefault("")
        assertFalse("noir" in raw("GET / HTTP/1.0\r\n\r\n").lowercase())
        val stranger = GroupLink(listOf("127.0.0.1:${port.port}"), port.fingerprint, "ab".repeat(16), ByteArray(32))
        assertEquals(GroupLink.UNKNOWN, failure { stranger.ask(groupAsk("poll")) })
        val (hello, _) = GroupWire.hello("ab".repeat(16), ByteArray(32), System.currentTimeMillis() / 1000)
        assertNull(host.home.welcome(hello, near = true))
        assertNull(host.home.receive(ByteArray(80), near = true))
    }

    @Test
    fun `from the internet only when it is allowed, and nothing counts twice`() = runBlocking {
        val home = GroupHome(GroupHostFiles(folder, { it }, { it }), now)
        val made = home.create("Friends", "Kim", "", false)
        val secret = made.secret.fromBase64()
        val time = System.currentTimeMillis() / 1000
        fun hello(near: Boolean) = GroupWire.hello(made.member, secret, time).let { (body, kept) -> home.welcome(body, near)?.let { GroupWire.answered(secret, kept, it) } }
        assertNull(hello(near = false))
        val (session, keys) = hello(near = true)!!
        fun question(number: Long, ask: String) = session + GroupWire.numberBytes(number) + GroupWire.seal(keys.up, GroupWire.UP, number, session, ask.toByteArray())
        val poll = question(1, """{"op":"poll"}""")
        assertNull(home.receive(poll, near = false))
        assertTrue(home.receive(poll, near = true) != null)
        assertNull(home.receive(poll, near = true))
        assertTrue(runCatching { home.receive(question(2, "{}").also { it[30] = (it[30] + 1).toByte() }, near = true) }.isFailure)
        home.rules(made.group, internet = true)
        assertNull(home.receive(question(3, """{"op":"poll"}"""), near = true))
        assertTrue(hello(near = false) != null)
        val old = GroupWire.hello(made.member, secret, time - 100_000).first
        assertNull(home.welcome(old, near = true))
    }

    @Test
    fun `names and addresses`() {
        assertEquals(GroupNames.look("Kat"), GroupNames.look("\u041aat").replace("\u043a", "k"))
        assertEquals(GroupNames.look("Mara"), GroupNames.look("M\u0430ra"))
        assertEquals(GroupNames.look("Illi"), GroupNames.look("1lli"))
        listOf("NOIR", "", "a\nb|", "Kim\u202e", "x".repeat(33), "M\u0430ra").forEach { assertTrue(it, runCatching { GroupNames.checked(it) }.isFailure) }
        assertEquals("J\u00f6rg O'Neil", GroupNames.checked(" J\u00f6rg  O'Neil"))
        assertEquals("\u041a\u0430\u0442\u044f", GroupNames.checked("\u041a\u0430\u0442\u044f"))
        fun near(ip: String) = GroupPort.isNear(InetAddress.getByName(ip))
        listOf("192.168.1.2", "10.1.1.1", "172.20.0.1", "100.100.1.1", "127.0.0.1", "fd00::1", "fe80::1", "::1", "::ffff:10.0.0.1").forEach { assertTrue(it, near(it)) }
        listOf("8.8.8.8", "100.128.0.1", "172.32.0.1", "2001:db8::1").forEach { assertFalse(it, near(it)) }
        assertEquals("[fd00::1]:7", GroupChats.withPort("fd00::1", 7))
        assertEquals("a.example:7", GroupChats.withPort("a.example", 7))
        assertEquals("a.example:9", GroupChats.withPort("a.example:9", 7))
        assertEquals("[fd00::1]:9", GroupChats.withPort("[fd00::1]:9", 7))
        assertNull(GroupPort.read("GET / HTTP/1.0\r\n\r\n".byteInputStream()))
        assertNull(GroupPort.read("POST /m HTTP/1.0\r\nContent-Length: 200001\r\n\r\n".byteInputStream()))
        assertEquals("ab", GroupPort.read("POST /m HTTP/1.0\r\ncontent-length: 2\r\n\r\nabc".byteInputStream())!!.second.decodeToString())
    }

    @Test
    fun `a server joins a group on the phone`() = runBlocking {
        val shared = System.getenv("NOIR_GROUP_FOLDER").orEmpty()
        assumeTrue(shared.isNotEmpty())
        val host = phone("host")
        val kim = hosted(host)
        File(shared, "applink.tmp").apply { writeText(host.invite(kim.view.value.seat.group, 1, 1)); renameTo(File(shared, "applink")) }
        host.turn(kim.id, true)
        soon { kim.messages.value.find { it.text == "Hello from Echo's server, @Mara" && it.name == "Robin" } }
        soon { File(shared, "server-ok").takeIf(File::exists) }
        Unit
    }
}

private object GroupHomeAccess {
    /** What a new member sees. */
    suspend fun people(home: GroupHome, made: Joined, invite: GroupInvite): List<GroupPerson> {
        home.rules(made.group, askJoin = false)
        val secret = invite.s.fromBase64()
        val (hello, kept) = GroupWire.hello(invite.i, secret, System.currentTimeMillis() / 1000)
        val (session, keys) = GroupWire.answered(secret, kept, home.welcome(hello, near = true)!!)
        val sealed = GroupWire.seal(keys.up, GroupWire.UP, 1, session, groupAsk("join") { put("name", "Lee") }.toString().toByteArray())
        val answer = GroupWire.open(keys.down, GroupWire.DOWN, 1, session, home.receive(session + GroupWire.numberBytes(1) + sealed, near = true)!!)
        val lee = groupJson.decodeFromJsonElement<Joined>(groupJson.parseToJsonElement(answer.decodeToString()).jsonObject.getValue("ok"))
        return groupJson.decodeFromJsonElement<GroupNews>(home.ask(lee.member, groupAsk("poll"))).people
    }
}
