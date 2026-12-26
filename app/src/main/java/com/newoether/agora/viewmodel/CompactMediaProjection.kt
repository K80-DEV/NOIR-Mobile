package com.newoether.agora.viewmodel

import com.newoether.agora.data.MediaKind
import com.newoether.agora.model.AttachmentItem
import com.newoether.agora.model.AttachmentMeta
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.Participant
import com.newoether.agora.util.Constants

/**
 * The same messages with a note in place of each thing in [kinds]. Only for the request that compacts a
 * chat: the messages themselves keep everything. Whatever has a description keeps the description.
 */
internal fun List<ChatMessage>.withoutMedia(kinds: Set<MediaKind>): List<ChatMessage> =
    if (kinds.isEmpty()) this else map { it.withoutMedia(kinds) }

private fun ChatMessage.withoutMedia(kinds: Set<MediaKind>): ChatMessage = when {
    id.startsWith(Constants.TOOL_MSG_PREFIX) || id.startsWith(Constants.RESULT_MSG_PREFIX) ->
        if (MediaKind.TOOLS in kinds) withoutToolPictures() else this
    participant == Participant.USER -> withoutAttachments(kinds)
    images.isNotEmpty() && MediaKind.PICTURES in kinds ->
        copy(images = emptyList(), imageArtifacts = emptyMap(), attachmentMeta = null, text = text + note("Picture made by the assistant", null, images.size))
    else -> this
}

private fun note(what: String, name: String?, count: Int = 1, more: String? = null): String {
    val label = if (count > 1) "$count × $what" else what
    val details = listOfNotNull(name?.takeIf(String::isNotBlank)?.replace('\n', ' '), more).joinToString(", ")
    return "\n\n[$label${if (details.isEmpty()) "" else ": $details"} (was here, not included)]"
}

private fun ChatMessage.withoutToolPictures(): ChatMessage {
    val segmentPictures = segments.orEmpty().sumOf { it.toolImages.size }
    if (images.isEmpty() && segmentPictures == 0 && toolCall?.resultImages.isNullOrEmpty()) return this
    val isResult = id.startsWith(Constants.RESULT_MSG_PREFIX)
    fun told(result: String, count: Int) = if (isResult && count > 0) result + note("Picture from the tool", null, count) else result
    // Old rows keep the pictures only at the message.
    val lastTool = segments.orEmpty().indexOfLast { it.type == "tool" }
    val loose = if (segmentPictures == 0) images.size else 0
    return copy(
        images = emptyList(), imageArtifacts = emptyMap(),
        segments = segments?.mapIndexed { index, segment ->
            if (segment.type != "tool") return@mapIndexed segment
            val count = segment.toolImages.size + if (index == lastTool) loose else 0
            if (count == 0) segment
            else segment.copy(toolImages = emptyList(), toolResult = told(segment.toolResult.orEmpty(), count))
        },
        toolCall = toolCall?.let { call ->
            call.copy(resultImages = emptyList(), result = told(call.result, maxOf(call.resultImages.size, loose)))
        },
    )
}

private fun AttachmentItem.kind(): MediaKind = when (type) {
    "video" -> MediaKind.VIDEOS
    "pdf" -> MediaKind.PAGES
    else -> MediaKind.PICTURES
}

private fun ChatMessage.withoutAttachments(kinds: Set<MediaKind>): ChatMessage {
    val metadata = attachmentMeta ?: AttachmentMeta()
    val ranges = imageRangesByItem(images, metadata)
    val gone = mutableSetOf<Int>()
    var newText = text
    val leaving = metadata.items.mapIndexed { index, item ->
        val slots = ranges[index]
        val leaves = slots.isNotEmpty() && item.kind() in kinds
        if (leaves) {
            gone += slots
            newText += when (item.kind()) {
                MediaKind.VIDEOS -> note("Video", item.fileName, more = item.fullVideoMs?.let(::length))
                MediaKind.PAGES -> note("PDF", item.fileName, more = "${slots.size} pages".takeIf { slots.size > 1 })
                else -> note("Picture", item.fileName)
            }
        }
        val words = item.textContent
        if (words != null && MediaKind.FILES in kinds && !item.storage.isLocalSandbox) {
            // The words were added when the message was read, see projectProviderMessages.
            val label = item.fileName ?: "file"
            newText = newText.replace(attachedFileText(label, words), note("File", label, more = "${words.length} characters"))
        }
        leaves
    }
    // Messages of old versions have pictures without a word about them.
    val unknown = images.indices.toSet() - ranges.flatten().toSet()
    if (MediaKind.PICTURES in kinds && unknown.isNotEmpty()) {
        gone += unknown
        newText += note("Picture", null, unknown.size)
    }
    if (gone.isEmpty()) return if (newText == text) this else copy(text = newText)
    val kept = images.indices.filterNot(gone::contains)
    val places = kept.withIndex().associate { it.value to it.index }
    return copy(
        text = newText.trimStart('\n'),
        images = kept.map(images::get),
        imageArtifacts = imageArtifacts.filterKeys(kept.map(images::get)::contains),
        attachmentMeta = attachmentMeta?.copy(items = metadata.items.mapIndexedNotNull { index, item ->
            if (leaving[index]) null else item.copy(imageIndex = ranges[index].firstOrNull()?.let(places::get) ?: item.imageIndex)
        }),
    )
}

private fun length(ms: Long): String = "%d:%02d".format(java.util.Locale.ROOT, ms / 60_000, ms / 1000 % 60)
