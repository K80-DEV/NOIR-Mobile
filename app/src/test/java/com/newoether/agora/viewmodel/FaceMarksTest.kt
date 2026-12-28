package com.newoether.agora.viewmodel

import com.newoether.agora.api.StreamEvent
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.CitationAnchor
import com.newoether.agora.model.CitationRecord
import com.newoether.agora.model.Participant
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class FaceMarksTest {
    private suspend fun read(run: String, pieces: List<String>): String {
        val out = StringBuilder()
        val filter = FaceMarks.Filter(run)
        val take: suspend (StreamEvent) -> Unit = { if (it is StreamEvent.TextChunk) out.append(it.text) }
        pieces.forEach { filter.accept(StreamEvent.TextChunk(it), take) }
        filter.finish(take)
        return out.toString()
    }

    @Test
    fun `marks go, however the text is cut`() = runTest {
        val text = "[face: happy]\n\nHello! See [the list](x). [face: worried] But [1] is late[face:sad]."
        for (size in 1..text.length) {
            assertEquals("Hello! See [the list](x). But [1] is late.", read("a$size", text.chunked(size)))
            assertEquals("sad", FaceMarks.of("a$size"))
        }
    }

    @Test
    fun `what only looks like a mark stays`() = runTest {
        for (text in listOf("[face] [[x]] a[0] [facet: 1]", "[face: ${"x".repeat(60)}]", "  indented", "[face:\nhappy]"))
            for (size in 1..3) assertEquals(text.trimEnd(), read("b", text.chunked(size)).trimEnd())
        assertEquals(null, FaceMarks.of("b"))
    }

    /** The same list is in the tests of the server, for its page and for what it sends to the AI. */
    @Test
    fun `every way to write a mark is hidden, and nothing else`() = runTest {
        val examples = kotlinx.serialization.json.Json.decodeFromString<List<List<String>>>(javaClass.getResource("/face_marks.json")!!.readText())
        for ((text, wanted) in examples) {
            assertEquals(text, wanted, FaceMarks.clean(text, known = true).trim())
            for (size in listOf(1, 3, 99)) assertEquals("$text in pieces of $size", wanted, FaceMarks.clean(read("x", text.chunked(size)), known = true).trim())
        }
    }

    @Test
    fun `the sign for the end of an answer is not part of it`() = runTest {
        for (end in listOf("</s>", " </s>\n", "<|im_end|>", "</s></s>", "<|eot_id|><|endoftext|>", "<end_of_turn>")) {
            assertEquals("Go hit that update button. :)", FaceMarks.clean("Go hit that update button. :)$end"))
            for (size in 1..end.length) assertEquals("Hi. :)", read("s", "[face: happy] Hi. :)$end".chunked(size)).trimEnd())
        }
        for (text in listOf("a < b", "<s>old</s>", "Write `</s>` here", "x </s", "<b>x</b>", "if a <", "The </s> tag ends it"))
            for (size in 1..3) { assertEquals(text, read("s", text.chunked(size))); assertEquals(text, FaceMarks.clean(text)) }
        val old = ChatMessage(text = "Done.</s>", participant = Participant.MODEL, runId = "s2")
        assertEquals("Done.", FaceMarks.restore(listOf(old), knows = false).single().text)
    }

    @Test
    fun `sources still point at their words`() = runTest {
        val filter = FaceMarks.Filter("c")
        val raw = "[face: happy] It rains."
        val start = raw.indexOf("rains")
        filter.accept(StreamEvent.TextChunk(raw)) {}
        filter.accept(StreamEvent.CitationUpdate(CitationRecord(sourceId = "1", provider = "p", kind = "url", title = "t",
            anchors = listOf(CitationAnchor(start, start + 5, "rains"))))) { event ->
            val anchor = (event as StreamEvent.CitationUpdate).citation.anchors.single()
            assertEquals("rains", "It rains.".substring(anchor.startIndex, anchor.endIndex))
        }
    }

    @Test
    fun `a feeling keeps its place, also after a restart`() = runTest {
        val text = read("e", listOf("[face: happy] All files are here. [fa", "ce: worried] One of them is", " broken, though.[face: hopeful]"))
        assertEquals(listOf(0 to "happy", text.indexOf("One of") to "worried", text.length to "hopeful"), FaceMarks.places("e", text))
        val file = java.io.File.createTempFile("marks", ".json")
        FaceMarks.open(file)
        read("f", listOf("[face: sad] Secret words here"))
        assertEquals(false, "Secret" in file.readText())
        file.writeText(file.readText().replace("\"f\"", "\"g\""))
        FaceMarks.open(file)
        assertEquals(listOf(0 to "sad"), FaceMarks.places("g", "Secret words here"))
        file.delete()
    }

    @Test
    fun `the AI finds its marks again in its own answers only`() = runTest {
        read("d", listOf("[face: proud] Done."))
        val answer = ChatMessage(text = "Done.", participant = Participant.MODEL, runId = "d")
        val question = ChatMessage(text = "Ready?", participant = Participant.USER, runId = "d")
        val other = ChatMessage(text = "Hi.", participant = Participant.MODEL, runId = "unknown")
        assertEquals(listOf("[face: proud] Done.", "Ready?", "Hi."), FaceMarks.restore(listOf(answer, question, other)).map { it.text })
    }

    @Test
    fun `models that are not exact are understood`() = runTest {
        val marks = mapOf(
            "[Face: Happy \uD83D\uDE0A]" to "happy", "(face: happy)" to "happy", "**[face: curious, amused]**" to "curious", "[mood: excited!]" to "excited",
            "[curious]" to "curious", "[ Curious \uD83E\uDD14 ]" to "curious", "<face>sad</face>" to "sad", "`[face: calm]`" to "calm", "[**face**: proud]" to "proud",
            "*[feeling - tired]*" to "tired", "[face\uFF1Ahappy]" to "happy", "[face: strange]" to "strange",
        )
        var run = 0
        for ((mark, feeling) in marks) for (size in listOf(1, 2, 5, 99)) {
            val name = "m${run++}"
            assertEquals(mark, "Hi there. And on.", read(name, "$mark Hi there. $mark And on.".chunked(size)))
            assertEquals(mark, feeling, FaceMarks.of(name))
            assertEquals(mark, "Hi there.", read(name, "Hi there. $mark".chunked(size)).trimEnd())
        }
    }

    @Test
    fun `other brackets and stars stay as they are`() = runTest {
        val texts = listOf(
            "**bold** and *thin* and `code` and __init__ and snake_case", "```kotlin\nval a = b[0]\n```", "[happy](https://example.com) and [Curious George]", "(happy) <b>x</b> [ ] [x] [sad",
            "Tag it [mood: melancholic jazz] please", "(face: the wall)", "**[face to face]**", "[expression] a < b", "***", "**", "`[", "a * b ** c", "[facetime: now]", "- [ ] face: wash it",
        )
        for (text in texts) for (size in listOf(1, 3, 99)) assertEquals(text, read("o", text.chunked(size)))
        assertEquals("**Done!** Next", read("o1", "**[face: happy] Done!** Next".chunked(1)))
        assertEquals(null, FaceMarks.of("o"))
    }

    @Test
    fun `an AI without a face keeps single words in brackets, and thoughts stay for the provider`() = runTest {
        val out = mutableListOf<String>()
        val filter = FaceMarks.Filter("t", knows = false)
        val take: suspend (StreamEvent) -> Unit = { if (it is StreamEvent.TextChunk) out += it.text else if (it is StreamEvent.ThoughtChunk) out += "<${it.thought}>" }
        filter.accept(StreamEvent.ThoughtChunk("So [face: ha"), take)
        filter.accept(StreamEvent.ThoughtChunk("ppy] what [th"), take)
        filter.accept(StreamEvent.TextChunk("[happy] [face: sad] Hello"), take)
        filter.finish(take)
        assertEquals("<So [face: ha><ppy] what [th>[happy] Hello", out.joinToString(""))
        assertEquals("sad", FaceMarks.of("t"))
    }

    @Test
    fun `old answers with marks are cleaned for the AI and for the eye`() {
        val old = ChatMessage(text = "(Face: happy) Hi [1].", participant = Participant.MODEL, runId = "unknown2")
        assertEquals("Hi [1].", FaceMarks.restore(listOf(old), knows = false).single().text)
        assertEquals("Hi [1].", FaceMarks.clean(old.text))
        assertEquals("[happy] face to face", FaceMarks.clean("[happy] face to face", known = false))
    }

    @Test
    fun `only the name of a feeling is a mark in thoughts and older answers too`() {
        for (feeling in com.newoether.agora.ui.fold.Feeling.entries.map { it.name.lowercase() }) {
            assertEquals("Hi. Go", FaceMarks.clean("[ $feeling] Hi. [ $feeling ] Go", known = false))
            assertEquals("Hi. Go", FaceMarks.clean("**[$feeling]** Hi. [$feeling, calm] Go", known = true))
            assertEquals("Hi ", FaceMarks.cleanTail("Hi [ ${feeling.dropLast(1)}"))
        }
        for (text in listOf("[ happy](https://x.y)", "a[0] [x] - [ ] calm", "```\n[ happy]\n``` and `[ sad]`", "[Curious George]", "[happiness]"))
            assertEquals(text, FaceMarks.clean(text, known = true))
        assertEquals("See [Happily", FaceMarks.cleanTail("See [Happily"))
    }

    @Test
    fun `the exact mark is gone from thoughts, copies and the voice`() {
        assertEquals("Hmm. Fun", FaceMarks.clean("[face: amused] Hmm. [face: amused] Fun"))
        for (part in listOf("[", "[fa", "[face:", "[face: amu")) assertEquals("Hmm ", FaceMarks.cleanTail("Hmm $part"))
        assertEquals("See [1", FaceMarks.cleanTail("See [1"))
        assertEquals("Hello there.", com.newoether.agora.speech.TtsTextPreprocessor.prepareForSpeech("[face: amused] Hello there."))
        assertEquals("a[0]", FaceMarks.clean("a[0]"))
    }
}
