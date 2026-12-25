package com.newoether.agora.ui.settings.datacontrol

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.EnhancedEncryption
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.ui.components.SecretVisibilityToggle
import com.newoether.agora.ui.components.rememberSecretVisible
import com.newoether.agora.ui.components.secretVisualTransformation
import com.newoether.agora.ui.settings.SettingsItem
import com.newoether.agora.viewmodel.ImportExportManager

private const val SHORTEST = 8

/** A new password, typed twice. It is not kept when the phone ends the app. */
internal class NewBackupPassword {
    var first by mutableStateOf("")
    var second by mutableStateOf("")
    val usable get() = first.length >= SHORTEST && first == second
}

@Composable
internal fun NewBackupPasswordFields(password: NewBackupPassword) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        PasswordField(password.first, { password.first = it }, R.string.backup_password,
            if (password.first.isNotEmpty() && password.first.length < SHORTEST) stringResource(R.string.backup_password_short, SHORTEST) else null)
        PasswordField(password.second, { password.second = it }, R.string.backup_password_again,
            if (password.second.isNotEmpty() && password.first != password.second) stringResource(R.string.backup_password_different) else null)
        Text(stringResource(R.string.backup_password_warning), style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun PasswordField(value: String, onChange: (String) -> Unit, label: Int, problem: String?) {
    var visible by rememberSecretVisible()
    OutlinedTextField(
        value, onChange, Modifier.fillMaxWidth(), label = { Text(stringResource(label)) }, singleLine = true,
        isError = problem != null, supportingText = problem?.let { { Text(it) } },
        visualTransformation = secretVisualTransformation(visible),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password),
        trailingIcon = { SecretVisibilityToggle(visible) { visible = !visible } },
    )
}

/** Asks for the password of a backup that is being opened. */
@Composable
internal fun ImportPasswordDialog(manager: ImportExportManager) {
    val request by manager.passwordRequest.collectAsState()
    val asked = request ?: return
    var password by remember(asked.uri) { mutableStateOf("") }
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = manager::clearImportState,
        title = { Text(stringResource(R.string.backup_password_needed), fontWeight = FontWeight.Bold) },
        text = {
            PasswordField(password, { password = it }, R.string.backup_password,
                if (asked.wrong) stringResource(R.string.backup_password_wrong) else null)
        },
        confirmButton = {
            TextButton({ manager.previewImport(asked.uri, password) }, enabled = password.isNotEmpty()) {
                Text(stringResource(R.string.backup_password_open))
            }
        },
        dismissButton = { TextButton(manager::clearImportState) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun AutoBackupPasswordItem(manager: ImportExportManager) {
    val encrypted by manager.backupsEncrypted.collectAsState(false)
    var asking by remember { mutableStateOf(false) }
    val change = { on: Boolean -> if (on) asking = true else manager.setBackupPassword(null) }
    SettingsItem(
        headlineContent = { Text(stringResource(R.string.backup_password_auto)) },
        supportingContent = { Text(stringResource(if (encrypted) R.string.backup_password_auto_on else R.string.backup_password_auto_off)) },
        leadingContent = { Icon(Icons.Rounded.EnhancedEncryption, null, tint = MaterialTheme.colorScheme.primary) },
        trailingContent = { Switch(encrypted, change) },
        modifier = Modifier.clickable { asking = true },      // also sets another password
    )
    if (!asking) return
    val password = remember { NewBackupPassword() }
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = { asking = false },
        title = { Text(stringResource(R.string.backup_password_auto), fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                NewBackupPasswordFields(password)
                Text(stringResource(R.string.backup_password_auto_info), style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = {
            TextButton({ asking = false; manager.setBackupPassword(password.first) }, enabled = password.usable) { Text(stringResource(R.string.ok)) }
        },
        dismissButton = { TextButton({ asking = false }) { Text(stringResource(R.string.cancel)) } },
    )
}
