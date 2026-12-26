package com.newoether.agora.viewmodel

import com.newoether.agora.data.PredefinedVariables
import com.newoether.agora.data.PromptItemType
import com.newoether.agora.data.PromptTemplateItem
import com.newoether.agora.data.ServerCheck
import com.newoether.agora.data.ServerPlan
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.Participant
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class OwnServerTest {
    private fun text(value: String) = PromptTemplateItem(type = PromptItemType.CUSTOM, value = value)
    private fun variable(value: String) = PromptTemplateItem(type = PromptItemType.PREDEFINED, value = value)
    private val template = GenerationPromptTemplate(
        systemItems = listOf(text("You are Mara. It is "), variable(PredefinedVariables.DATE), text(" "), variable(PredefinedVariables.TIME)),
        userItems = listOf(PredefinedVariables.promptItem()), assistantItems = listOf(PredefinedVariables.promptItem()),
    )

    private suspend fun request(template: GenerationPromptTemplate): String {
        val prompt = resolveGenerationPromptTemplate(template, "Mine:m")
        val messages = listOf(
            ChatMessage(id = "user_1", text = "Hi", participant = Participant.USER, timestamp = 1_000_000L),
            ChatMessage(id = "model_1", text = "Hello", participant = Participant.MODEL, timestamp = 1_100_000L),
        )
        return prompt.systemPrompt + "|" + applyMessageTemplatesToMessages(messages, prompt.userPrepend, prompt.userPostpend, prompt.assistantPrepend, prompt.assistantPostpend)
            .joinToString("|") { it.text }
    }

    @Test fun theBeginningStaysTheSame() = runBlocking {
        val steady = template.steadyFor(ServerPlan(on = true))
        val before = request(template) to request(steady)
        Thread.sleep(1_100)
        assertNotEquals("this is what made servers read everything again", before.first, request(template))
        assertEquals(before.second, request(steady))
        assertTrue(before.second, Regex("""stands at each message\)\|\[Sent 1970-01-\d\d \w{3} \d\d:16:40]\nHi\|Hello$""").containsMatchIn(before.second))
    }

    @Test fun nothingChangesWithoutNeed() {
        assertSame(template, template.steadyFor(ServerPlan()))
        val timeless = template.copy(systemItems = listOf(text("You are Mara.")))
        assertEquals(timeless, timeless.steadyFor(ServerPlan(on = true)))
        val own = template.copy(userItems = listOf(variable(PredefinedVariables.TIME), PredefinedVariables.promptItem())).steadyFor(ServerPlan(on = true))
        assertEquals("the user's own line is enough", listOf(PredefinedVariables.SENT_TIME, PredefinedVariables.PROMPT), own.userItems.map { it.value })
    }

    @Test fun aTitleWaitsForTheAnswer() = runBlocking {
        val generating = MutableStateFlow(true)
        val chat = mockk<ConversationGenerationState> { every { this@mockk.generating } returns generating }
        val waiting = async { awaitAnswer(ServerPlan(on = true), chat) }
        repeat(5) { yield() }
        assertFalse(waiting.isCompleted)
        generating.value = false
        assertTrue(waiting.await())
        generating.value = true
        assertFalse(awaitAnswer(ServerPlan(), chat))
        assertFalse("it can do both", awaitAnswer(ServerPlan(true, ServerCheck(1, "m", 1, 1, 1, keeps = true, together = true)), chat))
    }
}
