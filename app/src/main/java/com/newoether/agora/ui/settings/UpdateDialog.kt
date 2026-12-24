package com.newoether.agora.ui.settings

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.newoether.agora.AgoraApplication
import com.newoether.agora.R
import com.newoether.agora.SELF_UPDATE_SUPPORTED
import com.newoether.agora.update.UpdateMethod
import com.newoether.agora.update.UpdateStep
import com.newoether.agora.util.UpdateInfo

/** A new version: what is in it, and installing it in the way the user chose. */
@Composable
internal fun UpdateDialog(info: UpdateInfo, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val container = remember { (context.applicationContext as AgoraApplication).requireContainer() }
    val settings by container.updatePreferences.settings.collectAsState()
    val installs = SELF_UPDATE_SUPPORTED && info.apk != null && settings.method != UpdateMethod.BROWSER
    val step = if (installs) container.appUpdater.step.collectAsState().value else null
    UpdateDialogContent(
        info, installs, step,
        onInstall = { container.appUpdater.start(info, it) },
        onView = {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(info.url)))
            onDismiss()
        },
        onDismiss = { container.appUpdater.dismiss(); onDismiss() },
    )
}

@Composable
internal fun UpdateDialogContent(
    info: UpdateInfo,
    installs: Boolean,
    step: UpdateStep?,
    onInstall: (withBackup: Boolean) -> Unit,
    onView: () -> Unit,
    onDismiss: () -> Unit,
) {
    var withBackup by rememberSaveable { mutableStateOf(true) }
    val running = step != null && step !is UpdateStep.Failed
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Download, null, modifier = Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary) },
        title = { Text(stringResource(R.string.about_update_available, info.version), fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Column(modifier = Modifier.weight(1f, fill = false).heightIn(max = 300.dp).verticalScroll(rememberScrollState())) {
                    Text(
                        stringResource(R.string.about_available_body),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    if (info.body.isNotBlank()) ReleaseNotes(info.body)
                }
                when {
                    step != null -> StepRow(step)
                    installs -> Row(
                        Modifier.fillMaxWidth().padding(top = 12.dp).clickable { withBackup = !withBackup },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = withBackup, onCheckedChange = { withBackup = it })
                        Text(stringResource(R.string.noir_update_backup_first))
                    }
                }
            }
        },
        confirmButton = {
            if (installs) TextButton(enabled = !running, onClick = { onInstall(withBackup) }) {
                Text(stringResource(R.string.noir_update_install))
            } else TextButton(onClick = onView) { Text(stringResource(R.string.about_view_release)) }
        },
        dismissButton = {
            Row {
                if (installs && !running) TextButton(onClick = onView) { Text(stringResource(R.string.about_view_release)) }
                TextButton(onClick = onDismiss) { Text(stringResource(if (running) R.string.noir_update_hide else R.string.about_later)) }
            }
        },
    )
}

@Composable
private fun StepRow(step: UpdateStep) {
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        val failed = step is UpdateStep.Failed
        Text(
            when (step) {
                is UpdateStep.Download -> stringResource(R.string.noir_update_step_download, (step.progress * 100).toInt())
                UpdateStep.Backup -> stringResource(R.string.noir_update_step_backup)
                UpdateStep.Install -> stringResource(R.string.noir_update_step_install)
                UpdateStep.Confirm -> stringResource(R.string.noir_update_step_confirm)
                is UpdateStep.Failed -> step.reason
            },
            color = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
        if (step is UpdateStep.Download) LinearProgressIndicator(
            progress = { step.progress }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        )
    }
}

/** Lightweight markdown: '## ' is a section label, '- ' a bullet, everything else a paragraph. */
@Composable
private fun ReleaseNotes(body: String) {
    Column(Modifier.padding(top = 8.dp)) {
        body.lines().forEach { line ->
            when {
                line.startsWith("## ") -> Text(
                    text = line.removePrefix("## "),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(top = 14.dp, bottom = 2.dp),
                )
                line.isBlank() -> Spacer(Modifier.height(4.dp))
                else -> Text(
                    text = if (line.startsWith("- ")) "•  ${line.removePrefix("- ")}" else line,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 3.dp),
                )
            }
        }
    }
}
