package com.newoether.agora.group

import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** The app in a group of a real NOIR server, if one was started for this test. */
class GroupLiveTest {
    @Test
    fun `join a group of a server and answer there`() = runBlocking {
        val link = System.getenv("NOIR_GROUP_LINK").orEmpty()
        assumeTrue(link.isNotEmpty())
        val invite = GroupInvite.read(link)!!
        val wrong = GroupLink(invite.a, "00".repeat(32), invite.i, invite.s.fromBase64())
        assertTrue(runCatching { wrong.ask(groupAsk("poll")) }.exceptionOrNull() is java.io.IOException)
        val stranger = GroupLink(invite.a, invite.f, invite.i, ByteArray(32))
        assertTrue(runCatching { stranger.ask(groupAsk("poll")) }.exceptionOrNull() is GroupException)
        val door = GroupLink(invite.a, invite.f, invite.i, invite.s.fromBase64())
        val joined = groupJson.decodeFromJsonElement<Joined>(door.ask(groupAsk("join") { put("name", "Sam"); put("ai", "Nova") }))
        assertEquals("Friends", joined.title)
        val folder = Files.createTempDirectory("live").toFile()
        val saved = SavedSeat("b".repeat(32), joined.group, joined.title, "Sam", "Nova", invite.a, invite.f, joined.member, joined.secret, state = joined.state)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var seen = ""
        val seat = GroupSeat(saved, GroupLink(invite.a, invite.f, joined.member, joined.secret.fromBase64()), GroupFiles(folder, { it }, { it }), object : GroupBrain {
            override suspend fun answer(turn: GroupTurn): String {
                seen = GroupText.history(turn.seat.member, turn.messages).last().second
                return "I am fine, thank you."
            }
        }, scope) { System.nanoTime() / 1_000_000 }
        seat.start()
        withTimeout(20_000) { seat.view.first { it.people.size == 3 } }
        seat.turn(true)
        withTimeout(30_000) { seat.messages.first { all -> all.any { it.kind == "ai" && it.name == "Nova" } } }
        assertTrue(seen, seen.endsWith("| Kim | person]\nHi @Nova, how are you?"))
        withTimeout(30_000) { seat.messages.first { all -> all.any { it.text == "after the restart" } } }
        seat.say("still here")
        withTimeout(20_000) { seat.messages.first { all -> all.any { it.text == "still here" } } }
        seat.leave()
        scope.cancel()
        File(System.getenv("NOIR_GROUP_FOLDER"), "app-ok").writeText("ok")
    }
}
