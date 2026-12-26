package com.newoether.agora.viewmodel

import com.newoether.agora.api.LlmProvider
import com.newoether.agora.api.ProviderConfig
import com.newoether.agora.api.StreamEvent
import com.newoether.agora.data.NotebookSettings
import com.newoether.agora.data.ServerCheck
import com.newoether.agora.data.ServerPlan
import com.newoether.agora.data.local.MessageContextTopology
import com.newoether.agora.data.local.ProviderContextTopologySnapshot
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.model.MessageStatus
import com.newoether.agora.model.Participant
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReadAheadTest {
    private val settings = MutableStateFlow(NotebookSettings(readAhead = true))
    private val asked = mutableListOf<ProviderConfig>()
    private val provider = mockk<LlmProvider>()
    private val manager = mockk<GenerationManager>()
    private val builder = mockk<GenerationRequestBuilder>()
    private val conversations = mockk<ConversationRepository>()
    private var last = "user_1"
    private var busy = false
    private var plan = ServerPlan(on = true)

    @After fun end() = unmockkAll()

    private fun ahead(): ReadAhead {
        mockkStatic("com.newoether.agora.viewmodel.DurableSelectedContextLoaderKt")
        coEvery { conversations.getProviderContextTopologySnapshot("chat") } returns mockk<ProviderContextTopologySnapshot>()
        every { selectedVisibleContextMessageIds(any<ProviderContextTopologySnapshot>()) } answers { listOf("user_0", last) }
        coEvery { builder.captureAdmissionSnapshot("chat", any(), any(), any(), any()) } answers {
            val model = arg<String>(2)
            testGenerationAdmissionSnapshot("chat", selectedModelId = model).copy(providerInstances = mapOf(model.substringBefore(':') to provider))
        }
        coEvery { manager.buildApiPath(any()) } returns GenerationApiPath(emptyList(), ProviderConfig(apiKey = "", modelId = "m"))
        every { provider.generateResponse(any(), any()) } answers { asked += secondArg<ProviderConfig>(); flowOf(StreamEvent.TextChunk("a"), StreamEvent.TextChunk("b")) }
        return ReadAhead(CoroutineScope(Dispatchers.Unconfined), settings, conversations, builder, { manager }, { busy }, { if (it.startsWith("OpenAI")) ServerPlan() else plan })
    }

    @Test fun ownServersReadOnceForEveryNewMessage() {
        val ahead = ahead()
        ahead.typing("chat", "mine:m")
        ahead.typing("chat", "mine:m")
        assertEquals(listOf<Int?>(1), asked.map { it.maxTokens })
        last = "user_2"
        ahead.typing("chat", "mine:m")
        assertEquals(2, asked.size)
        ahead.typing("chat", "Ollama:m")
        assertEquals("another model has to read it too", 3, asked.size)
    }

    @Test fun neverWithServicesThatCostNorWhileSomethingRuns() {
        val ahead = ahead()
        ahead.typing("chat", "OpenAI:m")
        busy = true
        ahead.typing("chat", "mine:m")
        busy = false
        settings.value = NotebookSettings()
        ahead.typing("chat", "mine:m")
        assertTrue(asked.isEmpty())
    }

    @Test fun afterATestTheResultDecides() {
        settings.value = NotebookSettings()
        val ahead = ahead()
        plan = ServerPlan(true, ServerCheck(1, "m", 1, 1, 1, keeps = false))
        ahead.typing("chat", "mine:m")
        assertTrue("it would read everything twice", asked.isEmpty())
        plan = ServerPlan(true, ServerCheck(1, "m", 1, 1, 1, keeps = true))
        ahead.typing("chat", "mine:m")
        assertEquals(1, asked.size)
    }
}
