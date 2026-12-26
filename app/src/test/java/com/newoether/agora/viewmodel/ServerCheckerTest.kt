package com.newoether.agora.viewmodel

import com.newoether.agora.api.HttpClient
import com.newoether.agora.api.ProviderConfig
import com.newoether.agora.api.openai.CustomOpenAiProvider
import com.newoether.agora.data.ServerCheck
import com.newoether.agora.data.ServerPlan
import com.newoether.agora.data.ServerTuning
import com.newoether.agora.data.ServerTuningStore
import kotlinx.coroutines.runBlocking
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

    private fun test(url: String, model: String) = runBlocking {
        val steps = mutableListOf<ServerChecker.Step>()
        HttpClient.withStreamScope(scope = null) {
            ServerChecker(CustomOpenAiProvider("Mine", url), ProviderConfig(apiKey = "", modelId = model, baseUrl = url)).check { steps += it }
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

    /** With a real server: SERVER_URL=http://127.0.0.1:8080/v1, and SERVER_MODEL if it needs one. */
    @Test fun aRealServer() {
        val url = System.getenv("SERVER_URL")
        assumeTrue(url != null)
        println("REAL " + test(url!!, System.getenv("SERVER_MODEL") ?: "model"))
    }
}
