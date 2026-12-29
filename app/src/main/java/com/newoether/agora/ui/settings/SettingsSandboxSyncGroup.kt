package com.newoether.agora.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.newoether.agora.NoirApplication
import com.newoether.agora.R
import com.newoether.agora.sync.noir.SandboxFilesState

/** Syncing the files of the sandbox with the one on the NOIR server. */
@Composable
internal fun SettingsSandboxSyncGroup() {
    val context = LocalContext.current
    val container = remember { (context.applicationContext as NoirApplication).requireContainer() }
    val files = container.sandboxFiles
    val state by files.state.collectAsState()
    val account by container.noir.account.collectAsState()
    SandboxSyncItems(state, account != null, files::turn, files::ask, files::answer)
}

@Composable
internal fun SandboxSyncItems(state: SandboxFilesState, signedIn: Boolean, onTurn: (Boolean) -> Unit, onAsk: (Boolean) -> Unit, onAnswer: (Boolean) -> Unit) {
    SettingsGroup(
        title = stringResource(R.string.sandbox_sync_group),
        items = buildList {
            add {
                val possible = signedIn || state.on
                val now = when {
                    !signedIn -> stringResource(R.string.sandbox_sync_needs)
                    !state.on -> null
                    state.problem != null -> state.problem.ifEmpty { stringResource(R.string.sandbox_sync_old) }
                    state.busy -> stringResource(R.string.sandbox_sync_busy)
                    state.done && state.waiting == 0 -> stringResource(R.string.sandbox_sync_done)
                    else -> null
                }
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.sandbox_sync_title)) },
                    supportingContent = { Text(listOfNotNull(stringResource(R.string.sandbox_sync_desc), now).joinToString("\n")) },
                    leadingContent = { Icon(Icons.Rounded.Sync, null, tint = MaterialTheme.colorScheme.primary) },
                    trailingContent = { Switch(checked = state.on, onCheckedChange = onTurn, enabled = possible) },
                    modifier = if (possible) Modifier.clickable { onTurn(!state.on) } else Modifier,
                )
            }
            if (state.on && state.waiting > 0) add {
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.sandbox_sync_many, state.waiting)) },
                    supportingContent = {
                        androidx.compose.foundation.layout.Column {
                            Text(stringResource(R.string.sandbox_sync_many_ask))
                            Row {
                                TextButton(onClick = { onAnswer(true) }) { Text(stringResource(R.string.sandbox_sync_delete), color = MaterialTheme.colorScheme.error) }
                                TextButton(onClick = { onAnswer(false) }) { Text(stringResource(R.string.sandbox_sync_bring)) }
                            }
                        }
                    },
                )
            }
            if (state.on) add {
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.sandbox_sync_ask)) },
                    supportingContent = { Text(stringResource(R.string.sandbox_sync_ask_desc)) },
                    trailingContent = { Switch(checked = state.asks, onCheckedChange = onAsk) },
                    modifier = Modifier.clickable { onAsk(!state.asks) },
                )
            }
        },
    )
}
