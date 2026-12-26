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
        for (text in listOf("[fac", "[face: ", "[face] [[x]] a[0] [facet: 1]", "[face: ${"x".repeat(60)}]", "  indented", "[face:\nhappy]"))
            for (size in 1..3) assertEquals(text.trimEnd(), read("b", text.chunked(size)).trimEnd())
        assertEquals(null, FaceMarks.of("b"))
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
}
