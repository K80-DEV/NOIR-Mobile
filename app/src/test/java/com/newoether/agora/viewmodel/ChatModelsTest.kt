package com.newoether.agora.viewmodel

import com.newoether.agora.api.GenerationError
import com.newoether.agora.api.LlmProvider
import com.newoether.agora.api.ProviderConfig
import com.newoether.agora.api.StreamEvent
import com.newoether.agora.data.ModelPrice
import com.newoether.agora.data.SpendingGuard
import com.newoether.agora.data.SpendingSettings
import com.newoether.agora.data.local.UsageLedgerRow
import com.newoether.agora.model.ChatMessage
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatModelsTest {
    private var now = 0L
    private val standIns = StandIns { now }
    private val asked = mutableListOf<String>()

    private val busy = GenerationError.Api("503", null, "overloaded")
    private val noQuota = GenerationError.Api("insufficient_quota", null, "no credit")

    /** Answers with its own name, or fails: after retries, at once, or by throwing. */
    private inner class Model(override val name: String, var failure: GenerationError? = null, var thrown: Exception? = null) : LlmProvider {
        var retries = 5
        override val defaultBaseUrl = ""
        override suspend fun fetchModels(apiKey: String, baseUrl: String?) = emptyList<String>()
        override fun generateResponse(messages: List<ChatMessage>, config: ProviderConfig): Flow<StreamEvent> = flow {
            asked += name
            thrown?.let { throw it }
            failure?.let { error ->
                emit(StreamEvent.TextChunk("half of $name"))
                repeat(retries) { emit(StreamEvent.Retrying(it + 1, retries, resetCurrentAttempt = true, error = error)) }
                emit(StreamEvent.Error(error))
                return@flow
            }
            emit(StreamEvent.TextChunk("answer from ${config.modelId}"))
        }
    }

    private val main = Model("main")
    private val first = Model("first")
    private val second = Model("second")

    private fun models(vararg backups: Model, chat: String = "chat", online: Boolean = true) = ChatModels(
        chat, choice(main), backups.map(::choice),
        ChatBackups(emptyList(), mapOf("cloud:first" to "First"), retryCalls = 10, retryMinutes = 5),
        reachable = { online || it.id.startsWith("Local:") }, standIns = standIns,
    )

    private fun choice(model: Model) =
        ModelChoice("cloud:${model.name}", "cloud", model, { ProviderConfig(apiKey = "", modelId = model.name) })

    private suspend fun ChatModels.ask(): List<StreamEvent> {
        asked.clear()
        startRequest()
        return generateResponse(emptyList(), ProviderConfig(apiKey = "", modelId = "ignored")).toList()
    }

    private fun List<StreamEvent>.answer() = (last() as StreamEvent.TextChunk).text

    @Test
    fun `a working model never asks a backup`() = runTest {
        val models = models(first)
        assertEquals("answer from main", models.ask().answer())
        assertEquals(listOf("main"), asked)
    }

    @Test
    fun `the backup takes over after all retries and replaces the half answer`() = runTest {
        main.failure = busy
        val models = models(first)
        val events = models.ask()
        assertEquals("answer from first", events.answer())
        assertEquals("cloud:first", models.current.id)
        assertEquals("first", models.name)
        val retries = events.filterIsInstance<StreamEvent.Retrying>()
        assertEquals(6, retries.size)
        assertTrue(retries.last().resetCurrentAttempt)
        assertEquals("First", retries.last().switchingTo)
        assertEquals(busy, retries.last().error)
        assertFalse(events.any { it is StreamEvent.Error })
    }

    @Test
    fun `the own model gets one more turn after the last backup, then the request fails`() = runTest {
        main.failure = busy; first.failure = busy; second.failure = noQuota
        val events = models(first, second).ask()
        assertEquals(listOf("main", "first", "second", "main"), asked)
        assertEquals(StreamEvent.Error(busy), events.last())
        assertEquals(1, events.count { it is StreamEvent.Error })
    }

    @Test
    fun `a failure that waiting cannot repair is not tried twice`() = runTest {
        main.failure = noQuota; main.retries = 0; first.failure = busy
        assertEquals(StreamEvent.Error(busy), models(first).ask().last())
        assertEquals(listOf("main", "first"), asked)
    }

    @Test
    fun `the backup keeps answering, then the own model is tried once without retries`() = runTest {
        main.failure = busy
        val models = models(first)
        models.ask()
        models.ask()
        assertEquals(listOf("first"), asked)
        // Another Run of the same chat remembers it, another chat does not.
        models(first).ask()
        assertEquals(listOf("first"), asked)
        models(first, chat = "other").ask()
        assertEquals(listOf("main", "first"), asked)

        now += 5 * 60_000L
        val events = models.ask()
        assertEquals(listOf("main", "first"), asked)
        assertEquals("one request and no waiting", 1, events.count { it is StreamEvent.Retrying })
        models.ask()
        assertEquals("the wait starts anew", listOf("first"), asked)

        now += 5 * 60_000L
        main.failure = null
        assertEquals("answer from main", models.ask().answer())
        models.ask()
        assertEquals(listOf("main"), asked)
    }

    @Test
    fun `tool calls bring the own model back too`() = runTest {
        main.failure = busy
        val models = models(first)
        models.ask()
        models.countToolCalls(9)
        models.ask()
        assertEquals(listOf("first"), asked)
        main.failure = null
        models.countToolCalls(1)
        assertEquals("answer from main", models.ask().answer())
    }

    @Test
    fun `when the standing backup fails, the others and then the own model follow`() = runTest {
        main.failure = busy
        val models = models(first, second)
        models.ask()
        first.failure = busy
        models.ask()
        assertEquals(listOf("first", "second"), asked)
        second.failure = busy
        main.failure = null
        assertEquals("answer from main", models.ask().answer())
        assertEquals(listOf("second", "first", "main"), asked)
        models.ask()
        assertEquals(listOf("main"), asked)
    }

    @Test
    fun `cut-off answers and content refusals stay with the model`() = runTest {
        for (error in listOf(
            GenerationError.OutputTruncated("p", "length"),
            GenerationError.Api("content_policy_violation", null, "no"),
        )) {
            main.failure = error; main.retries = 0
            assertEquals(StreamEvent.Error(error), models(first).ask().last())
            assertEquals(listOf("main"), asked)
        }
    }

    @Test
    fun `a backup that reaches its output limit goes on, without asking the broken model again`() = runTest {
        main.failure = busy
        first.failure = GenerationError.OutputTruncated("p", "length"); first.retries = 0
        val models = models(first)
        assertEquals(StreamEvent.Error(first.failure!!), models.ask().last())
        assertEquals(listOf("main", "first"), asked)
        first.failure = null
        assertEquals("answer from first", models.ask().answer())
        assertEquals(listOf("first"), asked)
    }

    @Test
    fun `a thrown failure switches too, and is thrown when nothing is left`() = runTest {
        main.thrown = IllegalStateException("broken")
        assertEquals("answer from first", models(first).ask().answer())
        val alone = runCatching { models(chat = "alone").ask() }
        assertEquals("broken", alone.exceptionOrNull()?.message)
    }

    @Test
    fun `a reached spending limit moves on to the free backup without asking the paid model`() = runTest {
        SpendingGuard.source = SpendingGuard.Source(
            tellOnce = { true },
            settings = {
                SpendingSettings(on = true, day = 1.0, prices = mapOf("cloud:main" to ModelPrice(1.0, 1.0), "cloud:first" to ModelPrice(0.0, 0.0)))
            },
            custom = { emptyList() },
            rowsSince = { listOf(UsageLedgerRow(it, "cloud", "cloud:main", "chat", 1, 2_000_000, 2_000_000, 0, 0, 0)) },
            zone = { ZoneOffset.UTC }, today = { LocalDate.parse("2026-11-01") },
        )
        try {
            assertEquals("answer from first", models(first).ask().answer())
            assertEquals(listOf("first"), asked)
            val alone = models(chat = "alone").ask().last() as StreamEvent.Error
            assertTrue(alone.error is GenerationError.SpendingLimit)
            assertEquals(emptyList<String>(), asked)
        } finally {
            SpendingGuard.source = null
        }
    }

    @Test
    fun `offline skips the models that need a network`() = runTest {
        main.failure = busy
        assertEquals(StreamEvent.Error(busy), models(first, online = false).ask().last())
        assertEquals(listOf("main"), asked)
    }

    @Test
    fun `a request on the side is what it was made to be and asks only one model`() = runTest {
        val seen = mutableListOf<ProviderConfig>()
        fun listening(name: String) = ModelChoice("cloud:$name", "cloud", object : LlmProvider {
            override val name = name
            override val defaultBaseUrl = ""
            override suspend fun fetchModels(apiKey: String, baseUrl: String?) = emptyList<String>()
            override fun generateResponse(messages: List<ChatMessage>, config: ProviderConfig): Flow<StreamEvent> = flow { seen += config; emit(StreamEvent.TextChunk("ok")) }
        }, { ProviderConfig(apiKey = "", modelId = name, systemPrompt = "the agent", maxTokens = 100, thinkingBudgetTokens = 5000) })
        val own = ChatModels("c", listening("main"), emptyList(), null, standIns = standIns)
        own.aside(emptyList()) { it.copy(systemPrompt = "the reviewer") }.toList()
        assertEquals("main" to "the reviewer", seen.single().let { it.modelId to it.systemPrompt })
        ChatModels("c", listening("main"), emptyList(), null, standIns = standIns, reviewer = listening("other")).aside(emptyList()) { it.copy(systemPrompt = "the reviewer") }.toList()
        assertEquals("other" to "the reviewer", seen.last().let { it.modelId to it.systemPrompt })
        // More room for an answer that does not get anywhere, and nothing else of the request.
        val usual = ProviderConfig(apiKey = "", modelId = "main", systemPrompt = "ignored", maxTokens = 100, thinkingBudgetTokens = 5000)
        own.startRequest()
        own.generateResponse(emptyList(), usual).toList()
        assertEquals(Triple(100, 5000, "the agent"), seen.last().let { Triple(it.maxTokens, it.thinkingBudgetTokens, it.systemPrompt) })
        own.generateResponse(emptyList(), usual.copy(maxTokens = null, thinkingBudgetTokens = 2048)).toList()
        assertEquals(Triple(null, 2048, "the agent"), seen.last().let { Triple(it.maxTokens, it.thinkingBudgetTokens, it.systemPrompt) })
    }
}
