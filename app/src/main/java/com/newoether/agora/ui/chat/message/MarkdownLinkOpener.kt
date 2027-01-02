package com.newoether.agora.ui.chat.message

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.newoether.agora.ui.common.DialogSnackbarHost
import com.newoether.agora.ui.common.LocalSnackbarMessage
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import com.newoether.agora.R
import com.newoether.agora.ui.chat.FullScreenMediaViewer
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Acts on a tapped or held Markdown destination. Network links leave through the platform handler. A tap on a file that
 * is in a sandbox or on another device saves it, because the user has no other way to it. What is already in the shared
 * storage opens: images and videos in the in-app viewer, and everything else through the system chooser.
 */
@Stable
internal class MarkdownLinkOpener(
    private val context: Context,
    private val scope: CoroutineScope,
    private val fetchDeviceFile: (suspend (ShellMediaLink, () -> Unit) -> ShellMarkdownMedia.DeviceFileCopy)?,
    private val openRemote: (String) -> Unit,
    private val showMedia: (String) -> Unit,
    private val notify: (Int) -> Unit,
    /** After a long press. */
    val hold: (String) -> Unit = {},
    /** A file that is not in the sandbox of this phone, from the one of the NOIR server. */
    private val fetchServerFile: suspend (String) -> File? = { null },
    /** Asks where a file with this name should go. */
    private val saveAs: ((File, String) -> Unit)? = null,
    private val showPreview: (link: String, name: String, file: File, FilePreview) -> Unit = { _, _, _, _ -> },
) {
    /** A tap. */
    fun activate(raw: String) {
        val target = resolveMarkdownDestination(raw)
        val reachable = target is MarkdownDestination.Web || (target as? MarkdownDestination.File)?.target?.root == LocalFileRoot.SHARED_STORAGE
        if (saveAs == null || reachable) open(raw) else save(raw)
    }

    fun open(raw: String) {
        when (val target = resolveMarkdownDestination(raw)) {
            is MarkdownDestination.Web -> openRemote(target.url)
            is MarkdownDestination.File -> when (val resolved = resolveLocalFileTarget(context, target.target)) {
                is LocalFileResolution.Ready -> openLocalFile(resolved.file)
                LocalFileResolution.NotFound -> scope.launch { obtain(target)?.let(::openLocalFile) }
                LocalFileResolution.NeedsSharedStorageAccess ->
                    notify(R.string.markdown_link_shared_storage_required)
                LocalFileResolution.Unavailable -> notify(R.string.markdown_link_file_unavailable)
            }
            is MarkdownDestination.Device -> scope.launch { obtain(target)?.let(::openLocalFile) }
            null -> Unit
        }
    }

    /** Whether the destination is a file and not a page. */
    fun isFile(raw: String): Boolean = resolveMarkdownDestination(raw).let { it != null && it !is MarkdownDestination.Web }

    fun save(raw: String) = withFile(raw) { file, name -> saveAs?.invoke(file, name) }

    fun preview(raw: String) = withFile(raw) { file, name ->
        readFilePreview(context, file, name)?.let { showPreview(raw, name, file, it) } ?: notify(R.string.link_no_preview)
    }

    private fun withFile(raw: String, act: suspend (File, String) -> Unit) {
        val target = resolveMarkdownDestination(raw)?.takeIf { it !is MarkdownDestination.Web } ?: return
        scope.launch { obtain(target)?.let { act(it, fileName(raw)) } }
    }

    fun fileName(raw: String): String = when (val target = resolveMarkdownDestination(raw)) {
        is MarkdownDestination.File -> target.target.relativePath
        is MarkdownDestination.Device -> target.link.path
        else -> raw
    }.substringAfterLast('/').substringAfterLast('\\')

    /** The file on this phone, or a copy of it. Null after the user was told why there is none. */
    private suspend fun obtain(target: MarkdownDestination): File? = when (target) {
        is MarkdownDestination.Web -> null
        is MarkdownDestination.Device -> download(target.link)
        is MarkdownDestination.File -> when (val found = resolveLocalFileTarget(context, target.target)) {
            is LocalFileResolution.Ready -> found.file
            LocalFileResolution.NotFound -> target.target.takeIf { it.root == LocalFileRoot.SANDBOX_HOME }?.let { fetchServerFile(it.relativePath) }
                ?: null.also { notify(R.string.markdown_link_file_missing) }
            LocalFileResolution.NeedsSharedStorageAccess -> null.also { notify(R.string.markdown_link_shared_storage_required) }
            LocalFileResolution.Unavailable -> null.also { notify(R.string.markdown_link_file_unavailable) }
        }
    }

    /** A file on another device becomes a cache copy first. */
    private suspend fun download(link: ShellMediaLink): File? {
        val fetch = fetchDeviceFile ?: return null.also { notify(R.string.markdown_link_file_unavailable) }
        return try {
            fetch(link) {}.file
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: MarkdownDeviceFileTooLarge) {
            null.also { notify(R.string.markdown_link_file_too_large) }
        } catch (_: Exception) {
            null.also { notify(R.string.markdown_link_file_unavailable) }
        }
    }

    private fun openLocalFile(file: File) {
        val uri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }.getOrNull()
        if (uri == null) {
            notify(R.string.markdown_link_file_unavailable)
            return
        }
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull()
        if (mime?.startsWith("image/") == true || mime?.startsWith("video/") == true) {
            showMedia(uri.toString())
            return
        }
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, mime ?: "application/octet-stream")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val launched = runCatching { context.startActivity(intent) }.isSuccess
        // Nothing on this phone opens it, but it can still be kept.
        if (!launched) saveAs?.invoke(file, file.name) ?: notify(R.string.markdown_link_no_handler)
    }
}

/**
 * Hosts [MarkdownLinkOpener] plus its in-app media viewer. The dialog lives beside the text that
 * owns the link, so closing the message dismisses its preview with it.
 */
@Composable
internal fun rememberMarkdownLinkOpener(): MarkdownLinkOpener {
    val context = LocalContext.current
    val resources = LocalResources.current
    val uriHandler = LocalUriHandler.current
    val snackbar = LocalSnackbarMessage.current
    val composition = rememberCoroutineScope()
    val media = LocalShellMarkdownMedia.current
    // A download outlives the message row: scrolling it off screen must not cancel the transfer.
    val scope = media?.scope ?: composition
    var mediaUri by remember { mutableStateOf<String?>(null) }
    var heldLink by remember { mutableStateOf<String?>(null) }
    val notify: (Int) -> Unit = { resId -> snackbar(resources.getString(resId)) }
    var shown by remember { mutableStateOf<ShownFile?>(null) }
    // The path survives while the system asks where to save.
    var saving by rememberSaveable { mutableStateOf<String?>(null) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val source = saving
        saving = null
        if (uri != null && source != null) scope.launch {
            val done = try {
                withContext(Dispatchers.IO) { File(source).inputStream().use { from -> checkNotNull(context.contentResolver.openOutputStream(uri)).use { from.copyTo(it) } } }
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            notify(if (done) R.string.markdown_link_file_downloaded else R.string.markdown_link_file_unavailable)
        }
    }
    val opener = remember(context, uriHandler, snackbar, scope, media, resources) {
        MarkdownLinkOpener(
            context = context,
            scope = scope,
            fetchDeviceFile = media?.let { loader ->
                { link: ShellMediaLink, onTransfer: () -> Unit ->
                    loader.downloadDeviceFile(link, onTransfer)
                }
            },
            openRemote = { url ->
                if (runCatching { uriHandler.openUri(url) }.isFailure) {
                    notify(R.string.markdown_link_no_handler)
                }
            },
            showMedia = { uri -> mediaUri = uri },
            notify = notify,
            hold = { heldLink = it },
            fetchServerFile = { path -> media?.downloadServerFile(path) },
            saveAs = { file, name -> saving = file.path; if (runCatching { saver.launch(name) }.isFailure) notify(R.string.markdown_link_no_handler) },
            showPreview = { link, name, file, preview ->
                when (preview) {
                    FilePreview.Media -> mediaUri = Uri.fromFile(file).toString()
                    else -> shown = ShownFile(link, name, preview)
                }
            },
        )
    }
    heldLink?.let { link ->
        if (opener.isFile(link)) FileActionsSheet(opener.fileName(link), link, { opener.preview(link) }, { opener.save(link) }, { opener.open(link) }, onDismiss = { heldLink = null })
        else LinkActionsDialog(link, onOpen = { opener.open(link) }, onDismiss = { heldLink = null })
    }
    shown?.let { file ->
        FilePreviewDialog(file.name, file.preview, onSave = { opener.save(file.link) }, onOpen = { opener.open(file.link) }, onDismiss = { shown = null })
    }
    val openedMedia = mediaUri
    if (openedMedia != null) {
        Dialog(
            onDismissRequest = { mediaUri = null },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
        ) {
            DialogSnackbarHost {
                val dialogNotify = LocalSnackbarMessage.current
                Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
                    FullScreenMediaViewer(
                        urls = listOf(openedMedia),
                        initialIndex = 0,
                        pdfPages = emptyList(),
                        onClose = { mediaUri = null },
                        onNavigate = {},
                        onMessage = dialogNotify,
                    )
                }
            }
        }
    }
    return opener
}

private class ShownFile(val link: String, val name: String, val preview: FilePreview)
