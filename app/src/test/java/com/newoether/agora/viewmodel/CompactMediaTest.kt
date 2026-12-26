package com.newoether.agora.viewmodel

import com.newoether.agora.data.CompactMedia
import com.newoether.agora.data.MediaKind
import com.newoether.agora.model.AttachmentItem
import com.newoether.agora.model.AttachmentMeta
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.ImageArtifact
import com.newoether.agora.model.MessageSegment
import com.newoether.agora.model.Participant
import com.newoether.agora.model.ToolCallData
import com.newoether.agora.util.Constants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class CompactMediaTest {
    private val all = CompactMedia().leftOut(false)
    private val message = ChatMessage(
        text = "Look at these" + attachedFileText("plan.txt", "Friday"), participant = Participant.USER,
        images = listOf("a.jpg", "v1.jpg", "v2.jpg", "p1.jpg", "p2.jpg"),
        attachmentMeta = AttachmentMeta(listOf(
            AttachmentItem(type = "image", fileName = "a.jpg", imageIndex = 0),
            AttachmentItem(type = "video", fileName = "trip.mp4", imageIndex = 1, pageCount = 2, originalUri = "/v/trip.mp4", fullVideoMs = 65_000),
            AttachmentItem(type = "pdf", fileName = "bill.pdf", imageIndex = 3, pageCount = 2),
            AttachmentItem(type = "file", fileName = "plan.txt", textContent = "Friday"),
        )),
    )

    private fun ChatMessage.left(kinds: Set<MediaKind>) = listOf(this).withoutMedia(kinds).single()

    @Test fun everyKindBecomesANote() {
        val left = message.left(all)
        assertTrue(left.images.isEmpty())
        listOf("[Picture: a.jpg (was here, not included)]", "[Video: trip.mp4, 1:05 (was here, not included)]", "[PDF: bill.pdf, 2 pages (was here, not included)]", "Friday")
            .forEach { assertTrue("$it in ${left.text}", it in left.text) }
        assertTrue(left.attachmentMeta!!.items.none { it.fullVideoMs != null })
        assertTrue(projectFullVideos(left).videos.isEmpty())
    }

    @Test fun oneKindLeavesTheOthersInTheirPlace() {
        val left = message.left(setOf(MediaKind.PICTURES))
        assertEquals(listOf("v1.jpg", "v2.jpg", "p1.jpg", "p2.jpg"), left.images)
        assertEquals(listOf(listOf(0, 1), listOf(2, 3), emptyList()), imageRangesByItem(left.images, left.attachmentMeta!!))
        assertEquals(65_000L, left.attachmentMeta!!.items.first().fullVideoMs)
        assertFalse("[Video" in left.text)
        assertEquals(listOf("a.jpg", "p1.jpg", "p2.jpg"), message.left(setOf(MediaKind.VIDEOS)).images)
    }

    @Test fun filesOnlyWhenAsked() {
        val left = message.left(setOf(MediaKind.FILES))
        assertFalse("--- File" in left.text)
        assertTrue("[File: plan.txt, 6 characters (was here, not included)]" in left.text)
        assertEquals(message.images, left.images)
    }

    @Test fun picturesWithoutARecordAndOfTheAssistant() {
        val old = ChatMessage(text = "old", images = listOf("x", "y"), participant = Participant.USER).left(all)
        assertEquals("old\n\n[2 × Picture (was here, not included)]", old.text)
        val made = ChatMessage(text = "Here", images = listOf("x"), participant = Participant.MODEL).left(all)
        assertTrue(made.images.isEmpty())
        assertTrue("[Picture made by the assistant" in made.text)
    }

    @Test fun screenshotsOfTools() {
        val picture = com.newoether.agora.model.ToolImageAttachment("s.jpg", "image/jpeg", 1)
        fun row(prefix: String) = ChatMessage(
            id = prefix + "1", text = "", participant = Participant.USER, images = listOf("s.jpg"),
            segments = listOf(MessageSegment("tool", toolName = "phone", toolResult = "ok", toolImages = listOf(picture))),
            toolCall = ToolCallData("phone", "{}", "ok", resultImages = listOf(picture)),
        )
        val result = row(Constants.RESULT_MSG_PREFIX).left(all)
        assertTrue(result.images.isEmpty() && result.segments!!.single().toolImages.isEmpty() && result.toolCall!!.resultImages.isEmpty())
        assertEquals("ok\n\n[Picture from the tool (was here, not included)]", result.toolCall!!.result)
        assertEquals(result.toolCall!!.result, result.segments!!.single().toolResult)
        assertEquals("ok", row(Constants.TOOL_MSG_PREFIX).left(all).toolCall!!.result)
        assertEquals(listOf("s.jpg"), row(Constants.RESULT_MSG_PREFIX).left(all - MediaKind.TOOLS).images)
        // Nothing of the picture may reach the request in another way.
        val request = projectGenerationInputMessages(listOf(row(Constants.TOOL_MSG_PREFIX), row(Constants.RESULT_MSG_PREFIX)).withoutMedia(all), true, null, null, includeVideo = true)
        assertTrue(request.all { it.images.isEmpty() && it.videos.isEmpty() })
    }

    @Test fun switches() {
        assertFalse(MediaKind.FILES in all)
        assertEquals(MediaKind.entries.toSet() - MediaKind.FILES, all)
        assertEquals(all, CompactMedia().leftOut(true))
        assertTrue(CompactMedia(preserved = false).leftOut(true).isEmpty())
        assertEquals(all - MediaKind.VIDEOS, CompactMedia().with(MediaKind.VIDEOS, false).leftOut(false))
        assertEquals(CompactMedia(), CompactMedia().with(MediaKind.VIDEOS, false).with(MediaKind.VIDEOS, true))
        val plain = listOf(ChatMessage(text = "hi", participant = Participant.USER))
        assertSame(plain[0], plain.withoutMedia(all)[0])
    }
}
