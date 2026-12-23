package com.newoether.agora.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeveloperBoard
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.api.HardwareAcceleration
import com.newoether.agora.api.local.QualcommLibrary
import com.newoether.agora.api.local.socModel
import com.newoether.agora.util.DebugLog
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Lets the user import Qualcomm's library, which NOIR may not contain. */
@Composable
internal fun SnapdragonNpu(onChanged: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val folder = remember { QualcommLibrary.folder(context) }
    var state by remember { mutableStateOf(QualcommLibrary.state(folder)) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }
    var unknown by remember { mutableStateOf<QualcommLibrary.Candidate?>(null) }
    DisposableEffect(Unit) { onDispose { unknown?.file?.delete() } }

    fun work(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        scope.launch {
            try {
                withContext(Dispatchers.IO) { block() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                DebugLog.e("QualcommLibrary", "Could not change the NPU library", failure)
                error = R.string.npu_failed
            } finally {
                state = QualcommLibrary.state(folder)
                busy = false
                onChanged()
            }
        }
    }
    suspend fun install(candidate: QualcommLibrary.Candidate) {
        try {
            candidate.install(folder, socModel())
            HardwareAcceleration.forgetNpuCrashes()
        } finally {
            candidate.file.delete()
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) work {
            val copy = File.createTempFile("npu-library", ".tmp", context.cacheDir)
            try {
                val candidate = context.contentResolver.openInputStream(uri)?.use { QualcommLibrary.read(it, copy) }
                when {
                    candidate == null -> { copy.delete(); error = R.string.npu_bad }
                    candidate.official -> install(candidate)
                    else -> unknown = candidate
                }
            } catch (failure: Exception) {
                copy.delete()
                throw failure
            }
        }
    }
    SnapdragonNpuGroup(
        state, busy, error?.let { stringResource(it) },
        onImport = { picker.launch(arrayOf("*/*")) },
        onRemove = { work { if (!folder.deleteRecursively()) error("Could not delete the library") } },
    )
    unknown?.let { candidate ->
        UnknownNpuFile(
            onCancel = { candidate.file.delete(); unknown = null },
            onImport = { unknown = null; work { install(candidate) } },
        )
    }
}

@Composable
internal fun SnapdragonNpuGroup(
    state: QualcommLibrary.State,
    busy: Boolean,
    error: String?,
    onImport: () -> Unit,
    onRemove: () -> Unit,
) {
    var setup by rememberSaveable { mutableStateOf(false) }
    SettingsGroup(
        title = "Snapdragon NPU",
        items = buildList {
            add {
                SettingsItem(
                    modifier = Modifier.clickable(enabled = !busy) { setup = true },
                    headlineContent = {
                        Text(stringResource(if (state == QualcommLibrary.State.NONE) R.string.npu_setup else R.string.npu_installed))
                    },
                    supportingContent = {
                        Text(error ?: when (state) {
                            QualcommLibrary.State.NONE -> stringResource(R.string.npu_needed)
                            QualcommLibrary.State.OFFICIAL -> "Qualcomm QNN ${QualcommLibrary.VERSION}"
                            QualcommLibrary.State.OTHER -> stringResource(R.string.npu_other, QualcommLibrary.VERSION)
                        })
                    },
                    leadingContent = {
                        if (busy) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                        else if (error != null || state == QualcommLibrary.State.OTHER) {
                            Icon(Icons.Rounded.Warning, null, tint = MaterialTheme.colorScheme.error)
                        } else Icon(Icons.Rounded.DeveloperBoard, null, tint = MaterialTheme.colorScheme.primary)
                    },
                    trailingContent = if (state == QualcommLibrary.State.NONE) null else {
                        { TextButton(onClick = onRemove, enabled = !busy) { Text(stringResource(R.string.remove)) } }
                    },
                )
            }
        },
    )
    if (setup) NpuSetup(onImport = { setup = false; onImport() }, onDismiss = { setup = false })
}

@Composable
private fun NpuSetup(onImport: () -> Unit, onDismiss: () -> Unit) {
    val links = LocalUriHandler.current
    var accepted by rememberSaveable { mutableStateOf(false) }
    fun open(url: String) { runCatching { links.openUri(url) } }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Snapdragon NPU") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.npu_info))
                TextButton(onClick = { open(QualcommLibrary.LICENSE_URL) }) { Text(stringResource(R.string.npu_license)) }
                Row(
                    Modifier.fillMaxWidth().toggleable(accepted, role = Role.Checkbox) { accepted = it },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(accepted, onCheckedChange = null)
                    Text(stringResource(R.string.npu_accept))
                }
                TextButton(onClick = { open(QualcommLibrary.DOWNLOAD_URL) }, enabled = accepted) {
                    Text(stringResource(R.string.npu_download))
                }
            }
        },
        confirmButton = { TextButton(onClick = onImport) { Text(stringResource(R.string.npu_import)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun UnknownNpuFile(onCancel: () -> Unit, onImport: () -> Unit) = AlertDialog(
    onDismissRequest = onCancel,
    icon = { Icon(Icons.Rounded.Warning, null, tint = MaterialTheme.colorScheme.error) },
    title = { Text(stringResource(R.string.npu_unknown_title)) },
    text = { Text(stringResource(R.string.npu_unknown, QualcommLibrary.VERSION), Modifier.verticalScroll(rememberScrollState())) },
    confirmButton = { TextButton(onClick = onImport) { Text(stringResource(R.string.npu_import_anyway)) } },
    dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
)
