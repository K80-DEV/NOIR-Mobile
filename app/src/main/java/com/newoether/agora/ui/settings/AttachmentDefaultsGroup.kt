package com.newoether.agora.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.data.AttachmentModes
import com.newoether.agora.data.VideoDefault
import com.newoether.agora.ui.components.AgoraDropdownMenu
import com.newoether.agora.ui.components.AgoraDropdownMenuItem

internal fun embedLabel(type: String) = when (type) {
    "image" -> R.string.delivery_image
    "video" -> R.string.delivery_frames
    "pdf" -> R.string.delivery_pages
    else -> R.string.delivery_text
}

private fun VideoDefault.label() = when (this) {
    VideoDefault.ASK -> R.string.video_ask_each_time
    VideoDefault.FULL -> R.string.video_always_full
    VideoDefault.SNAPSHOTS -> R.string.video_always_snapshots
}

private class DeliveryChoice(val link: Boolean, val video: VideoDefault?, val label: Int)

@Composable
internal fun AttachmentDefaultsGroup(
    modes: AttachmentModes, enabled: Boolean, available: Boolean,
    onSelect: (String, Boolean, VideoDefault?) -> Unit,
) {
    val rows = listOf(
        Triple("image", stringResource(R.string.photos), Icons.Rounded.Image),
        Triple("video", stringResource(R.string.videos), Icons.Rounded.Videocam),
        Triple("pdf", "PDF", Icons.Rounded.PictureAsPdf),
        Triple("file", stringResource(R.string.delivery_files), Icons.Rounded.AttachFile),
    )
    SettingsGroup(title = stringResource(R.string.attachments_group_title),
        items = rows.map { (type, title, icon) ->
            @Composable {
                var expanded by remember(available) { mutableStateOf(false) }
                val inline = if (type == "video") VideoDefault.entries.map { DeliveryChoice(false, it, it.label()) }
                    else listOf(DeliveryChoice(false, null, embedLabel(type)))
                val choices = if (available) listOf(DeliveryChoice(true, null, R.string.delivery_link)) + inline else inline
                val link = enabled && modes.link(type)
                val current = inline.first { it.video == null || it.video == modes.videoDefault }.label
                val canChoose = choices.size > 1
                SettingsItem(
                    headlineContent = { Text(title) },
                    leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
                    trailingContent = {
                        Box {
                            val label = when {
                                !link -> current
                                !available -> R.string.delivery_pending
                                else -> R.string.delivery_link
                            }
                            Text(stringResource(label), style = MaterialTheme.typography.labelLarge,
                                color = if (canChoose) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.widthIn(max = 150.dp))
                            if (canChoose) AgoraDropdownMenu(
                                expanded = expanded, onDismissRequest = { expanded = false },
                                containerColor = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 16.dp,
                            ) {
                                choices.forEach { option ->
                                    AgoraDropdownMenuItem(
                                        text = { Text(stringResource(option.label)) },
                                        leadingIcon = {
                                            if (link == option.link && (link || option.label == current)) Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary)
                                        },
                                        onClick = { expanded = false; onSelect(type, option.link, option.video) },
                                    )
                                }
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                        .then(if (canChoose) Modifier.clickable { expanded = true } else Modifier)
                        .heightIn(min = 64.dp),
                )
            }
        },
    )
}
