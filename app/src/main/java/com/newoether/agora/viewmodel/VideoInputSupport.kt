package com.newoether.agora.viewmodel

import com.newoether.agora.api.util.projectedImageOccurrences
import com.newoether.agora.api.util.withProjectedImages
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.Participant
import com.newoether.agora.model.VideoInput
import com.newoether.agora.util.Constants
import java.io.File

/**
 * Every service gets the video the user chose to send. NOIR does not guess what a model can do: a
 * model or server that cannot take it says so in its answer. Only a model that runs inside this app
 * has no path for a video at all.
 */
internal fun acceptsVideo(providerName: String): Boolean = providerName != Constants.PROVIDER_LOCAL

/**
 * Replaces the snapshots of every Full video attachment with the clip itself. A clip whose file is
 * gone keeps its snapshots. Durable metadata is not changed.
 */
internal fun projectFullVideos(message: ChatMessage): ChatMessage {
    val metadata = message.attachmentMeta ?: return message
    if (message.participant != Participant.USER || metadata.items.none { it.fullVideoMs != null }) return message
    val ranges = imageRangesByItem(message.images, metadata)
    val removed = mutableSetOf<Int>()
    val videos = metadata.items.mapIndexedNotNull { index, item ->
        val duration = item.fullVideoMs ?: return@mapIndexedNotNull null
        // A described clip has already given up its slots, and a sandbox link never had any.
        if (item.type != "video" || item.storage.isLocalSandbox || ranges[index].isEmpty()) return@mapIndexedNotNull null
        val path = item.originalUri?.removePrefix("file://") ?: return@mapIndexedNotNull null
        if (!File(path).let { it.isFile && it.canRead() }) return@mapIndexedNotNull null
        removed += ranges[index]
        VideoInput(path, item.mimeType?.takeIf { it.startsWith("video/") } ?: "video/mp4", duration)
    }
    if (videos.isEmpty()) return message
    return message.withProjectedImages(
        message.projectedImageOccurrences().filterIndexed { index, _ -> index !in removed },
    ).copy(videos = videos)
}
