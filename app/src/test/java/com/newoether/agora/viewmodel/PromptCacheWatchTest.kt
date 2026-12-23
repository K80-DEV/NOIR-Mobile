package com.newoether.agora.viewmodel

import com.newoether.agora.api.ProviderRequestInput
import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.api.ToolFunction
import com.newoether.agora.api.ToolParameters
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.Participant
import com.newoether.agora.model.PromptCacheLoss
import com.newoether.agora.model.ResponseDetails
import com.newoether.agora.model.TokenUsage
import com.newoether.agora.ui.chat.message.cacheShare
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PromptCacheWatchTest {
    private val hello = listOf(ChatMessage(text = "Hello", participant = Participant.USER))
    private val longer = hello + ChatMessage(text = "Hi", participant = Participant.MODEL) +
        ChatMessage(text = "And now?", participant = Participant.USER)
    private val tool = ToolDefinition(function = ToolFunction("t", "d", ToolParameters(properties = emptyMap())))

    /** Sends [first], then a request that differs as told, of which the provider reused [cached] of 4000 tokens. */
    private fun loss(
        prompt: Pair<String, String> = "Be kind" to "Be kind", messages: List<ChatMessage> = longer, first: List<ChatMessage>? = hello,
        model: String = "m", tools: List<ToolDefinition> = emptyList(), pause: Long = 1000, input: Int = 4000, cached: Int? = 0, retries: Int = 0,
    ): PromptCacheLoss? = runBlocking {
        val chat = UUID.randomUUID().toString()
        if (first != null) {
            PromptCacheWatch.remember(chat, "p", "m", emptyList(), ProviderRequestInput(first, prompt.first), 1000)
            PromptCacheWatch.finish(chat, null)
        }
        repeat(retries + 1) { PromptCacheWatch.remember(chat, "p", model, tools, ProviderRequestInput(messages, prompt.second), 1000 + pause) }
        PromptCacheWatch.finish(chat, TokenUsage(input, input, cached))
    }

    @Test fun namesTheFirstDifference() {
        assertEquals(PromptCacheLoss.PROVIDER, loss())
        assertEquals(PromptCacheLoss.FIRST, loss(messages = hello, first = null))
        assertEquals(PromptCacheLoss.MODEL, loss(model = "other", tools = listOf(tool)))
        assertEquals(PromptCacheLoss.TOOLS, loss(tools = listOf(tool)))
        assertEquals(PromptCacheLoss.TIME, loss("It is 2026-12-23 Wed 09:15:00" to "It is 2026-12-24 Thu 10:16:01"))
        assertEquals(PromptCacheLoss.PROMPT, loss("Memory: tea" to "Memory: coffee at 10:16"))
        assertEquals(PromptCacheLoss.HISTORY, loss(messages = longer.drop(1)))
        assertEquals(PromptCacheLoss.SHORT, loss(input = 900))
        assertEquals(PromptCacheLoss.PAUSE, loss(pause = 400_000))
        assertEquals(PromptCacheLoss.TOOLS, loss(tools = listOf(tool), retries = 2))
    }

    @Test fun saysNothingWithoutAReason() {
        assertNull(loss(cached = 3000))
        assertNull(loss(cached = null))
        // After a restart of the app, the request before is not known.
        assertNull(loss(first = null))
    }

    @Test fun theCauseSurvivesStorageAndOtherRequestsOfTheReply() {
        val lost = TokenUsage(100, 100, 0, responseDetails = ResponseDetails(cacheLoss = PromptCacheLoss.TOOLS))
        assertEquals(PromptCacheLoss.TOOLS, lost.plusRequest(TokenUsage(100, 100, 90)).responseDetails?.cacheLoss)
        assertEquals(PromptCacheLoss.TOOLS, TokenUsage(100, 100, 90).plusRequest(lost).responseDetails?.cacheLoss)
        assertEquals(lost.responseDetails, ResponseDetails.decode(lost.responseDetails!!.encode()))
        assertNull(ResponseDetails.decode("""{"cacheLoss":"<b>"}"""))
    }

    @Test fun aProviderThatDoesNotSayIsNotCountedAsZero() {
        assertEquals(0.25, cacheShare(listOf(TokenUsage(100, 100, 50), null, TokenUsage(900, 900), TokenUsage(100, 100, 0)))!!, 0.0)
        assertNull(cacheShare(listOf(TokenUsage(900, 900), null)))
    }
}
