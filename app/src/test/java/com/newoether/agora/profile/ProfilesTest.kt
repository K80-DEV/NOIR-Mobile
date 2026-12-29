package com.newoether.agora.profile

import android.app.Application
import com.newoether.agora.viewmodel.GenerationContext
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ProfilesTest {
    @get:Rule val temp = TemporaryFolder()
    private var clock = 1_000L
    private var agent = ""
    private fun open(name: String = "a") = Profiles(File(temp.root, name), { agent }, { agent = it }) { clock }
    private fun text(value: String) = JsonPrimitive(value)

    /** The server, with its own clock. It decides like profiles.py. */
    private class Server(var clock: Long = 5_000L) {
        val fields = mutableMapOf<String, ProfileEntry>()
        val got = mutableListOf<Set<String>>()
        fun take(coming: ProfileFields): ProfileFields {
            got += coming.keys
            for ((key, entry) in coming) {
                val taken = entry.copy(t = minOf(entry.t, clock))
                val old = fields[key]
                if (old == null || taken.t != 0L && taken.t > old.t) fields[key] = taken
            }
            return fields.toMap()
        }
    }

    @Test
    fun aChangeIsStoredAndOnlyWhatIsNewIsSent() = runBlocking {
        val server = Server()
        val profiles = open()
        assertTrue(profiles.change(mapOf(ProfileKeys.USER_NAME to text(" Sam \u0000"), ProfileKeys.USER_CALL to text("S"))))
        assertTrue(profiles.waiting("one"))
        profiles.sync("one") { server.take(it) }
        assertFalse(profiles.waiting("one"))
        clock++
        profiles.change(mapOf(ProfileKeys.USER_CALL to text("Sammy")))
        val again = open()
        assertEquals("Sam" to "Sammy", again.load().let { it.text(ProfileKeys.USER_NAME) to it.text(ProfileKeys.USER_CALL) })
        again.sync("one") { server.take(it) }
        assertEquals(setOf(ProfileKeys.USER_CALL), server.got.last())
        assertEquals("Sammy", server.fields.text(ProfileKeys.USER_CALL))
        // Another account has none of it yet.
        assertTrue(again.waiting("two"))
    }

    @Test
    fun aPhoneWhoseClockIsAheadDoesNotUndoNewerChanges() = runBlocking {
        val server = Server()
        clock = 900_000
        val profiles = open()
        profiles.change(mapOf(ProfileKeys.USER_CALL to text("phone")))
        profiles.sync("one") { server.take(it) }
        server.clock += 10
        server.fields[ProfileKeys.USER_CALL] = ProfileEntry(text("web"), server.clock)
        repeat(2) { profiles.sync("one") { server.take(it) } }
        assertEquals("web", profiles.load().text(ProfileKeys.USER_CALL))
        assertEquals("web", server.fields.text(ProfileKeys.USER_CALL))
    }

    @Test
    fun whatIsTypedDuringTheSyncStaysAndGoesNext() = runBlocking {
        val server = Server(clock = 1_000_000)
        val profiles = open()
        profiles.change(mapOf(ProfileKeys.USER_NAME to text("Sa")))
        profiles.sync("one") { sent -> server.take(sent).also { clock++; runBlocking { profiles.change(mapOf(ProfileKeys.USER_NAME to text("Sam"))) } } }
        assertEquals("Sam", profiles.load().text(ProfileKeys.USER_NAME))
        assertTrue(profiles.waiting("one"))
        profiles.sync("one") { server.take(it) }
        assertEquals("Sam", server.fields.text(ProfileKeys.USER_NAME))
    }

    @Test
    fun aFailedSyncLosesNothingAndTheServerGetsBackWhatItLost() = runBlocking {
        val server = Server()
        val profiles = open()
        profiles.change(mapOf(ProfileKeys.USER_NAME to text("Sam")))
        assertTrue(runCatching { profiles.sync("one") { error("no connection") } }.isFailure)
        assertTrue(profiles.waiting("one"))
        profiles.sync("one") { server.take(it) }
        server.fields.clear()
        profiles.sync("one") { server.take(it) }
        assertEquals("Sam", profiles.load().text(ProfileKeys.USER_NAME))
        profiles.sync("one") { server.take(it) }
        assertEquals("Sam", server.fields.text(ProfileKeys.USER_NAME))
    }

    @Test
    fun theNameOfTheAgentFollowsBothWays() = runBlocking {
        agent = "Old"
        val server = Server().apply { fields[ProfileKeys.AGENT_NAME] = ProfileEntry(text("Nova"), 0) }
        val profiles = open()
        assertEquals("Old", profiles.load().text(ProfileKeys.AGENT_NAME))
        profiles.sync("one") { server.take(it) }
        assertEquals("Nova", agent)
        agent = "Basalt"  // on the page for notifications
        profiles.noteAgentName()
        profiles.sync("one") { server.take(it) }
        assertEquals("Basalt", server.fields.text(ProfileKeys.AGENT_NAME))
    }

    @Test
    fun wrongValuesChangeNothing() = runBlocking {
        val profiles = open()
        val person = ProfileKeys.newPerson()
        for (bad in listOf(
            mapOf("user.role" to text("x")), mapOf(ProfileKeys.USER_NAME to text("x".repeat(61))), mapOf(ProfileKeys.USER_NAME to JsonPrimitive(5)),
            mapOf(person to Person(person, "").json()), mapOf("person.../../x" to Person("", "x").json()),
        )) assertFalse(profiles.change(bad + (ProfileKeys.USER_CALL to text("ok"))))
        assertTrue(profiles.load().isEmpty())
        File(temp.root, "broken").writeText("{")
        assertTrue(open("broken").load().isEmpty())
    }

    private val asked = mutableListOf<String>()
    private var refusal: String? = null
    private val ctx = mockk<GenerationContext> { every { conversationId } returns "chat" }

    @Test
    fun theAgentAddsChangesAndUndoes() = runBlocking {
        val profiles = open()
        val tool = ProfileToolProvider(profiles) { change, _ -> asked += change; refusal }
        suspend fun call(arguments: String) = tool.execute("profile", "{$arguments}", ctx).also { clock++ }
        assertTrue("Add Kim (sister)" in call(""""action":"set","field":"person","name":"Kim","who":"sister""""))
        assertTrue("Change Kim (sister, they/them, also called Kimmy)" in call(""""action":"set","field":"person","name":"kim","pronouns":"they/them","nicknames":"Kimmy""""))
        call(""""action":"set","field":"person","name":"Kimmy","notes":"Likes tea"""")
        call(""""action":"set","field":"person","name":"Kim","notes":"Born in May","add":true""")
        assertTrue("person: Kim (sister, they/them, also called Kimmy): Likes tea\nBorn in May" in call(""""action":"read""""))
        assertTrue("undone" in call(""""action":"undo""""))
        assertFalse("May" in call(""""action":"read""""))
        assertTrue("nothing" in call(""""action":"undo""""))
        call(""""action":"set","field":"person","name":"Kim Lee"""")
        call(""""action":"set","field":"person","name":"Bo Lee"""")
        assertTrue("several people fit" in call(""""action":"set","field":"person","name":"Lee","delete":true"""))
        assertTrue("Delete Bo Lee" in call(""""action":"set","field":"person","name":"Bo","delete":true"""))
        for (wrong in listOf(""""action":"set","field":"user.role","value":"x"""", """"action":"set","field":"person"""", """"action":"burn"""", """"action":"set","field":"agent.name","value":" """")) {
            assertTrue(wrong, call(wrong).startsWith("Error"))
        }
        refusal = "The user did not allow this change."
        assertTrue("not saved" in call(""""action":"set","field":"user.hours","value":"evil.example""""))
        assertEquals("user.hours: evil.example", asked.last())
        assertEquals("", profiles.load().text(ProfileKeys.USER_HOURS))
    }

    @Test
    fun theNoteHasWhatEveryChatNeeds() = runBlocking {
        val profiles = open()
        agent = "Nova"
        assertNull(ProfileNote.of(profiles.load(), "hello", tool = true))
        val id = ProfileKeys.newPerson()
        profiles.change(mapOf(
            ProfileKeys.USER_PRONOUNS to text("they/them"), ProfileKeys.USER_STYLE to text("Short and dry"),
            id to Person(id, "Kim Lee", "Bear", "partner", "he/him").json(),
        ))
        val note = { said: String -> checkNotNull(ProfileNote.of(runBlocking { profiles.load() }, said, tool = true)) }
        assertTrue(ProfileNote.RULE in note("hello") && "Pronouns: they/them" in note("hello") && "1 more people and how the user writes" in note("hello"))
        assertFalse("Kim" in note("hello") || "Short and dry" in note("hello"))
        for (said in listOf("Kim is late", "what does BEAR like?", "write to Kim Lee")) assertTrue(said, "Person: Kim Lee (partner, he/him, also called Bear)" in note(said))
        assertFalse("Person:" in note("the bearing broke, bears"))
        assertFalse("The tool profile has" in checkNotNull(ProfileNote.of(profiles.load(), "hello", tool = false)))
        profiles.change(mapOf(ProfileKeys.USER_CALL to text("Sam")))
        assertTrue("Wants to be called: Sam\n" in note("hello"))
        profiles.change(mapOf(ProfileKeys.USER_CALL to text("Sam, Sammy; boss")))
        assertTrue("Wants to be called any of these, pick what fits and vary it: Sam, Sammy; boss" in note("hello"))
        profiles.change(mapOf(id to JsonNull))
        assertFalse("Person:" in note("Kim"))
    }
}
