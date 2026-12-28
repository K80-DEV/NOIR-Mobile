package com.newoether.agora.viewmodel

import com.newoether.agora.api.EngineFields
import com.newoether.agora.api.HttpClient
import com.newoether.agora.api.ProviderConfig
import com.newoether.agora.api.openai.CustomOpenAiProvider
import com.newoether.agora.data.ServerCheck
import com.newoether.agora.data.ServerEngine
import com.newoether.agora.data.ServerPick
import com.newoether.agora.data.ServerPlan
import com.newoether.agora.data.ServerTuning
import com.newoether.agora.data.ServerTuningStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ServerCheckerTest {
    /** All kinds of servers that [PretendServer] can be: what each one does, and what the test must find out about it. */
    private fun check(kind: PretendServer.Kind, tells: Boolean = true): ServerCheck = PretendServer(kind, tells).use { test(it.url, "pretend") }

    private fun test(url: String, model: String, engine: ServerEngine? = null) = runBlocking {
        val steps = mutableListOf<ServerChecker.Step>()
        HttpClient.withStreamScope(scope = null) {
            ServerChecker(CustomOpenAiProvider("Mine", url), ProviderConfig(apiKey = "", modelId = model, baseUrl = url), engine = engine).check { steps += it }
        }.also { assertEquals(ServerChecker.Step.WAKE, steps.first()); assertEquals(ServerChecker.Step.TOGETHER, steps.last()) }
    }

    @Test fun oneModelAcrossTwoCards() = with(check(PretendServer.Kind.SPLIT)) {
        assertTrue(keeps && keepsAfterOther)
        assertFalse(together || keepsWithThinking || keepsWithoutTools || keepsSometimes)
        assertTrue("$tokens tokens, $readsPerSecond per second", tokens > 1000 && readsPerSecond > 1000)
        assertNotNull(writesPerSecond)
        with(ServerPlan(true, this)) {
            assertTrue(readsAhead(false) && oneAtATime && keepsMedia && steady)
            assertFalse(shortens(true) || sendThinking)
        }
    }

    @Test fun theClockTellsItIfTheServerDoesNot() = with(check(PretendServer.Kind.SPLIT, tells = false)) { assertTrue(keeps && keepsAfterOther) }

    @Test fun oneSlotOnEachCard() {
        with(check(PretendServer.Kind.SLOTS)) {
            assertTrue(keepsSometimes && together)
            assertFalse(keeps || ServerPlan(true, this).readsAhead(true))
        }
        with(check(PretendServer.Kind.BEST)) { assertTrue(keeps && keepsAfterOther && together); assertFalse(ServerPlan(true, this).oneAtATime) }
    }

    @Test fun aServerThatCannotGoBackGetsTheThinkingAgain() = with(check(PretendServer.Kind.WHOLE)) {
        assertFalse(keeps)
        assertTrue(keepsWithThinking && ServerPlan(true, this).sendThinking && ServerPlan(true, this).readsAhead(false))
    }

    @Test fun toolsAndOtherQuestionsAndNoCache() {
        with(check(PretendServer.Kind.TOOLS)) { assertTrue(keepsWithoutTools); assertFalse(keeps || keepsWithThinking) }
        with(check(PretendServer.Kind.SMALL)) { assertTrue(keeps); assertFalse(keepsAfterOther) }
        with(check(PretendServer.Kind.NONE)) {
            assertFalse(keeps || keepsWithThinking || keepsWithoutTools || keepsSometimes || keepsAfterOther)
            assertTrue("shorter requests are all that helps", ServerPlan(true, this).shortens(false))
        }
    }

    @Test fun onlyOwnServersByThemselves() {
        fun on(address: String?, tuning: ServerTuning? = null) = ServerTuningStore.planOf(tuning, address).on
        listOf("http://192.168.1.10:8080/v1", "http://strata.lan:8080/v1", "http://100.101.1.1/v1", "http://box/v1").forEach { assertTrue(it, on(it)) }
        listOf("https://llm.chutes.ai/v1", "https://models.example.com/v1", null).forEach { assertFalse("$it", on(it)) }
        assertTrue(on("https://models.example.com/v1", ServerTuning(auto = true)))
        assertFalse(on("http://192.168.1.10/v1", ServerTuning(auto = false)))
        with(ServerPlan(false, ServerCheck(1, "m", 1, 1, 1, keeps = true))) { assertFalse(steady || oneAtATime || readsAhead(true) || keepsMedia || shortens(false)) }
        with(ServerPlan(true)) { assertTrue(readsAhead(true) && shortens(true) && oneAtATime); assertFalse(readsAhead(false) || shortens(false)) }
        assertNull(ServerPlan(true).check)
    }

    @Test fun theEngineIsRecognised() {
        assertEquals(ServerEngine.STRATA, engineOf("""{"build_info":"Strata 0.2","default_generation_settings":{}}"""))
        assertEquals(ServerEngine.STRATA, engineOf("""{"object":"list","data":[{"id":"m","owned_by":"strata"}]}"""))
        assertEquals(ServerEngine.LLAMA, engineOf("""{"build_info":"b1-abc","default_generation_settings":{"n_ctx":1}}"""))
        assertEquals(ServerEngine.LLAMA, engineOf("""{"data":[{"id":"m","owned_by":"llamacpp"}]}"""))
        listOf("", "[]", "<html>", "{}", """{"data":[{"id":"m","owned_by":"vllm"},1]}""", """{"data":{}}""").forEach { assertNull(it, engineOf(it)) }
        PretendServer(PretendServer.Kind.WHOLE, props = """{"build_info":"Strata 0.2"}""").use { server ->
            assertEquals(ServerEngine.STRATA, findEngine(server.url, "key"))
            val found = test(server.url, "pretend", ServerEngine.STRATA)
            assertTrue(found.keepsWithThinking && found.engine == ServerEngine.STRATA)
            val thinking = server.asked.filter { "reasoning_content" in it.toString() }
            assertTrue(thinking.isNotEmpty() && thinking.all { it["chat_template_kwargs"].toString().contains("\"preserve_thinking\":true") })
        }
        PretendServer(PretendServer.Kind.NONE).use { assertNull(findEngine(it.url, "")) }
    }

    private fun plan(engine: ServerEngine, address: String = "https://models.example.com/v1", check: ServerCheck? = null, picks: Set<ServerPick> = emptySet()) =
        ServerTuningStore.planOf(ServerTuning(engine = engine, check = check, picks = picks), address)

    @Test fun theChosenEngineDecides() {
        val home = "http://192.168.1.10:8080/v1"
        for (address in listOf(home, "https://models.example.com/v1")) {
            with(plan(ServerEngine.STRATA, address)) {
                assertTrue(steady && oneAtATime && readsAhead(false))
                assertNull(fields())
                assertEquals(EngineFields(forget = true), copy(aside = true).fields())
            }
            with(plan(ServerEngine.LLAMA, address)) {
                assertTrue(steady && oneAtATime && readsAhead(false))
                assertEquals(EngineFields(cachePrompt = true), copy(aside = true).fields())
            }
            for (engine in listOf(ServerEngine.API, ServerEngine.OFF)) with(plan(engine, address)) {
                assertFalse("the address does not matter", steady || oneAtATime || readsAhead(true) || sendThinking)
                assertNull(copy(aside = true).fields())
            }
        }
        val bad = ServerCheck(1, "m", 1, 1, 1, keeps = false)
        assertFalse("the test knows better", plan(ServerEngine.STRATA, check = bad).readsAhead(true))
        assertEquals(EngineFields(keepThinking = true), plan(ServerEngine.STRATA, check = bad.copy(keepsWithThinking = true)).fields())
        // Automatic: as before, and with what the test found out about the engine.
        with(plan(ServerEngine.AUTO, home)) { assertTrue(on && !readsAhead(false)); assertNull(copy(aside = true).fields()) }
        assertEquals(EngineFields(forget = true), plan(ServerEngine.AUTO, home, bad.copy(keeps = true, engine = ServerEngine.STRATA)).copy(aside = true).fields())
        assertNull(plan(ServerEngine.AUTO, check = bad.copy(engine = ServerEngine.STRATA)).copy(aside = true).fields())
        assertEquals(ServerEngine.OFF, ServerTuning(auto = false).choice)
        assertEquals(ServerEngine.AUTO, ServerTuning(auto = true).choice)
    }

    @Test fun ownChoice() {
        with(plan(ServerEngine.OWN)) { assertFalse(steady || sendThinking || oneAtATime || readsAhead(true)); assertNull(copy(aside = true).fields()) }
        with(plan(ServerEngine.OWN, picks = setOf(ServerPick.AHEAD, ServerPick.SIDE))) {
            assertTrue(readsAhead(false)); assertFalse(steady || oneAtATime || sendThinking)
            assertEquals(EngineFields(forget = true), copy(aside = true).fields())
        }
        with(plan(ServerEngine.OWN, picks = setOf(ServerPick.STEADY, ServerPick.THINKING, ServerPick.WAIT))) { assertTrue(steady && sendThinking && oneAtATime); assertFalse(readsAhead(true)) }
        assertEquals(setOf(ServerPick.STEADY, ServerPick.AHEAD, ServerPick.WAIT, ServerPick.SIDE), plan(ServerEngine.STRATA).picksNow(false))
        assertEquals(emptySet<ServerPick>(), plan(ServerEngine.API).picksNow(true))
    }

    @Test fun whatIsStored() {
        val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }
        val tuning = ServerTuning(engine = ServerEngine.OWN, picks = setOf(ServerPick.SIDE))
        assertEquals(tuning, json.decodeFromString<ServerTuning>(Json.encodeToString(ServerTuning.serializer(), tuning)))
        assertEquals("a later version may know more engines", ServerEngine.AUTO, json.decodeFromString<ServerTuning>("""{"engine":"other"}""").choice)
        assertEquals(ServerEngine.OFF, json.decodeFromString<ServerTuning>("""{"auto":false}""").choice)
    }

    /** With a real server: SERVER_URL=http://127.0.0.1:8080/v1, and SERVER_MODEL if it needs one. */
    @Test fun aRealServer() {
        val url = System.getenv("SERVER_URL")
        assumeTrue(url != null)
        println("REAL " + test(url!!, System.getenv("SERVER_MODEL") ?: "model"))
    }
}
