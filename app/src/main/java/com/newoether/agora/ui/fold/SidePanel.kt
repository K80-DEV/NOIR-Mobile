package com.newoether.agora.ui.fold

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.view.View
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DragIndicator
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.newoether.agora.R
import com.newoether.agora.data.FoldFeature
import com.newoether.agora.ui.chat.FullScreenMediaViewer
import com.newoether.agora.ui.chat.TextFileViewer
import com.newoether.agora.ui.chat.message.HtmlPreviewBrowser
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Files, pictures and web previews beside the chat, with one bar for all of them. */
@Composable
internal fun SidePanel(
    preview: SidePreview,
    wholeScreen: Boolean,
    autoWrapCodeBlocks: Boolean,
    hapticsEnabled: Boolean,
    onNavigate: (Int) -> Unit,
    onMessage: (String) -> Unit,
    onClose: () -> Unit,
) {
    // The panel stays open while the user works in the chat. There, going back belongs to the chat.
    BackHandler(enabled = wholeScreen, onBack = onClose)
    var reload by remember(preview) { mutableIntStateOf(0) }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (foldFeature(FoldFeature.DRAG)) DragHandle(preview)
                Text(
                    panelTitle(preview), Modifier.weight(1f).padding(horizontal = 8.dp),
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                (preview as? SidePreview.File)?.let { CopyButton(it.content) }
                (preview as? SidePreview.Web)?.let { web ->
                    IconButton(onClick = { reload++ }) { Icon(Icons.Rounded.Refresh, stringResource(R.string.html_preview_reload)) }
                    CopyButton(web.code)
                }
                IconButton(onClick = onClose) { Icon(Icons.Rounded.Close, stringResource(R.string.provider_close)) }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                when (preview) {
                    is SidePreview.File -> key(preview) {
                        TextFileViewer(preview.content, preview.name, onClose, autoWrapCodeBlocks, titleBar = false)
                    }
                    is SidePreview.Web -> key(reload, preview) {
                        HtmlPreviewBrowser(preview.code, Modifier.fillMaxSize(), fullScreen = true)
                    }
                    is SidePreview.Media -> key(preview.urls) {
                        FullScreenMediaViewer(
                            urls = preview.urls, initialIndex = preview.index,
                            pdfPages = if (preview.pdf) preview.urls else emptyList(),
                            onClose = onClose, onNavigate = onNavigate, onMessage = onMessage, hapticsEnabled = hapticsEnabled,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun panelTitle(preview: SidePreview): String = when (preview) {
    is SidePreview.File -> preview.name
    is SidePreview.Web -> preview.title?.takeIf { it.isNotBlank() } ?: stringResource(R.string.fold_panel_web)
    is SidePreview.Media -> if (preview.urls.size > 1) "${preview.index + 1} / ${preview.urls.size}" else ""
}

@Composable
private fun CopyButton(text: String) {
    val context = LocalContext.current
    IconButton(onClick = {
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(null, text))
    }) { Icon(Icons.Rounded.ContentCopy, stringResource(R.string.copy)) }
}

/** What another app gets when something is dragged there. [text] is null for files that are not text. */
internal data class Dragged(val file: File?, val name: String, val mimeType: String, val text: String?)

/** Only files that belong to NOIR's attachments and pictures can be dragged, never an address from the web. */
internal fun draggedFrom(preview: SidePreview): Dragged? = when (preview) {
    is SidePreview.File -> Dragged(null, safeName(preview.name), "text/plain", preview.content)
    is SidePreview.Web -> Dragged(null, safeName((preview.title?.takeIf { it.isNotBlank() } ?: "preview") + ".html"), "text/html", preview.code)
    is SidePreview.Media -> preview.urls.getOrNull(preview.index)
        ?.takeIf { it.startsWith("/") || it.startsWith("file://") }
        ?.let { File(it.removePrefix("file://")) }
        ?.let { Dragged(it, safeName(it.name), mimeOf(it.name), null) }
}

private fun safeName(name: String): String =
    name.substringAfterLast('/').substringAfterLast('\\').filterNot { it.isISOControl() }.takeLast(100).trim('.', ' ').ifEmpty { "file" }

private fun mimeOf(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
    "png" -> "image/png"
    "jpg", "jpeg" -> "image/jpeg"
    "webp" -> "image/webp"
    "gif" -> "image/gif"
    "mp4" -> "video/mp4"
    else -> "application/octet-stream"
}

/** A copy under its own name. The app it is dropped on gets to read that copy and nothing else. */
private fun clipFor(context: Context, dragged: Dragged): ClipData {
    val folder = File(context.cacheDir, "shared/dragged").apply { deleteRecursively(); mkdirs() }
    val copy = File(folder, dragged.name)
    if (dragged.file != null) dragged.file.copyTo(copy, overwrite = true) else copy.writeText(dragged.text.orEmpty())
    val address = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", copy)
    // The whole text has to fit into one message to the other app. Longer ones are only given as a file.
    val text = dragged.text?.takeIf { it.length <= 50_000 }
    val types = listOfNotNull(dragged.mimeType, ClipDescription.MIMETYPE_TEXT_PLAIN.takeIf { text != null }).distinct()
    return ClipData(ClipDescription(dragged.name, types.toTypedArray()), ClipData.Item(text, null, address))
}

@Composable
private fun DragHandle(preview: SidePreview) {
    val dragged = remember(preview) { draggedFrom(preview) } ?: return
    val view = LocalView.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val haptics = LocalHapticFeedback.current
    Box(
        Modifier.size(48.dp).pointerInput(dragged) {
            detectDragGesturesAfterLongPress(onDragStart = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                scope.launch {
                    val clip = try {
                        withContext(Dispatchers.IO) { clipFor(context.applicationContext, dragged) }
                    } catch (_: IOException) { return@launch }
                    // The last value marks it as ours, so the chat does not take it for something new.
                    view.startDragAndDrop(clip, SmallShadow(view), dragged,
                        View.DRAG_FLAG_GLOBAL or View.DRAG_FLAG_GLOBAL_URI_READ)
                }
            }) { change, _ -> change.consume() }
        },
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Rounded.DragIndicator, stringResource(R.string.fold_panel_drag), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** The whole window under the finger would hide where it goes. */
private class SmallShadow(view: View) : View.DragShadowBuilder(view) {
    private val side = (72 * view.resources.displayMetrics.density).toInt()
    private val paint = android.graphics.Paint().apply { color = 0xCC00E5FF.toInt() }

    override fun onProvideShadowMetrics(size: android.graphics.Point, touch: android.graphics.Point) {
        size.set(side, side)
        touch.set(side / 2, side / 2)
    }

    override fun onDrawShadow(canvas: android.graphics.Canvas) {
        val round = side / 6f
        canvas.drawRoundRect(0f, 0f, side.toFloat(), side.toFloat(), round, round, paint)
    }
}
