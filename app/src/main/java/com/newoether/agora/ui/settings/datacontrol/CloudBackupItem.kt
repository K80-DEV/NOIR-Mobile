package com.newoether.agora.ui.settings.datacontrol

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.data.cloud.CloudBackup
import com.newoether.agora.data.cloud.CloudProblem
import com.newoether.agora.data.cloud.CloudState
import com.newoether.agora.ui.settings.SettingsItem

internal fun cloudProblemText(context: Context, state: CloudState): String? = when (state.problem) {
    null -> null
    CloudProblem.ADDRESS -> context.getString(R.string.cloud_problem_address)
    CloudProblem.NO_NEXTCLOUD -> context.getString(R.string.cloud_problem_none)
    CloudProblem.LOGIN -> context.getString(R.string.cloud_problem_login)
    CloudProblem.SPACE -> context.getString(R.string.cloud_problem_space)
    CloudProblem.UNREACHABLE -> context.getString(R.string.cloud_problem_unreachable)
    CloudProblem.NOT_ENCRYPTED -> context.getString(R.string.cloud_problem_open)
    CloudProblem.OTHER -> context.getString(R.string.cloud_problem_other, state.problemStatus)
}

/** If encryption is on, only the newest backup is still from before. The next one is sent, so there is nothing to do. */
internal fun CloudState.whenEncrypted(encrypted: Boolean): CloudState =
    if (encrypted && problem == CloudProblem.NOT_ENCRYPTED) copy(problem = null) else this

/** Copies of the automatic backups in the user's Nextcloud. */
@Composable
internal fun CloudBackupItem(cloud: CloudBackup, encrypted: Boolean, onDisconnect: () -> Unit) {
    val context = LocalContext.current
    val reported by cloud.state.collectAsState()
    val state = reported.whenEncrypted(encrypted)
    var opened by rememberSaveable { mutableStateOf(false) }
    val status = when {
        state.sending != null -> stringResource(R.string.cloud_sending, state.sending!!)
        !state.connected -> stringResource(R.string.cloud_desc)
        state.problem != null -> cloudProblemText(context, state).orEmpty()
        state.lastAt > 0 -> stringResource(R.string.cloud_last, DateUtils.getRelativeTimeSpanString(state.lastAt).toString())
        else -> stringResource(R.string.cloud_waiting)
    }
    SettingsItem(
        headlineContent = { Text(stringResource(R.string.cloud_title)) },
        supportingContent = {
            Text(status, color = if (state.connected && state.problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
        },
        leadingContent = { Icon(Icons.Rounded.CloudUpload, null, tint = MaterialTheme.colorScheme.primary) },
        modifier = Modifier.clickable { opened = true },
    )
    val seen = state.certificate
    when {
        !opened -> Unit
        state.connected -> ConnectedDialog(state, status, cloud, { opened = false }) { opened = false; onDisconnect() }
        seen != null -> NoirCertificateDialog(seen, changed = false, onDismiss = cloud::cancelConnecting) { cloud.connect(seen.address, seen) }
        else -> ConnectDialog(state, encrypted, cloud) { cloud.cancelConnecting(); opened = false }
    }
}

@Composable
private fun ConnectDialog(state: CloudState, encrypted: Boolean, cloud: CloudBackup, onClose: () -> Unit) {
    val context = LocalContext.current
    var address by rememberSaveable { mutableStateOf("") }
    val page = state.page
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.cloud_title), fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.cloud_info))
                if (!encrypted) {
                    Text(stringResource(R.string.cloud_problem_open), color = MaterialTheme.colorScheme.error)
                } else {
                    OutlinedTextField(
                        address, { address = it }, label = { Text(stringResource(R.string.cloud_address)) }, placeholder = { Text("cloud.example.org") },
                        enabled = !state.busy, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
                    )
                    Text(stringResource(R.string.cloud_user_hint), style = MaterialTheme.typography.bodySmall)
                }
                if (page != null) Text(stringResource(R.string.cloud_agree))
                cloudProblemText(context, state)?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            if (page != null) {
                TextButton({ runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page))) } }) { Text(stringResource(R.string.cloud_open)) }
            } else {
                TextButton({ cloud.connect(address) }, enabled = encrypted && !state.busy && address.isNotBlank()) { Text(stringResource(R.string.cloud_connect)) }
            }
        },
        dismissButton = { TextButton(onClose) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun ConnectedDialog(state: CloudState, status: String, cloud: CloudBackup, onClose: () -> Unit, onDisconnect: () -> Unit) {
    var leaving by remember { mutableStateOf(false) }
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = onClose,
        title = { Text(stringResource(R.string.cloud_title), fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (leaving) {
                    Text(stringResource(R.string.cloud_leave))
                    return@Column
                }
                Text(stringResource(R.string.cloud_who, state.address, state.login, state.folder))
                Text(status, color = if (state.problem != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                state.sending?.let { LinearProgressIndicator({ it / 100f }, Modifier.fillMaxWidth()) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.cloud_wifi), Modifier.weight(1f))
                    Switch(state.wifiOnly, { cloud.change(wifiOnly = it) })
                }
                Text(stringResource(R.string.cloud_keep))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(3, 7, 14, 30).forEach { n -> FilterChip(state.keep == n, { cloud.change(keep = n) }, { Text("$n") }) }
                }
                Text(stringResource(R.string.cloud_restore), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            if (leaving) TextButton(onDisconnect) { Text(stringResource(R.string.cloud_disconnect)) }
            else TextButton(onClose) { Text(stringResource(R.string.ok)) }
        },
        dismissButton = {
            if (leaving) TextButton({ leaving = false }) { Text(stringResource(R.string.cancel)) }
            else TextButton({ leaving = true }) { Text(stringResource(R.string.cloud_disconnect)) }
        },
    )
}
