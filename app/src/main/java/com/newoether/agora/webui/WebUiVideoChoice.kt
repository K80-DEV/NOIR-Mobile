package com.newoether.agora.webui

import com.newoether.agora.model.SelectedAttachment
import com.newoether.agora.viewmodel.AttachmentPolicy
import com.newoether.agora.viewmodel.videoCost
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.put

/** What the web composer needs to offer Full video or Snapshots for one clip. */
internal fun JsonObjectBuilder.putVideo(attachment: SelectedAttachment, policy: AttachmentPolicy?) {
    put("durationMs", attachment.videoDurationMs)
    if (attachment.type != "video") return
    put("fullVideo", attachment.fullVideo)
    put("canFullVideo", policy?.video == true)
    put("preferFullVideo", policy?.prefersFullVideo == true)
    policy?.let { put("fullVideoTokens", it.videoCost(attachment.videoDurationMs ?: 0L)) }
}
