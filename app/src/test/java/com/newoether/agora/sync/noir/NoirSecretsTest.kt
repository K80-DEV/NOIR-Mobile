package com.newoether.agora.sync.noir

import com.newoether.agora.connectors.Connectors
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NoirSecretsTest {
    private val phone = mutableMapOf<String, String>()
    private val server = mutableMapOf<String, String>()
    private val locked = mutableListOf<String>()
    private val unused = mutableListOf<String>()
    private var refuse = emptySet<String>()
    private var allowed = false
    private var file: String? = null
    private val api = mockk<NoirSyncApi>()
    private var secrets = open()

    init {
        coEvery { api.allowSecrets(any()) } answers {
            if (firstArg<String>() != "right") throw NoirHttpException(403, "your NOIR password is wrong", "password")
            allowed = true
        }
        coEvery { api.stopSecrets() } answers { allowed = false }
        coEvery { api.secrets() } answers {
            if (!allowed) throw NoirHttpException(403, "enter your NOIR password to sync keys", "password")
            NoirSecretsReply("r", server.toMap(), locked.toList())
        }
        coEvery { api.patchSecrets(any()) } answers {
            val changes = firstArg<NoirSecretsPatch>().changes
            server += changes - refuse
            NoirSecretsResult(changes.keys.intersect(refuse).associateWith { "malformed" })
        }
    }

    private fun open() = NoirSecrets(object : NoirSecretsPhone {
        override suspend fun read() = phone.toMap()
        override suspend fun write(name: String, value: String, replace: Boolean) {
            if (!replace) unused += phone.getValue(name)
            phone[name] = value
        }
        override fun title(name: String) = mapOf("connect:github" to "GitHub", "connect:opnsense" to "OPNsense")[name] ?: NoirSecrets.title(name)
    }, object : Connectors.Store {
        override fun read() = file
        override fun write(text: String) { file = text }
    })

    private fun start() = runBlocking { secrets.turnOn(api, ME, "right") }
    private fun sync(keep: NoirKeep? = null) = runBlocking { secrets.sync(api, ME, keep) }

    @Test fun nothingLeavesThePhoneUntilTheUserTurnsItOnWithThePassword() {
        phone["model:openai"] = "sk-phone"
        assertEquals(0, sync())
        coVerify(exactly = 0) { api.secrets() }
        assertThrows(NoirHttpException::class.java) { runBlocking { secrets.turnOn(api, ME, "wrong") } }
        assertFalse(secrets.state.value.on)
        assertEquals(0, sync())
        assertTrue(server.isEmpty())
        start()
        assertEquals(1, sync())
        assertEquals(phone, server)
        assertEquals(0, runBlocking { secrets.sync(api, "someone else") })
    }

    @Test fun changesTravelInBothDirectionsAndTheFileHoldsNoKey() {
        phone["model:openai"] = "sk-phone"
        server["search:brave"] = "brave-key"
        start()
        assertEquals(2, sync())
        assertEquals(phone, server)
        assertEquals(0, sync())
        assertFalse("sk-phone" in file!! || "brave-key" in file!!)
        // What was synced is still known after a restart.
        secrets = open()
        server["model:openai"] = "sk-new"
        assertEquals(1, sync())
        assertEquals("sk-new", phone["model:openai"])
        phone["search:brave"] = "brave-2"
        assertEquals(1, sync())
        assertEquals("brave-2", server["search:brave"])
        assertTrue(unused.isEmpty())
    }

    @Test fun aDeletedKeyStaysOnTheOtherSideAndDoesNotComeBack() {
        phone["model:openai"] = "sk"
        phone["model:groq"] = "gsk"
        start()
        sync()
        phone -= "model:openai"
        server -= "model:groq"
        assertEquals(0, sync())
        assertEquals(setOf("model:groq"), phone.keys)
        assertEquals(setOf("model:openai"), server.keys)
        server["model:openai"] = "sk-newer"
        assertEquals(1, sync())
        assertEquals("sk-newer", phone["model:openai"])
    }

    @Test fun differentKeysWaitForTheUser() {
        phone["model:openai"] = "sk-phone"
        server["model:openai"] = "sk-server"
        start()
        val question = assertThrows(NoirReviewException::class.java) { sync() }
        assertEquals(listOf("OpenAI"), question.items)
        assertFalse("sk-" in question.message.orEmpty())
        assertEquals("sk-phone" to "sk-server", phone["model:openai"] to server["model:openai"])
        assertEquals(1, sync(NoirKeep.NOIR))
        assertEquals("sk-server", phone["model:openai"])
        assertEquals(listOf("sk-phone"), unused)
        assertEquals(0, sync())
    }

    @Test fun aLockedVaultOrARefusalChangesNothing() {
        phone["connect:github"] = "a"
        phone["connect:opnsense"] = "b"
        locked += "connect:github"
        refuse = setOf("connect:opnsense")
        start()
        assertEquals(0, sync())
        assertTrue(server.isEmpty())
        assertEquals(mapOf("OPNsense" to "malformed"), secrets.state.value.refused)
        assertEquals(listOf("GitHub"), secrets.state.value.locked)
        assertEquals(0, sync())
        coVerify(exactly = 1) { api.patchSecrets(any()) }
        phone["connect:opnsense"] = "c"
        refuse = emptySet()
        assertEquals(1, sync())
        assertTrue(secrets.state.value.refused.isEmpty())
    }

    @Test fun aNewSignInAsksForThePasswordAgainAndOffForgetsEverything() {
        phone["model:openai"] = "sk"
        start()
        sync()
        allowed = false
        assertEquals(0, sync())
        assertTrue(secrets.state.value.on && secrets.state.value.needsPassword)
        start()
        assertFalse(secrets.state.value.needsPassword)
        assertEquals(0, sync())
        runBlocking { secrets.turnOff(api) }
        assertFalse(allowed || secrets.state.value.on)
        phone["model:openai"] = "sk-2"
        assertEquals(0, sync())
        assertEquals("sk", server["model:openai"])
    }

    @Test fun nothingSecretIsInTheTextOfTheObjects() {
        val all = listOf(NoirSecretsReply("r", mapOf("model:openai" to "sk-x")), NoirSecretsPatch("r", mapOf("model:openai" to "sk-x")),
            NoirSecretConnection("https://a", secret = "sk-x", user = "sk-x"))
        assertFalse("sk-x" in all.toString())
    }

    private companion object {
        const val ME = "account"
    }
}
