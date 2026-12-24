package com.newoether.agora.ui.settings.datacontrol

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.sync.noir.NoirSecrets
import com.newoether.agora.ui.components.SecretVisibilityToggle
import com.newoether.agora.ui.components.rememberSecretVisible
import com.newoether.agora.ui.components.secretVisualTransformation
import com.newoether.agora.ui.settings.SettingsGroup

/** API keys and connections. The password is asked for each time this is turned on. */
@Composable
internal fun NoirSecretsOptions(secrets: NoirSecrets, enabled: Boolean, onPassword: (String) -> Unit, onOff: () -> Unit) {
    val state by secrets.state.collectAsState()
    var asking by remember { mutableStateOf(false) }
    if (asking) NoirSecretsDialog({ asking = false }) {
        asking = false
        onPassword(it)
    }
    SettingsGroup(title = stringResource(R.string.noir_keys_title), items = buildList {
        add {
            NoirSwitch(Icons.Rounded.Key, R.string.noir_keys_sync, R.string.noir_keys_sync_info, state.on, enabled) {
                if (it) asking = true else onOff()
            }
        }
        if (state.needsPassword) add {
            NoirAction(Icons.Rounded.LockOpen, R.string.noir_keys_again, stringResource(R.string.noir_keys_again_info), enabled) { asking = true }
        }
    })
    if (state.locked.isNotEmpty()) NoirNote(stringResource(R.string.noir_keys_locked, state.locked.joinToString()))
    state.refused.forEach { (name, reason) -> NoirNote(stringResource(R.string.noir_keys_refused, name, reason)) }
}

@Composable
private fun NoirSecretsDialog(onDismiss: () -> Unit, onPassword: (String) -> Unit) {
    var password by remember { mutableStateOf("") }
    var visible by rememberSecretVisible()
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.noir_keys_sync)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.noir_keys_ask))
                NoirField(password, { password = it }, R.string.noir_sync_password, true, KeyboardType.Password,
                    secretVisualTransformation(visible)) {
                    SecretVisibilityToggle(visible) { visible = !visible }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onPassword(password) }, enabled = password.isNotEmpty()) { Text(stringResource(R.string.noir_keys_start)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
