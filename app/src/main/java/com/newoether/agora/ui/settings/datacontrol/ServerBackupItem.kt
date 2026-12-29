package com.newoether.agora.ui.settings.datacontrol

import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.data.cloud.ServerBackup
import com.newoether.agora.data.cloud.ServerBackupState
import com.newoether.agora.data.cloud.ServerProblem
import com.newoether.agora.sync.noir.NoirStoredBackup
import com.newoether.agora.ui.settings.SettingsItem
import com.newoether.agora.viewmodel.ChatViewModel

@StringRes
internal fun serverProblemText(problem: ServerProblem): Int = when (problem) {
    ServerProblem.LOGIN -> R.string.server_backup_login
    ServerProblem.OLD_SERVER -> R.string.server_backup_old
    ServerProblem.OFF -> R.string.server_backup_off
    ServerProblem.SPACE -> R.string.server_backup_space
    ServerProblem.PHONE_SPACE -> R.string.server_backup_phone_space
    ServerProblem.UNREACHABLE -> R.string.server_backup_unreachable
    ServerProblem.NOT_ENCRYPTED -> R.string.cloud_problem_open
    ServerProblem.NOT_MADE -> R.string.server_backup_not_made
    ServerProblem.OTHER -> R.string.server_backup_other
}

/** Copies of the backups on the user's NOIR server. */
@Composable
internal fun ServerBackupItem(viewModel: ChatViewModel, automatic: Boolean) {
    val server = viewModel.dataControl.server
    val state by server.state.collectAsState()
    val encrypted by viewModel.importExport.backupsEncrypted.collectAsState(false)
    var opened by rememberSaveable { mutableStateOf(false) }
    val problem = state.problem.takeIf { state.on }
    SettingsItem(
        headlineContent = { Text(stringResource(R.string.server_backup_title)) },
        supportingContent = {
            Text(
                statusText(state) ?: stringResource(R.string.server_backup_desc),
                color = if (problem != null && !state.busy) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        leadingContent = { Icon(Icons.Rounded.Dns, null, tint = MaterialTheme.colorScheme.primary) },
        modifier = Modifier.clickable { opened = true },
    )
    if (opened) {
        LaunchedEffect(Unit) { server.refresh() }
        ServerBackupDialog(state, server, automatic, encrypted, viewModel.dataControl::backUpToServer, onRestore = { item ->
            server.fetch(item) { uri ->
                opened = false
                viewModel.importExport.previewImport(uri)
            }
        }) { opened = false }
    }
}

/** Null if there is nothing to tell. */
@Composable
private fun statusText(state: ServerBackupState): String? = when {
    state.making -> stringResource(R.string.server_backup_making)
    state.sending != null -> stringResource(R.string.cloud_sending, state.sending)
    state.fetching != null -> stringResource(R.string.server_backup_fetching, state.fetching)
    state.problem != null && state.on -> stringResource(serverProblemText(state.problem))
    state.lastAt > 0 -> stringResource(R.string.cloud_last, DateUtils.getRelativeTimeSpanString(state.lastAt).toString())
    state.on -> stringResource(R.string.cloud_waiting)
    else -> null
}

@Composable
private fun ServerBackupDialog(
    state: ServerBackupState, server: ServerBackup, automatic: Boolean, encrypted: Boolean,
    onBackUp: () -> Unit, onRestore: (NoirStoredBackup) -> Unit, onClose: () -> Unit,
) {
    val context = LocalContext.current
    var deleting by remember { mutableStateOf<NoirStoredBackup?>(null) }
    val doomed = deleting
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.server_backup_title), fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (doomed != null) {
                    Text(doomed.about(context))
                    Text(stringResource(R.string.server_backup_delete_ask))
                    return@Column
                }
                Text(stringResource(R.string.server_backup_info))
                if (!encrypted) Text(stringResource(R.string.cloud_problem_open), color = MaterialTheme.colorScheme.error)
                val problem = state.problem
                if (problem != null && !state.busy) Text(stringResource(serverProblemText(problem)), color = MaterialTheme.colorScheme.error)
                else statusText(state)?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                val percent = state.sending ?: state.fetching
                if (percent != null) LinearProgressIndicator({ percent / 100f }, Modifier.fillMaxWidth())
                else if (state.making) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (problem != ServerProblem.LOGIN && problem != ServerProblem.OLD_SERVER) {
                    Choices(state, server, automatic, encrypted)
                    if (!state.busy) TextButton(onBackUp, enabled = encrypted) { Text(stringResource(R.string.server_backup_now)) }
                }
                state.items?.let { items ->
                    Text(
                        if (items.isEmpty()) stringResource(R.string.server_backup_none)
                        else stringResource(R.string.server_backup_used, Formatter.formatShortFileSize(context, state.used), Formatter.formatShortFileSize(context, state.limit)),
                        style = MaterialTheme.typography.titleSmall,
                    )
                    items.forEach { item ->
                        Column {
                            Text(item.about(context), style = MaterialTheme.typography.bodyMedium)
                            Row {
                                TextButton({ onRestore(item) }, enabled = !state.busy) { Text(stringResource(R.string.server_backup_restore)) }
                                TextButton({ deleting = item }, enabled = !state.busy) { Text(stringResource(R.string.delete)) }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (doomed != null) TextButton({ deleting = null; server.delete(doomed) }) { Text(stringResource(R.string.delete)) }
            else TextButton(onClose) { Text(stringResource(R.string.ok)) }
        },
        dismissButton = {
            if (doomed != null) TextButton({ deleting = null }) { Text(stringResource(R.string.cancel)) }
            else if (state.busy) TextButton(server::cancel) { Text(stringResource(R.string.cancel)) }
        },
    )
}

@Composable
private fun Choices(state: ServerBackupState, server: ServerBackup, automatic: Boolean, encrypted: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.server_backup_auto), Modifier.weight(1f))
        Switch(state.on, server::turn, enabled = state.on || encrypted)
    }
    if (!state.on) return
    if (!automatic) Text(stringResource(R.string.server_backup_auto_off), color = MaterialTheme.colorScheme.error)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.cloud_wifi), Modifier.weight(1f))
        Switch(state.wifiOnly, { server.change(wifiOnly = it) })
    }
    Text(stringResource(R.string.cloud_keep))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(3, 7, 14, 30).forEach { n -> FilterChip(state.keep == n, { server.change(keep = n) }, { Text("$n") }) }
    }
}

private fun NoirStoredBackup.about(context: android.content.Context): String =
    folder + "\n" + DateUtils.formatDateTime(context, at * 1000, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_YEAR) +
        " · " + Formatter.formatShortFileSize(context, size)
