package com.newoether.agora.ui.tasks

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.HourglassEmpty
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.PlaylistAdd
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import com.newoether.agora.R
import com.newoether.agora.automation.ServerModel
import com.newoether.agora.automation.TaskPlace
import com.newoether.agora.automation.link
import com.newoether.agora.data.local.TaskEntity
import com.newoether.agora.data.modelAliasDisplayName
import com.newoether.agora.data.modelDisplayName
import com.newoether.agora.data.modelProviderNameShown
import com.newoether.agora.sync.noir.NoirTaskProvider
import com.newoether.agora.ui.components.AgoraDropdownMenu
import com.newoether.agora.ui.components.AgoraDropdownMenuItem
import com.newoether.agora.ui.settings.SettingsGroup
import com.newoether.agora.ui.settings.SettingsItem
import com.newoether.agora.viewmodel.ChatViewModel
import com.newoether.agora.viewmodel.noirTasks

/** "This phone", "NOIR server", … Null for a task that never had anything to do with a server. */
@Composable
internal fun taskPlaceLabel(task: TaskEntity, serverKnown: Boolean): String? = when (task.runsOn) {
    TaskPlace.SERVER -> stringResource(R.string.task_place_server)
    TaskPlace.SERVER_PHONE -> stringResource(R.string.task_place_server_phone)
    TaskPlace.OTHER_PHONE -> stringResource(R.string.task_place_other, task.link.task.device.orEmpty())
    else -> if (serverKnown) stringResource(R.string.task_place_phone) else null
}

@Composable
private fun PlacementRow(icon: ImageVector, title: String, value: String, onClick: () -> Unit) = SettingsItem(
    modifier = Modifier.clickable(onClick = onClick),
    headlineContent = { Text(title) },
    supportingContent = { Text(value) },
    leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
)

/** Where the task runs, and with which models. */
@Composable
internal fun TaskPlacementGroup(viewModel: ChatViewModel, session: TaskEditorSessionViewModel) {
    val server by viewModel.noirTasks.server.collectAsState()
    val aliases by viewModel.settings.modelAliases.collectAsState()
    val providerNames by viewModel.settings.modelProviderNames.collectAsState()
    val custom by viewModel.settings.customProviders.collectAsState()
    var dialog by remember { mutableStateOf<PlacementDialog?>(null) }
    var menu by remember { mutableStateOf(false) }
    var waitMenu by remember { mutableStateOf(false) }
    val place = session.runsOn
    val shared = server != null || place != TaskPlace.PHONE
    val providers = server?.providers.orEmpty()
    val onServer = session.onServer
    val places = mapOf(
        TaskPlace.SERVER to stringResource(R.string.task_place_server),
        TaskPlace.PHONE to stringResource(R.string.task_place_phone),
        TaskPlace.SERVER_PHONE to stringResource(R.string.task_place_server_phone),
    )
    @Composable fun backupText(own: List<String>?) = when {
        own == null -> stringResource(R.string.task_backups_default)
        own.isEmpty() -> stringResource(R.string.task_backups_none)
        else -> own.joinToString(", ")
    }
    SettingsGroup(title = stringResource(if (shared) R.string.task_runs_on else R.string.task_model), items = buildList {
        if (shared) add {
            Box {
                PlacementRow(Icons.Rounded.Dns, stringResource(R.string.task_runs_on), listOfNotNull(
                    places[place],
                    if (place == TaskPlace.SERVER_PHONE) stringResource(R.string.task_server_phone_desc, onServer.waitMinutes) else null,
                ).joinToString("\n")) { menu = true }
                AgoraDropdownMenu(menu, { menu = false }, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                    places.forEach { (id, name) ->
                        AgoraDropdownMenuItem(
                            text = { Text(name) },
                            leadingIcon = { if (id == place) Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.primary) },
                            onClick = { menu = false; session.updateRunsOn(id) },
                        )
                    }
                }
            }
        }
        if (place == TaskPlace.SERVER_PHONE) add {
            Box {
                PlacementRow(Icons.Rounded.HourglassEmpty, stringResource(R.string.task_wait_minutes),
                    stringResource(R.string.task_minutes, onServer.waitMinutes)) { waitMenu = true }
                AgoraDropdownMenu(waitMenu, { waitMenu = false }, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                    (WAITS + onServer.waitMinutes).distinct().sorted().forEach { minutes ->
                        AgoraDropdownMenuItem(text = { Text(stringResource(R.string.task_minutes, minutes)) }, onClick = {
                            waitMenu = false
                            session.updateOnServer(onServer.copy(waitMinutes = minutes))
                        })
                    }
                }
            }
        }
        if (place != TaskPlace.PHONE) {
            add {
                PlacementRow(Icons.Rounded.Layers, stringResource(R.string.task_server_model),
                    onServer.model?.let { serverModelLabel(it, providers) } ?: stringResource(R.string.task_server_model_default),
                ) { dialog = PlacementDialog.SERVER_MODEL }
            }
            add {
                PlacementRow(Icons.Rounded.PlaylistAdd, stringResource(R.string.task_backups) + " · " + stringResource(R.string.task_backups_server),
                    backupText(onServer.backups?.map { serverModelLabel(it, providers) })) { dialog = PlacementDialog.SERVER_BACKUPS }
            }
        }
        if (place != TaskPlace.SERVER) {
            val here = if (place == TaskPlace.PHONE) "" else " · " + stringResource(R.string.task_backups_phone)
            add {
                PlacementRow(Icons.Rounded.Layers, stringResource(R.string.task_model) + here,
                    session.modelId?.let { modelDisplayName(it, aliases, custom, modelProviderNameShown(it, providerNames)) }
                        ?: stringResource(R.string.task_model_default)) { dialog = PlacementDialog.PHONE_MODEL }
            }
            add {
                PlacementRow(Icons.Rounded.PlaylistAdd, stringResource(R.string.task_backups) + here,
                    backupText(session.backupModels?.map { modelAliasDisplayName(it, aliases, custom) })) {
                    dialog = PlacementDialog.PHONE_BACKUPS
                }
            }
        }
    })
    when (dialog) {
        PlacementDialog.PHONE_MODEL -> PhoneModelPicker(viewModel, session.modelId, true, { session.updateModelId(it); dialog = null }) { dialog = null }
        PlacementDialog.PHONE_BACKUPS -> PhoneBackupsDialog(viewModel, session.backupModels, true, session::updateBackupModels) { dialog = null }
        PlacementDialog.SERVER_MODEL -> ServerModelDialog(providers, onServer.model,
            onDefault = { session.updateOnServer(onServer.copy(model = null)); dialog = null },
            search = viewModel.noirTasks::models,
            onPick = { session.updateOnServer(onServer.copy(model = it)); dialog = null }, onDismiss = { dialog = null })
        PlacementDialog.SERVER_BACKUPS -> ServerBackupsDialog(viewModel, providers, onServer.backups, true,
            { session.updateOnServer(onServer.copy(backups = it)) }) { dialog = null }
        null -> Unit
    }
}

private val WAITS = listOf(5, 10, 15, 30, 60)

private enum class PlacementDialog { PHONE_MODEL, PHONE_BACKUPS, SERVER_MODEL, SERVER_BACKUPS }

@Composable
internal fun PhoneModelPicker(
    viewModel: ChatViewModel, selected: String?, withDefault: Boolean, onPick: (String?) -> Unit, onDismiss: () -> Unit,
) {
    val enabled by viewModel.settings.enabledModels.collectAsState()
    val aliases by viewModel.settings.modelAliases.collectAsState()
    val custom by viewModel.settings.customProviders.collectAsState()
    ModelPickerDialog(enabled.toList(), aliases, custom, selected, onPick, onDismiss, withDefault)
}

@Composable
internal fun PhoneBackupsDialog(
    viewModel: ChatViewModel, initial: List<String>?, ownable: Boolean, onSave: (List<String>?) -> Unit, onDismiss: () -> Unit,
) {
    val aliases by viewModel.settings.modelAliases.collectAsState()
    val custom by viewModel.settings.customProviders.collectAsState()
    BackupModelsDialog(
        title = stringResource(if (ownable) R.string.task_backups else R.string.task_backups_all),
        initial = initial, ownable = ownable, label = { modelAliasDisplayName(it, aliases, custom) },
        picker = { pick, close -> PhoneModelPicker(viewModel, null, false, { if (it != null) pick(it) }, close) },
        onSave = { onSave(it); onDismiss() }, onDismiss = onDismiss,
    )
}

@Composable
internal fun ServerBackupsDialog(
    viewModel: ChatViewModel, providers: List<NoirTaskProvider>, initial: List<ServerModel>?, ownable: Boolean,
    onSave: (List<ServerModel>?) -> Unit, onDismiss: () -> Unit,
) = BackupModelsDialog(
    title = stringResource(if (ownable) R.string.task_backups else R.string.task_backups_all),
    initial = initial, ownable = ownable, label = { serverModelLabel(it, providers) },
    picker = { pick, close -> ServerModelDialog(providers, null, null, viewModel.noirTasks::models, pick, close) },
    onSave = { onSave(it); onDismiss() }, onDismiss = onDismiss,
)

/** The backup lists for all tasks, below the task list. */
@Composable
internal fun AllTaskBackups(viewModel: ChatViewModel, saver: TaskSaver) {
    val server by viewModel.noirTasks.server.collectAsState()
    val aliases by viewModel.settings.modelAliases.collectAsState()
    val custom by viewModel.settings.customProviders.collectAsState()
    val here by viewModel.settings.settingsManager.taskBackups.models.collectAsState(emptyList())
    var dialog by remember { mutableStateOf<PlacementDialog?>(null) }
    val none = stringResource(R.string.task_backups_none)
    SettingsGroup(title = stringResource(R.string.task_backups_all), items = buildList {
        add {
            PlacementRow(Icons.Rounded.PlaylistAdd, stringResource(R.string.task_backups_phone),
                here.joinToString(", ") { modelAliasDisplayName(it, aliases, custom) }.ifEmpty { none }) { dialog = PlacementDialog.PHONE_BACKUPS }
        }
        server?.let { known ->
            add {
                PlacementRow(Icons.Rounded.Dns, stringResource(R.string.task_backups_server),
                    known.backups.joinToString(", ") { serverModelLabel(it, known.providers) }.ifEmpty { none }) {
                    dialog = PlacementDialog.SERVER_BACKUPS
                }
            }
        }
    })
    if (dialog == PlacementDialog.PHONE_BACKUPS) {
        PhoneBackupsDialog(viewModel, here, false, { saver.savePhoneBackups(it.orEmpty()) }) { dialog = null }
    }
    if (dialog == PlacementDialog.SERVER_BACKUPS) server?.let { known ->
        ServerBackupsDialog(viewModel, known.providers, known.backups, false, { saver.saveServerBackups(it.orEmpty()) }) { dialog = null }
    }
}
