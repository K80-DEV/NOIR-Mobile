package com.newoether.agora.assistant

import androidx.compose.ui.graphics.Color
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.MessageSegment
import com.newoether.agora.model.Participant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantTextTest {
    @Test
    fun wordsAboutTheScreenAreRecognized() {
        for (text in listOf(
            "What's on my screen?", "summarize this page", "translate this", "what am i looking at",
            "Was ist auf dem Bildschirm", "Qu'y a-t-il sur mon écran ?", "que hay en la pantalla", "o que tem na tela",
            "Что на экране", "có gì trên màn hình", "画面を要約して", "屏幕上有什么", "화면 요약해 줘", "ما الذي على الشاشة",
        )) assertTrue(text, isAboutScreen(text))
        for (text in listOf("Set a timer for 5 minutes", "What is the weather", "call mom", "remind me this evening")) {
            assertFalse(text, isAboutScreen(text))
        }
    }

    @Test
    fun theLastExchangeIsRead() {
        val messages = listOf(
            ChatMessage(text = "old", participant = Participant.USER),
            ChatMessage(text = "old answer", participant = Participant.MODEL),
            ChatMessage(text = "new", participant = Participant.USER),
        )
        assertEquals(AssistantExchange("new"), lastExchange(messages))
        val working = ChatMessage(
            text = "", participant = Participant.MODEL,
            segments = listOf(
                MessageSegment(type = "answer", content = "One moment."),
                MessageSegment(type = "tool", content = "", toolName = "web_search"),
            ),
        )
        assertEquals(AssistantExchange("new", "One moment.", tool = "web_search"), lastExchange(messages + working))
        val failed = ChatMessage(text = "No key", participant = Participant.ERROR)
        assertEquals(AssistantExchange("new", "No key", failed = true), lastExchange(messages + failed))
        assertEquals(AssistantExchange(), lastExchange(emptyList()))
    }

    @Test
    fun markdownBecomesReadableText() {
        val opened = mutableListOf<String>()
        val text = plainMarkdown(
            "# Title\n- **Bold** and `code`\n* [site](https://example.com/a)\n```kotlin\nval x = 2 * 3\n```\n2 ** 3",
            Color.Cyan, opened::add,
        )
        assertEquals("Title\n• Bold and code\n• site\nval x = 2 * 3\n2 ** 3", text.text)
        assertEquals(1, text.getLinkAnnotations(0, text.length).size)
        assertEquals("[x](intent://a)", plainMarkdown("[x](intent://a)", Color.Cyan, opened::add).text)
    }
}
