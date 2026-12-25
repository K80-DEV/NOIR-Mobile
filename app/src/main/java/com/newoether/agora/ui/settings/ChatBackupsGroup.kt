package com.newoether.agora.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.data.ChatBackupSettings
import com.newoether.agora.data.modelAliasDisplayName
import com.newoether.agora.ui.components.AgoraDropdownMenu
import com.newoether.agora.ui.components.AgoraDropdownMenuItem
import com.newoether.agora.ui.tasks.BackupModelsDialog
import com.newoether.agora.ui.tasks.PhoneModelPicker
import com.newoether.agora.viewmodel.ChatViewModel
import kotlinx.coroutines.launch

/** Tool calls and minutes after which a chat tries its own model again. */
private val RETRY_CHOICES = listOf(5 to 2, 10 to 5, 25 to 15, 50 to 60)

/** The models that take over a chat when its own model fails. */
@Composable
internal fun ChatBackupsGroup(viewModel: ChatViewModel, modifier: Modifier = Modifier) {
    val store = viewModel.settings.settingsManager.chatBackups
    val saved by store.settings.collectAsState(ChatBackupSettings())
    val cloud by store.cloudAllowed.collectAsState(false)
    val aliases by viewModel.settings.modelAliases.collectAsState()
    val custom by viewModel.settings.customProviders.collectAsState()
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf(false) }
    val none = stringResource(R.string.task_backups_none)
    SettingsGroup(title = stringResource(R.string.chat_backups), modifier = modifier, bottomPadding = 0.dp, items = buildList {
        add {
            BackupRow(
                Icons.Rounded.PlaylistAdd, stringResource(R.string.task_backups),
                saved.models.joinToString(", ") { modelAliasDisplayName(it, aliases, custom) }.ifEmpty { none },
            ) { editing = true }
        }
        if (saved.models.isNotEmpty()) {
            add { RetryRow(saved) { (calls, minutes) -> scope.launch { store.save(saved.copy(retryCalls = calls, retryMinutes = minutes)) } } }
            add {
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.chat_backups_cloud)) },
                    supportingContent = { Text(stringResource(R.string.chat_backups_cloud_desc)) },
                    leadingContent = { Icon(Icons.Rounded.Cloud, null, tint = MaterialTheme.colorScheme.primary) },
                    trailingContent = { Switch(checked = cloud, onCheckedChange = { scope.launch { store.allowCloud(it) } }) },
                )
            }
        }
    })
    if (editing) BackupModelsDialog(
        title = stringResource(R.string.chat_backups),
        description = stringResource(R.string.chat_backups_desc),
        initial = saved.models, ownable = false, label = { modelAliasDisplayName(it, aliases, custom) },
        picker = { pick, close -> PhoneModelPicker(viewModel, null, false, { if (it != null) pick(it) }, close) },
        onSave = { models -> scope.launch { store.save(saved.copy(models = models.orEmpty())) }; editing = false },
        onDismiss = { editing = false },
    )
}

/** Whether an answer goes on by itself instead of ending halfway. */
@Composable
internal fun KeepGoingGroup(viewModel: ChatViewModel, modifier: Modifier = Modifier) {
    val store = viewModel.settings.settingsManager.keepGoing
    val on by store.enabled.collectAsState(true)
    val scope = rememberCoroutineScope()
    SettingsGroup(title = stringResource(R.string.keep_going_group), modifier = modifier, bottomPadding = 0.dp, items = listOf({
        SettingsItem(
            headlineContent = { Text(stringResource(R.string.keep_going)) },
            supportingContent = { Text(stringResource(R.string.keep_going_desc)) },
            leadingContent = { Icon(Icons.Rounded.FastForward, null, tint = MaterialTheme.colorScheme.primary) },
            trailingContent = { Switch(checked = on, onCheckedChange = { scope.launch { store.save(it) } }) },
        )
    }))
}

@Composable
private fun RetryRow(saved: ChatBackupSettings, onPick: (Pair<Int, Int>) -> Unit) {
    var open by remember { mutableStateOf(false) }
    val current = saved.retryCalls to saved.retryMinutes
    Box {
        BackupRow(Icons.Rounded.Refresh, stringResource(R.string.chat_backups_again), retryText(current)) { open = true }
        AgoraDropdownMenu(open, { open = false }, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
            RETRY_CHOICES.forEach { choice ->
                AgoraDropdownMenuItem(
                    text = { Text(retryText(choice)) },
                    leadingIcon = { if (choice == current) Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary) },
                    onClick = { onPick(choice); open = false },
                )
            }
        }
    }
}

@Composable
private fun retryText(choice: Pair<Int, Int>): String =
    stringResource(R.string.chat_backups_after, choice.first, choice.second)

@Composable
private fun BackupRow(icon: ImageVector, title: String, value: String, onClick: () -> Unit) = SettingsItem(
    headlineContent = { Text(title) },
    supportingContent = { Text(value) },
    leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
    modifier = Modifier.clickable(onClick = onClick),
)
