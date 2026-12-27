package com.newoether.agora.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.connectors.ActionKind
import com.newoether.agora.connectors.ConnectorEntry
import com.newoether.agora.connectors.ConnectorException
import com.newoether.agora.connectors.ConnectorPermissions
import com.newoether.agora.connectors.ConnectorService
import com.newoether.agora.connectors.ConnectorStatus
import com.newoether.agora.connectors.ConnectorToolProvider.Companion.label
import com.newoether.agora.connectors.Connectors
import com.newoether.agora.connectors.MailProvider
import com.newoether.agora.connectors.ServiceInfo
import com.newoether.agora.sync.noir.NoirSyncApi
import com.newoether.agora.ui.components.AgoraDropdownMenu
import com.newoether.agora.ui.components.AgoraDropdownMenuItem
import com.newoether.agora.ui.components.SecretVisibilityToggle
import com.newoether.agora.ui.components.rememberSecretVisible
import com.newoether.agora.ui.components.secretVisualTransformation
import com.newoether.agora.ui.motion.MotionAwareCircularProgressIndicator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val MODES = listOf(
    ConnectorPermissions.ALLOW to R.string.connector_mode_allow, ConnectorPermissions.ASK to R.string.connector_mode_ask,
    ConnectorPermissions.OFF to R.string.connector_mode_off,
)
private val AREA_MODES = listOf(
    "" to R.string.connector_area_same, ConnectorPermissions.ASK to R.string.connector_area_ask,
    ConnectorPermissions.READ to R.string.connector_area_read, ConnectorPermissions.OFF to R.string.connector_mode_off,
)

/** One connection, or the form for a new one with the name [id]. */
@Composable
internal fun ConnectorPage(connectors: Connectors, id: String, service: String, onBack: () -> Unit) {
    val entries by connectors.entries.collectAsState()
    val entry = entries[id]
    val about = connectors.catalogue.services[service]
    var features by rememberSaveable(id) { mutableStateOf(false) }
    if (features && entry != null && about != null) {
        return ConnectorFeaturesPage(connectors, id, entry, about) { features = false }
    }
    BackHandler(onBack = onBack)
    CollapsingSettingsScaffold(title = connectors.title(id), onBack = onBack, scrollState = rememberSettingsScrollState()) {
        SettingsGroupColumn {
            if (entry != null) SettingsGroup(
                title = entry.account.ifBlank { stringResource(R.string.connector_browser_done) },
                items = listOf {
                    SettingsItem(
                        headlineContent = { Text(stringResource(R.string.connector_use)) },
                        leadingContent = { Icon(connectors.catalogue.icon(about), null, tint = MaterialTheme.colorScheme.primary) },
                        trailingContent = { Switch(entry.enabled, { connectors.setEnabled(id, it) }) },
                        modifier = Modifier.clickable { connectors.setEnabled(id, !entry.enabled) },
                    )
                },
            )
            if (entry != null && about != null) {
                SettingsGroup(
                    title = stringResource(R.string.connector_may),
                    items = ActionKind.entries.map<ActionKind, @Composable () -> Unit> { kind ->
                        {
                            ChoiceRow(stringResource(kind.label), entry.permissions.of(kind), MODES) {
                                connectors.permit(id, entry.permissions.copy(kinds = entry.permissions.kinds + (kind.code to it)))
                            }
                        }
                    } + {
                        val changed = about.areas.count { entry.permissions.of(it) != null }
                        SettingsItem(
                            headlineContent = {
                                Text(if (changed == 0) stringResource(R.string.connector_features) else stringResource(R.string.connector_changed, changed))
                            },
                            supportingContent = { Text(about.areas.joinToString(", "), maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                            modifier = Modifier.clickable { features = true },
                        )
                    },
                )
                ConnectorHint(stringResource(R.string.connector_note))
            }
            SettingsGroup(
                title = about?.title ?: service,
                items = listOf { if (about != null) ConnectorForm(connectors, id, entry, about) else DisconnectButton(connectors, id) },
            )
        }
    }
}

@Composable
private fun ConnectorForm(connectors: Connectors, id: String, entry: ConnectorEntry?, about: ServiceInfo) {
    val states by connectors.status.collectAsState()
    val status = states[id] ?: ConnectorStatus()
    var address by rememberSaveable(id) { mutableStateOf(entry?.address.orEmpty()) }
    var user by rememberSaveable(id) { mutableStateOf(entry?.user.orEmpty()) }
    var label by rememberSaveable(id) { mutableStateOf(entry?.label.orEmpty()) }
    var scope by rememberSaveable(id) { mutableStateOf(entry?.scope ?: "full") }
    // Not saveable: a secret should not end up in the saved state of the screen.
    var secret by remember(id, entry?.secret) { mutableStateOf("") }
    val draft = ConnectorEntry(service = about.id, address = address, user = user, secret = secret, label = label, scope = scope)
    // With a known registration there is nothing to enter, only a button.
    val known = remember(about.id, id, entry) { about.oauth?.let { connectors.registration(it, id) } != null }
    var own by rememberSaveable(id) { mutableStateOf(!known || !entry?.user.isNullOrEmpty()) }
    val company = if (about.oauth == "google") "Google" else "Microsoft"
    val complete = (about.address == null || "address" in about.optional || address.isNotBlank()) &&
        (if (about.oauth != null) known || user.isNotBlank() else about.user == null || "user" in about.optional || "(optional)" in about.user || user.isNotBlank()) &&
        (about.secret == null || "secret" in about.optional || secret.isNotBlank() || !entry?.secret.isNullOrEmpty())
    val open = !status.busy

    @Composable fun name(field: String, text: String) = if (field in about.optional && !(about.oauth != null && field == "user")) stringResource(R.string.connector_optional, text) else text

    Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (known) {
            Text(stringResource(R.string.connector_sign_in_hint, company), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (!own) TextButton({ own = true }, enabled = open) { Text(stringResource(R.string.connector_own)) }
        }
        if (own) {
            val help = listOfNotNull(about.setup.ifBlank { null }, if (about.oauth == "google") stringResource(R.string.connector_google) else null,
                if (about.id == "proton") stringResource(R.string.connector_phone_only) else null)
            if (help.isNotEmpty()) Text(help.joinToString("\n\n"), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            about.link?.let { link ->
                val browser = LocalUriHandler.current
                TextButton({ runCatching { browser.openUri(link) } }) { Text(stringResource(R.string.connector_page)) }
            }
            val found = "address" in about.optional
            @Composable fun servers() = ConnectorField(stringResource(if (about.mail) R.string.connector_servers else R.string.connector_address), address, { address = it }, open,
                keyboard = KeyboardType.Uri, placeholder = if (found) stringResource(R.string.connector_found) else about.address)
            if (about.address != null && !found) servers()
            if (about.user != null) ConnectorField(name("user", about.user), user, { user = it }, open,
                keyboard = if (about.mail) KeyboardType.Email else KeyboardType.Text)
            if (found) MailHint(remember(user) { MailProvider.of(user, connectors.catalogue.mail) })
            if (about.secret != null) {
                ConnectorField(name("secret", about.secret), secret, { secret = it }, open, hidden = true,
                    placeholder = if (entry?.secret.isNullOrEmpty()) null else stringResource(R.string.connector_secret_kept))
            }
            if (about.address != null && found) servers()
        }
        if (about.id != "google" && about.id != "microsoft") {
            ConnectorField(stringResource(R.string.connector_label), label, { label = it.take(60) }, open, placeholder = stringResource(R.string.connector_label_hint))
        }
        if (about.oauth != null) {
            Text(stringResource(R.string.connector_access), style = MaterialTheme.typography.titleSmall)
            Column {
                listOfNotNull("full" to R.string.connector_scope_full, ("work" to R.string.connector_scope_work).takeIf { about.id == "microsoft" },
                    "read" to R.string.connector_scope_read).forEach { (key, text) ->
                    Row(Modifier.fillMaxWidth().clickable(enabled = open) { scope = key }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(scope == key, { scope = key }, enabled = open)
                        Text(stringResource(text), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
        }
        StatusText(status)
        Row(Modifier.fillMaxWidth(), Arrangement.End, Alignment.CenterVertically) {
            if (status.busy) {
                MotionAwareCircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                TextButton({ connectors.cancel(id) }) { Text(stringResource(R.string.cancel)) }
            } else {
                if (entry != null) DisconnectButton(connectors, id)
                if (status.failure != null && status.failure != ConnectorException.Kind.ADDRESS && about.oauth == null) {
                    TextButton({ connectors.connect(id, draft, anyway = true) }, enabled = complete) { Text(stringResource(R.string.connector_anyway)) }
                }
                val question = status.certificate
                Button({ connectors.connect(id, draft, question) }, enabled = complete) {
                    Text(if (about.oauth != null) stringResource(R.string.connector_sign_in, company) else stringResource(when {
                        question != null -> R.string.connector_trust
                        entry != null -> R.string.connector_check
                        else -> R.string.connector_connect
                    }))
                }
            }
        }
    }
}

/** What the provider of the entered address wants, while the user types. */
@Composable
private fun MailHint(provider: MailProvider?) {
    if (provider == null) return
    Text(listOf(provider.name, provider.hint).filter { it.isNotEmpty() }.joinToString(": "),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    provider.link?.let { link ->
        val browser = LocalUriHandler.current
        TextButton({ runCatching { browser.openUri(link) } }) { Text(stringResource(R.string.connector_app_password)) }
    }
}

@Composable
private fun DisconnectButton(connectors: Connectors, id: String) {
    TextButton({ connectors.disconnect(id) }) {
        Text(stringResource(R.string.connector_disconnect), color = MaterialTheme.colorScheme.error)
    }
}

/** The areas of one service, each with its own choice and the actions in it. */
@Composable
internal fun ConnectorFeaturesPage(connectors: Connectors, id: String, entry: ConnectorEntry, about: ServiceInfo, onBack: () -> Unit) {
    val service by produceState<ConnectorService?>(null, about.id) {
        value = withContext(Dispatchers.Default) { connectors.catalogue.service(about.id) }
    }
    BackHandler(onBack = onBack)
    CollapsingSettingsScaffold(title = connectors.title(id), onBack = onBack, scrollState = rememberSettingsScrollState()) {
        SettingsGroupColumn {
            SettingsGroup(
                title = stringResource(R.string.connector_features),
                items = about.areas.map { area ->
                    @Composable {
                        var shown by rememberSaveable(area) { mutableStateOf(false) }
                        val actions = remember(service) { service?.ops?.values.orEmpty().filter { it.area == area } }
                        Column {
                            ChoiceRow(area, entry.permissions.of(area).orEmpty(), AREA_MODES, stringResource(R.string.connector_count, actions.size), { shown = !shown }) {
                                val areas = entry.permissions.areas
                                connectors.permit(id, entry.permissions.copy(areas = if (it.isEmpty()) areas - area else areas + (area to it)))
                            }
                            if (shown) for (kind in ActionKind.entries) {
                                val own = actions.filter { it.kind == kind }.ifEmpty { null } ?: continue
                                Text(
                                    stringResource(kind.label) + ": " + own.take(MOST_ACTIONS).joinToString(", ") { service!!.about(it).ifEmpty { it.name } } +
                                        if (own.size > MOST_ACTIONS) " … (${own.size})" else "",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                                )
                            }
                        }
                    }
                },
            )
        }
    }
}

/** A row with a menu. A tap on the row opens [onClick] if there is one, and the menu otherwise. */
@Composable
private fun ChoiceRow(
    title: String, selected: String, choices: List<Pair<String, Int>>, supporting: String? = null, onClick: (() -> Unit)? = null, onSelect: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    SettingsItem(
        headlineContent = { Text(title) },
        supportingContent = supporting?.let { { Text(it) } },
        trailingContent = {
            Box {
                TextButton({ expanded = true }) { Text(stringResource(choices.first { it.first == selected }.second)) }
                AgoraDropdownMenu(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer, tonalElevation = 16.dp,
                    expanded = expanded, onDismissRequest = { expanded = false },
                ) {
                    choices.forEach { (key, label) ->
                        AgoraDropdownMenuItem(
                            text = { Text(stringResource(label)) },
                            leadingIcon = { if (selected == key) Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary) },
                            onClick = { onSelect(key); expanded = false },
                        )
                    }
                }
            }
        },
        modifier = Modifier.clickable { if (onClick != null) onClick() else expanded = true },
    )
}

private const val MOST_ACTIONS = 60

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
private fun ConnectorField(label: String, value: String, onChange: (String) -> Unit, enabled: Boolean, hidden: Boolean = false, keyboard: KeyboardType = KeyboardType.Text, placeholder: String? = null) {
    var visible by rememberSecretVisible()
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        enabled = enabled,
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it) } },
        singleLine = true,
        visualTransformation = if (hidden) secretVisualTransformation(visible) else VisualTransformation.None,
        trailingIcon = if (hidden) ({ SecretVisibilityToggle(visible) { visible = !visible } }) else null,
        keyboardOptions = KeyboardOptions(
            autoCorrectEnabled = false,
            keyboardType = if (hidden) KeyboardType.Password else keyboard,
        ),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth(),
    )
}
