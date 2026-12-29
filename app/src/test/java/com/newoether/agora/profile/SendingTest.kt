package com.newoether.agora.profile

import com.newoether.agora.viewmodel.GenerationContext
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The server's test_sending.py checks the same rules. */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [35], application = android.app.Application::class)
class SendingTest {
    @get:Rule val folder = TemporaryFolder()
    private val profiles by lazy { Profiles(File(folder.root, "profile.json")) }
    private val tool by lazy { ProfileToolProvider(profiles) { _, _ -> null } }

    private suspend fun set(arguments: String) = tool.execute("profile", """{"action":"set",$arguments}""", GenerationContext(conversationId = "c"))
    private suspend fun signed(app: String = "", accounts: List<String> = emptyList(), names: List<String> = emptyList(), wanted: String? = null, text: String = "Hi") =
        profiles.signer().sign(text, Outgoing(app, accounts, names), wanted)

    @Test fun theNarrowestRuleWins() = runBlocking {
        set(""""field":"agent.name","value":"Nova"""")
        assertEquals("Hi\n\n${Sending.LINE}\n- Nova", signed(text = "Hi \n"))
        set(""""field":"user.call","value":"Sam, boss"""")
        assertEquals("Hi\n\n${Sending.LINE}\n- Nova for Sam", signed())
        for ((target, sign) in listOf("all" to "none", "E-Mail" to "name", "Me@Example.org" to "line", "Kim Lee" to "Bye\\n[agent], for [NAME]")) {
            assertTrue(set(""""field":"sending","for":"$target","signoff":"$sign"""").startsWith("Saved."))
        }
        assertEquals("Hi", signed("WhatsApp"))
        assertEquals("Hi\n\n- Nova for Sam", signed("email", listOf("you@example.org")))
        assertEquals("Hi\n\n${Sending.LINE}", signed("email", listOf("ME@example.org")))
        assertEquals("Hi\n\nBye\nNova, for Sam", signed("email", listOf("me@example.org"), listOf("kim  lee")))
        assertEquals("Hi", signed("sms", names = listOf("Kim")))
        assertEquals("Hi\n\n${Sending.LINE}", signed("sms", wanted = "Line"))
        assertEquals("Hi\n\nCheers", signed("sms", wanted = "Cheers", text = "Hi\n\nCheers"))
        set(""""field":"person","name":"Kim Lee","nicknames":"Bear"""")
        assertTrue("Bye" in signed("sms", names = listOf("bear")))
    }

    @Test fun forAllNamesTheExceptionsAndUndoBringsThemBack() = runBlocking {
        set(""""field":"sending","for":"me@example.org","signoff":"name","style":"Formal"""")
        set(""""field":"sending","for":"Kim, Lee","style":"Warm"""")
        val said = set(""""field":"sending","for":"all","signoff":"line"""")
        assertTrue("me@example.org: sign-off: - [Agent] for [Name]" in said && "exceptions=true" in said)
        assertFalse("kim" in said)
        assertTrue("1 rules" in set(""""field":"sending","for":"all","signoff":"line","exceptions":true"""))
        assertEquals("Hi\n\n${Sending.LINE}", signed("email", listOf("me@example.org")))
        val rules = Sending.rules(profiles.load()).associateBy { it.key }
        assertEquals("" to "Formal", rules.getValue("send.account:me@example.org").run { sign to style })
        assertEquals("Warm", rules.getValue("send.contact:lee").style)
        profiles.undo()
        assertTrue("- NOIR" in signed("email", listOf("me@example.org")))
        assertTrue("no rule of its own" in set(""""field":"sending","for":"Kim","delete":true"""))
        val read = tool.execute("profile", "{}", GenerationContext(conversationId = "c"))
        assertTrue("sending, lee: style: Warm" in read)
        assertFalse("sending, kim" in read)
        assertTrue(set(""""field":"sending","for":"all"""").startsWith("Error"))
    }

    @Test fun onlyRulesAreStored() = runBlocking {
        val own = "sign.0123456789abcdef"
        assertTrue(profiles.change(mapOf(own to Json.parseToJsonElement("\"Bye\""), "send.all" to Json.parseToJsonElement("""{"sign":"$own","more":1}"""))))
        assertEquals("""{"sign":"$own"}""", profiles.load().getValue("send.all").v.toString())
        assertEquals("Hi\n\nBye", signed())
        for ((key, value) in listOf(
            "send.all" to "\"none\"", "send.all" to """{"sign":"x"}""", "send.app:SMS" to """{"sign":"none"}""", "send.who:x" to """{"sign":"none"}""", own to "\"${"x".repeat(501)}\"",
        )) assertNull(key + value, ProfileKeys.clean(key, Json.parseToJsonElement(value)))
        profiles.change(mapOf(own to JsonNull))
        assertTrue(Sending.LINE in signed())
    }
}
