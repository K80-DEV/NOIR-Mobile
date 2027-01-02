package com.newoether.agora.ui.chat.message

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.newoether.agora.R
import com.newoether.agora.util.PdfPageRenderer
import java.io.File
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What NOIR itself can show of a file that a chat links to. */
internal sealed interface FilePreview {
    data object Media : FilePreview
    data class Pages(val file: File, val count: Int) : FilePreview
    data class Page(val html: String) : FilePreview
    data class Markdown(val text: String) : FilePreview
    data class Words(val text: String, val cut: Boolean) : FilePreview
}

private const val PREVIEW_BYTES = 200_000

/** Formatted text is laid out all at once, so a longer one is shown as it is written. */
private const val PREVIEW_MARKDOWN = 40_000
private const val PAGE_PIXELS = 2_000
private val VIDEO_ENDINGS = setOf("mp4", "webm", "mkv", "mov", "3gp", "m4v")

/** Null if there is no preview. What the file holds decides, except for videos and web pages. */
internal suspend fun readFilePreview(context: Context, file: File, name: String): FilePreview? = withContext(Dispatchers.IO) {
    try {
        val ending = name.substringAfterLast('.', "").lowercase()
        val head = file.inputStream().use { from ->
            val buffer = ByteArray(PREVIEW_BYTES + 1)
            var size = 0
            while (size < buffer.size) {
                val read = from.read(buffer, size, buffer.size - size)
                if (read < 0) break
                size += read
            }
            buffer.copyOf(size)
        }
        val picture = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(file.path, it) }.outWidth > 0
        when {
            picture || ending in VIDEO_ENDINGS -> FilePreview.Media
            String(head, 0, minOf(5, head.size), Charsets.ISO_8859_1) == "%PDF-" ->
                PdfPageRenderer.pageCount(context, file.path).takeIf { it > 0 }?.let { FilePreview.Pages(file, it) }
            else -> {
                val cut = head.size > PREVIEW_BYTES
                val text = plainText(head, cut)
                when {
                    text == null -> null
                    !cut && ending in setOf("html", "htm") -> FilePreview.Page(text)
                    ending in setOf("md", "markdown") && text.length <= PREVIEW_MARKDOWN -> FilePreview.Markdown(text)
                    else -> FilePreview.Words(text, cut)
                }
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

/** The text in [bytes], or null if they are something else. With [cut], the last character may be incomplete. */
private fun plainText(bytes: ByteArray, cut: Boolean): String? {
    if (bytes.contains(0)) return null
    val out = CharBuffer.allocate(bytes.size + 1)
    val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
    if (decoder.decode(ByteBuffer.wrap(bytes), out, !cut).isError) return null
    return out.flip().toString().removePrefix("\uFEFF")
}

/** The pages below each other. Only those on the screen are drawn, and two fingers make them larger. */
@Composable
private fun PdfPages(file: File, count: Int) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val context = LocalContext.current
    var zoom by remember { mutableFloatStateOf(1f) }
    val pinch = rememberTransformableState { by, _, _ -> zoom = (zoom * by).coerceIn(1f, 4f) }
    val pageWidth = maxWidth * zoom
    Box(Modifier.fillMaxSize().transformable(pinch, canPan = { false }).horizontalScroll(rememberScrollState())) {
        LazyColumn(Modifier.width(pageWidth).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(count) { index ->
                val page by produceState<Bitmap?>(null, file, index) { value = PdfPageRenderer.thumbnail(context, file.path, index, PAGE_PIXELS) }
                val shape = page?.let { it.width.toFloat() / it.height } ?: 0.707f
                Box(Modifier.fillMaxWidth().aspectRatio(shape).background(Color.White)) {
                    page?.let { Image(it.asImageBitmap(), "${index + 1} / $count", Modifier.fillMaxSize()) }
                }
            }
        }
    }
}

/** A file over the whole screen. Pictures and videos have a viewer of their own. */
@Composable
internal fun FilePreviewDialog(name: String, preview: FilePreview, onSave: () -> Unit, onOpen: () -> Unit, onDismiss: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(name, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    TextButton(onSave) { Text(stringResource(R.string.save)) }
                    TextButton(onOpen) { Text(stringResource(R.string.link_open)) }
                    TextButton(onDismiss) { Text(stringResource(R.string.notebook_close)) }
                }
                when (preview) {
                    is FilePreview.Page -> HtmlPreviewBrowser(preview.html, Modifier.fillMaxSize(), fullScreen = true)
                    is FilePreview.Words -> {
                        if (preview.cut) Text(stringResource(R.string.link_preview_cut), Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodySmall)
                        // One row per line, and long lines in pieces: a single text of this size would stall the screen.
                        val lines = remember(preview) { preview.text.lines().flatMap { if (it.isEmpty()) listOf("") else it.chunked(1_000) } }
                        SelectionContainer {
                            LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 8.dp)) {
                                items(lines) { Text(it, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) }
                            }
                        }
                    }
                    is FilePreview.Markdown -> Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp)) {
                        IncrementalStreamingMarkdownContent(preview.text, isStreaming = false, rememberChatMarkdownAssets(MaterialTheme.colorScheme.onSurface).renderContext)
                    }
                    is FilePreview.Pages -> PdfPages(preview.file, preview.count)
                    FilePreview.Media -> Unit
                }
            }
        }
    }
}
