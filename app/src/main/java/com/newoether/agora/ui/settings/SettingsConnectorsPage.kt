package com.newoether.agora.ui.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AttachMoney
import androidx.compose.material.icons.rounded.Chat
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Extension
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Mail
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.connectors.ConnectorCatalogue
import com.newoether.agora.connectors.Connectors
import com.newoether.agora.connectors.ServiceInfo

/** In the order of the categories in the catalogue. */
private val CATEGORY_ICONS = listOf(
    Icons.Rounded.Mail, Icons.Rounded.Chat, Icons.Rounded.Checklist, Icons.Rounded.Folder, Icons.Rounded.Home,
    Icons.Rounded.Security, Icons.Rounded.Dns, Icons.Rounded.MonitorHeart, Icons.Rounded.Code, Icons.Rounded.Movie,
    Icons.Rounded.Download, Icons.Rounded.AttachMoney,
)

internal fun ConnectorCatalogue.icon(service: ServiceInfo?) =
    CATEGORY_ICONS.getOrNull(categories.indexOf(service?.category)) ?: Icons.Rounded.Extension

/** The connected services. A row opens its page, and another one adds a service from the catalogue. */
@Composable
internal fun SettingsConnectorsPage(connectors: Connectors, onBack: () -> Unit) {
    val entries by connectors.entries.collectAsState()
    // "" is the list of services; otherwise the id of a connection, or of a new one after a "+service ".
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    when (val page = opened) {
        null -> Unit
        "" -> return ConnectorServicesPage(connectors, { service -> connectors.freeId(service)?.let { opened = "+$service $it" } ?: run { opened = service } }) { opened = null }
        else -> {
            val id = page.substringAfter(' ')
            return ConnectorPage(connectors, id, entries[id]?.service ?: page.substringBefore(' ').removePrefix("+")) {
                opened = if (page.startsWith("+") && id !in entries) "" else null
            }
        }
    }
    CollapsingSettingsScaffold(title = stringResource(R.string.settings_connectors), onBack = onBack, scrollState = rememberSettingsScrollState()) {
        SettingsGroupColumn {
            SettingsGroup(
                title = stringResource(R.string.settings_connectors),
                items = entries.entries.sortedBy { connectors.title(it.key).lowercase() }.map { (id, entry) ->
                    @Composable {
                        SettingsItem(
                            headlineContent = { Text(connectors.title(id)) },
                            supportingContent = {
                                Text(if (!entry.enabled) stringResource(R.string.connector_paused)
                                    else entry.account.ifBlank { entry.address.ifBlank { stringResource(R.string.connector_browser_done) } })
                            },
                            leadingContent = {
                                Icon(connectors.catalogue.icon(connectors.catalogue.services[entry.service]), null, tint = MaterialTheme.colorScheme.primary)
                            },
                            trailingContent = { Switch(checked = entry.enabled, onCheckedChange = { connectors.setEnabled(id, it) }) },
                            modifier = Modifier.clickable { opened = id },
                        )
                    }
                } + { SettingsAddItem(stringResource(R.string.connector_add), { opened = "" }) },
            )
            ConnectorHint(stringResource(R.string.connector_intro))
        }
    }
}

@Composable
internal fun ConnectorHint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp))
}

@Composable
internal fun ConnectorServicesPage(connectors: Connectors, onPick: (String) -> Unit, onBack: () -> Unit) {
    var words by rememberSaveable { mutableStateOf("") }
    val catalogue = connectors.catalogue
    val shown = remember(words) {
        val want = words.lowercase().split(' ').filter { it.isNotEmpty() }
        catalogue.services.values.filter { service ->
            val text = "${service.title} ${service.id} ${service.category} ${service.words}".lowercase()
            want.all { it in text }
        }.sortedBy { it.title.lowercase() }.groupBy { it.category }
    }
    BackHandler(onBack = onBack)
    CollapsingSettingsScaffold(title = stringResource(R.string.connector_add), onBack = onBack, scrollState = rememberSettingsScrollState()) {
        SettingsGroupColumn {
            OutlinedTextField(
                value = words,
                onValueChange = { words = it },
                placeholder = { Text(stringResource(R.string.connector_search, catalogue.services.size)) },
                leadingIcon = { Icon(Icons.Rounded.Search, null) },
                singleLine = true,
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            )
            if (shown.isEmpty()) ConnectorHint(stringResource(R.string.connector_none))
            if (words.isNotBlank()) {
                for (category in catalogue.categories) shown[category]?.let { services ->
                    SettingsGroup(title = category, items = services.map { { ServiceItem(it, onPick) } })
                }
            } else {
                // All services in one list are too many, so a category opens on a tap.
                var open by rememberSaveable { mutableStateOf("") }
                SettingsGroup(
                    title = stringResource(R.string.settings_connectors),
                    items = catalogue.categories.flatMap { category ->
                        val services = shown[category].orEmpty()
                        listOf<@Composable () -> Unit> {
                            SettingsItem(
                                headlineContent = { Text(category) },
                                supportingContent = {
                                    Text(services.take(4).joinToString(", ") { it.title } + if (services.size > 4) " … (${services.size})" else "")
                                },
                                leadingContent = { Icon(catalogue.icon(services.firstOrNull()), null, tint = MaterialTheme.colorScheme.primary) },
                                trailingContent = { Icon(if (open == category) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null) },
                                modifier = Modifier.clickable { open = if (open == category) "" else category },
                            )
                        } + if (open == category) services.map { { ServiceItem(it, onPick) } } else emptyList()
                    },
                )
            }
        }
    }
}

@Composable
private fun ServiceItem(service: ServiceInfo, onPick: (String) -> Unit) {
    SettingsItem(
        headlineContent = { Text(service.title) },
        supportingContent = { Text(stringResource(R.string.connector_count, service.count)) },
        modifier = Modifier.clickable { onPick(service.id) },
    )
}
