package com.newoether.agora.ui.tasks

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDropDown
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.automation.ServerModel
import com.newoether.agora.automation.TaskServerException
import com.newoether.agora.sync.noir.NoirTaskProvider
import com.newoether.agora.ui.components.AgoraDropdownMenu
import com.newoether.agora.ui.components.AgoraDropdownMenuItem
import kotlinx.coroutines.delay

/** An ordered list of backup models. With [ownable], null stands for the list that all tasks use. */
@Composable
internal fun <T : Any> BackupModelsDialog(
    title: String,
    initial: List<T>?,
    ownable: Boolean,
    label: @Composable (T) -> String,
    picker: @Composable (onPick: (T) -> Unit, onDismiss: () -> Unit) -> Unit,
    onSave: (List<T>?) -> Unit,
    onDismiss: () -> Unit,
    description: String = stringResource(R.string.task_backups_desc),
) {
    var models by remember { mutableStateOf(initial) }
    var picking by remember { mutableStateOf(false) }
    val shown = models
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = onDismiss,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            LazyColumn(Modifier.fillMaxWidth()) {
                item {
                    Text(description, style = MaterialTheme.typography.bodyMedium)
                    if (ownable) Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.task_backups_own), Modifier.weight(1f))
                        Switch(checked = shown != null, onCheckedChange = { models = if (it) emptyList() else null })
                    }
                }
                itemsIndexed(shown.orEmpty()) { index, model ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${index + 1}. ${label(model)}", Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (index > 0) IconButton(onClick = {
                            models = shown?.toMutableList()?.apply { add(index - 1, removeAt(index)) }
                        }) { Icon(Icons.Rounded.ArrowUpward, stringResource(R.string.task_move_up)) }
                        IconButton(onClick = { models = shown?.filterIndexed { at, _ -> at != index } }) {
                            Icon(Icons.Rounded.Delete, stringResource(R.string.delete))
                        }
                    }
                }
                if (shown != null && shown.size < BACKUPS_MAX) item {
                    TextButton(onClick = { picking = true }) {
                        Icon(Icons.Rounded.Add, null)
                        Text(stringResource(R.string.task_backups_add))
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(models) }) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
    if (picking) picker({ picked -> models = (models.orEmpty() + picked).distinct(); picking = false }, { picking = false })
}

private const val BACKUPS_MAX = 8

/** Searches the models that the server can reach with the account's own keys. */
@Composable
internal fun ServerModelDialog(
    providers: List<NoirTaskProvider>,
    selected: ServerModel?,
    /** Null leaves out the choice to use the account's model. */
    onDefault: (() -> Unit)?,
    search: suspend (provider: String, text: String) -> List<String>,
    onPick: (ServerModel) -> Unit,
    onDismiss: () -> Unit,
) {
    var provider by remember { mutableStateOf(selected?.provider.orEmpty()) }
    var name by remember { mutableStateOf(selected?.model.orEmpty()) }
    var found by remember { mutableStateOf(emptyList<String>()) }
    var problem by remember { mutableStateOf<String?>(null) }
    var menu by remember { mutableStateOf(false) }
    LaunchedEffect(provider, name) {
        delay(SEARCH_DELAY_MS)
        try {
            found = search(provider, name.trim())
            problem = null
        } catch (failure: TaskServerException) {
            found = emptyList()
            problem = failure.message
        }
    }
    val own = stringResource(R.string.task_server_provider_default)
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.task_server_model), fontWeight = FontWeight.Bold) },
        text = {
            Column {
                Box {
                    TextButton(onClick = { menu = true }) {
                        Text("${stringResource(R.string.task_server_provider)}: ${providers.firstOrNull { it.id == provider }?.name ?: own}")
                        Icon(Icons.Rounded.ArrowDropDown, null)
                    }
                    AgoraDropdownMenu(menu, { menu = false }, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                        (listOf(NoirTaskProvider("", own)) + providers).forEach { choice ->
                            AgoraDropdownMenuItem(text = { Text(choice.name) }, onClick = { provider = choice.id; menu = false })
                        }
                    }
                }
                OutlinedTextField(
                    value = name, onValueChange = { name = it.take(NAME_MAX) }, singleLine = true,
                    label = { Text(stringResource(R.string.task_server_search)) },
                    isError = problem != null, supportingText = problem?.let { { Text(it) } },
                    modifier = Modifier.fillMaxWidth(),
                )
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                    if (onDefault != null) item {
                        ChoiceRow(stringResource(R.string.task_server_model_default), null, selected == null, onDefault)
                    }
                    items(found) { model ->
                        ChoiceRow(model, null, selected?.model == model && selected.provider == provider) {
                            onPick(ServerModel(provider, model))
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = { onPick(ServerModel(provider, name.trim())) }) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

private const val SEARCH_DELAY_MS = 300L
private const val NAME_MAX = 200

internal fun serverModelLabel(model: ServerModel, providers: List<NoirTaskProvider>): String =
    listOfNotNull(providers.firstOrNull { it.id == model.provider }?.name, model.model).joinToString(" · ")
