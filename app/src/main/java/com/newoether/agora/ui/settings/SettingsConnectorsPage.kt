package com.newoether.agora.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Mail
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Work
import androidx.compose.material3.Button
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.connectors.Connector
import com.newoether.agora.connectors.ConnectorEntry
import com.newoether.agora.connectors.ConnectorException
import com.newoether.agora.connectors.ConnectorStatus
import com.newoether.agora.connectors.ConnectorToolProvider
import com.newoether.agora.connectors.Connectors
import com.newoether.agora.sync.noir.NoirSyncApi
import com.newoether.agora.ui.components.SecretVisibilityToggle
import com.newoether.agora.ui.components.rememberSecretVisible
import com.newoether.agora.ui.components.secretVisualTransformation
import com.newoether.agora.ui.motion.MotionAwareCircularProgressIndicator

private fun Connector.icon() = when (this) {
    Connector.GITHUB -> Icons.Rounded.Code
    Connector.GOOGLE -> Icons.Rounded.Mail
    Connector.MICROSOFT -> Icons.Rounded.Work
    Connector.HOME_ASSISTANT -> Icons.Rounded.Home
    Connector.NEXTCLOUD -> Icons.Rounded.Cloud
    Connector.OPNSENSE -> Icons.Rounded.Security
}

private fun Connector.help() = when (this) {
    Connector.GITHUB -> R.string.connector_help_github
    Connector.GOOGLE -> R.string.connector_help_google
    Connector.MICROSOFT -> R.string.connector_help_microsoft
    Connector.HOME_ASSISTANT -> R.string.connector_help_ha
    Connector.NEXTCLOUD -> R.string.connector_help_nextcloud
    Connector.OPNSENSE -> R.string.connector_help_opnsense
}

/** What [ConnectorEntry.user] holds, or null if the service needs none. */
private fun Connector.userLabel() = when (this) {
    Connector.NEXTCLOUD -> R.string.connector_user
    Connector.OPNSENSE -> R.string.connector_key
    Connector.GOOGLE, Connector.MICROSOFT -> R.string.connector_client_id
    Connector.GITHUB, Connector.HOME_ASSISTANT -> null
}

private fun Connector.secretLabel() = when (this) {
    Connector.GITHUB, Connector.HOME_ASSISTANT -> R.string.connector_token
    Connector.NEXTCLOUD -> R.string.connector_app_password
    Connector.OPNSENSE -> R.string.connector_secret
    Connector.GOOGLE -> R.string.connector_client_secret
    Connector.MICROSOFT -> null
}

/** The services the assistant can read from. A row opens the page of one service. */
@Composable
internal fun SettingsConnectorsPage(connectors: Connectors, onBack: () -> Unit) {
    val entries by connectors.entries.collectAsState()
    var opened by rememberSaveable { mutableStateOf<Connector?>(null) }
    opened?.let { connector ->
        ConnectorPage(connectors, connector) { opened = null }
        return
    }
    CollapsingSettingsScaffold(title = stringResource(R.string.settings_connectors), onBack = onBack, scrollState = rememberSettingsScrollState()) {
        SettingsGroupColumn {
            SettingsGroup(
                title = stringResource(R.string.settings_connectors),
                items = Connector.entries.map { connector ->
                    @Composable {
                        val entry = entries[connector]
                        SettingsItem(
                            headlineContent = { Text(connector.title) },
                            supportingContent = {
                                Text(
                                    when {
                                        entry == null -> stringResource(R.string.connector_off)
                                        !entry.enabled -> stringResource(R.string.connector_paused)
                                        else -> entry.account.ifBlank { stringResource(R.string.connector_browser_done) }
                                    },
                                )
                            },
                            leadingContent = { Icon(connector.icon(), null, tint = MaterialTheme.colorScheme.primary) },
                            trailingContent = if (entry == null) null else ({
                                Switch(checked = entry.enabled, onCheckedChange = { connectors.setEnabled(connector, it) })
                            }),
                            modifier = Modifier.clickable { opened = connector },
                        )
                    }
                },
            )
            Text(
                stringResource(R.string.connector_intro),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
        }
    }
}

@Composable
internal fun ConnectorPage(connectors: Connectors, connector: Connector, onBack: () -> Unit) {
    val entries by connectors.entries.collectAsState()
    val states by connectors.status.collectAsState()
    val entry = entries[connector]
    val status = states[connector] ?: ConnectorStatus()
    var address by rememberSaveable(connector) { mutableStateOf(entry?.address.orEmpty()) }
    var user by rememberSaveable(connector) { mutableStateOf(entry?.user.orEmpty()) }
    // Not saveable: a secret should not end up in the saved state of the screen.
    var secret by remember(connector, entry) { mutableStateOf("") }
    val draft = ConnectorEntry(address = address, user = user, secret = secret)
    val complete = (!connector.needsAddress || address.isNotBlank()) &&
        (connector.userLabel() == null || user.isNotBlank()) &&
        // Google gives some clients no secret.
        (connector.secretLabel() == null || connector == Connector.GOOGLE || secret.isNotBlank() || entry != null)

    BackHandler(onBack = onBack)
    CollapsingSettingsScaffold(title = connector.title, onBack = onBack, scrollState = rememberSettingsScrollState()) {
        SettingsGroupColumn {
            SettingsGroup(
                title = entry?.account?.ifBlank { stringResource(R.string.connector_browser_done) } ?: stringResource(R.string.connector_off),
                items = buildList {
                    if (entry != null) add {
                        SettingsItem(
                            headlineContent = { Text(stringResource(R.string.connector_use)) },
                            leadingContent = { Icon(connector.icon(), null, tint = MaterialTheme.colorScheme.primary) },
                            trailingContent = { Switch(entry.enabled, { connectors.setEnabled(connector, it) }) },
                            modifier = Modifier.clickable { connectors.setEnabled(connector, !entry.enabled) },
                        )
                    }
                    add {
                        Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(stringResource(connector.help()), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (connector.needsAddress) {
                                ConnectorField(R.string.connector_address, address, { address = it }, !status.busy, placeholder = "https://192.168.1.10")
                            }
                            connector.userLabel()?.let { ConnectorField(it, user, { typed -> user = typed }, !status.busy) }
                            connector.secretLabel()?.let {
                                ConnectorField(it, secret, { typed -> secret = typed }, !status.busy, hidden = true,
                                    placeholder = if (entry?.secret.isNullOrEmpty()) null else stringResource(R.string.connector_secret_kept))
                            }
                            StatusText(status)
                            Row(Modifier.fillMaxWidth(), Arrangement.End, Alignment.CenterVertically) {
                                if (status.busy) {
                                    MotionAwareCircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                                    TextButton({ connectors.cancel(connector) }) { Text(stringResource(R.string.cancel)) }
                                } else {
                                    if (entry != null) TextButton({ connectors.disconnect(connector) }) {
                                        Text(stringResource(R.string.connector_disconnect), color = MaterialTheme.colorScheme.error)
                                    }
                                    val question = status.certificate
                                    Button({ connectors.connect(connector, draft, question) }, enabled = complete) {
                                        Text(stringResource(when {
                                            question != null -> R.string.connector_trust
                                            entry != null -> R.string.connector_check
                                            else -> R.string.connector_connect
                                        }))
                                    }
                                }
                            }
                        }
                    }
                },
            )
            SettingsGroup(
                title = stringResource(R.string.connector_tools),
                items = ConnectorToolProvider.TOOLS.getValue(connector).map { tool ->
                    @Composable {
                        SettingsItem(
                            headlineContent = { Text(tool.function.name) },
                            supportingContent = { Text(tool.function.description) },
                        )
                    }
                },
            )
        }
    }
}

@Composable
private fun StatusText(status: ConnectorStatus) {
    val failure = status.failure
    when {
        status.certificate != null -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.connector_certificate), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
            SelectionContainer {
                Text(NoirSyncApi.fingerprint(status.certificate.encoded), fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            }
        }
        status.code != null -> SelectionContainer {
            Text(stringResource(R.string.connector_code, status.code), style = MaterialTheme.typography.titleMedium)
        }
        status.busy -> Text(stringResource(R.string.connector_waiting), style = MaterialTheme.typography.bodyMedium)
        failure != null -> Column {
            Text(
                stringResource(when (failure) {
                    ConnectorException.Kind.ADDRESS -> R.string.connector_failed_address
                    ConnectorException.Kind.REFUSED -> R.string.connector_failed_refused
                    ConnectorException.Kind.UNREACHABLE -> R.string.connector_failed_unreachable
                    ConnectorException.Kind.OTHER -> R.string.connector_failed_other
                }),
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
            )
            if (status.detail.isNotBlank()) {
                Text(status.detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ConnectorField(label: Int, value: String, onChange: (String) -> Unit, enabled: Boolean, hidden: Boolean = false, placeholder: String? = null) {
    var visible by rememberSecretVisible()
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        enabled = enabled,
        label = { Text(stringResource(label)) },
        placeholder = placeholder?.let { { Text(it) } },
        singleLine = true,
        visualTransformation = if (hidden) secretVisualTransformation(visible) else VisualTransformation.None,
        trailingIcon = if (hidden) ({ SecretVisibilityToggle(visible) { visible = !visible } }) else null,
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = if (hidden) KeyboardType.Password else if (label == R.string.connector_address) KeyboardType.Uri else KeyboardType.Text,
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    )
}
