package com.newoether.agora.ui.chat

import android.content.ClipData
import android.content.ContentResolver
import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.draganddrop.dragAndDropTarget
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draganddrop.DragAndDropEvent
import androidx.compose.ui.draganddrop.DragAndDropTarget
import androidx.compose.ui.draganddrop.toAndroidDragEvent
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.unit.dp

/** What can be taken from a drag: files that another app shares, or else its text. */
internal data class Dropped(val files: List<Uri>, val text: String?)

/**
 * Only addresses of content count. A path could point at a file that belongs to NOIR, and NOIR would
 * open it for an app that cannot. The same goes for content that NOIR provides itself.
 */
internal fun droppedFrom(clip: ClipData?, ownPackage: String): Dropped {
    val items = clip?.let { (0 until it.itemCount).map(it::getItemAt) }.orEmpty()
    val files = items.mapNotNull { it.uri }.distinct().filter {
        it.scheme == ContentResolver.SCHEME_CONTENT && it.authority?.substringAfterLast('@')?.startsWith(ownPackage) == false
    }
    val text = items.mapNotNull { it.text?.toString()?.takeIf(String::isNotBlank) }.joinToString("\n").takeIf { it.isNotEmpty() && files.isEmpty() }
    return Dropped(files, text)
}

/** Attaches what is dropped anywhere on the chat, for example from a second app in split screen. */
@Composable
internal fun Modifier.chatDropTarget(textFieldState: TextFieldState, attach: (List<Uri>) -> Unit): Modifier {
    val activity = LocalActivity.current ?: return this
    if (!com.newoether.agora.ui.fold.foldFeature(com.newoether.agora.data.FoldFeature.DROP)) return this
    val attachNow by rememberUpdatedState(attach)
    val color = MaterialTheme.colorScheme.primary
    var over by remember { mutableStateOf(false) }
    val target = remember(activity, textFieldState) {
        object : DragAndDropTarget {
            override fun onEntered(event: DragAndDropEvent) { over = true }
            override fun onExited(event: DragAndDropEvent) { over = false }
            override fun onEnded(event: DragAndDropEvent) { over = false }

            override fun onDrop(event: DragAndDropEvent): Boolean {
                over = false
                val drag = event.toAndroidDragEvent()
                val dropped = droppedFrom(drag.clipData, activity.packageName)
                if (dropped.files.isNotEmpty()) {
                    // The right to read them ends with the activity. They are copied right away.
                    activity.requestDragAndDropPermissions(drag)
                    attachNow(dropped.files)
                }
                dropped.text?.let { text ->
                    textFieldState.edit {
                        replace(0, length, appendSelectedText(toString(), text))
                        selection = TextRange(length)
                    }
                }
                return dropped.files.isNotEmpty() || dropped.text != null
            }
        }
    }
    // Drags inside of NOIR, such as moving a selected text, stay with the field they belong to.
    return dragAndDropTarget(shouldStartDragAndDrop = { it.toAndroidDragEvent().localState == null }, target = target)
        .drawWithContent {
            drawContent()
            if (over) drawRect(color, style = Stroke(4.dp.toPx()))
        }
}
