package com.newoether.agora.ui.settings.datacontrol

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.data.ImportSource
import com.newoether.agora.data.KaiChatImporter
import com.newoether.agora.ui.settings.SettingsItem
import com.newoether.agora.viewmodel.KaiImport

@Composable
internal fun KaiImportItem(import: KaiImport, enabled: Boolean = true) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(import::open) }
    val export by import.preview.collectAsState()
    SettingsItem(
        headlineContent = { Text(stringResource(import.source.title)) },
        supportingContent = { Text(stringResource(import.source.subtitle)) },
        leadingContent = { Icon(Icons.Rounded.Download, null, tint = MaterialTheme.colorScheme.primary) },
        modifier = Modifier.clickable(enabled = enabled) { picker.launch(arrayOf("application/json", "*/*")) },
    )
    export?.let { found ->
        KaiImportDialog(found, import.source, onDismiss = import::close) { chats, memories, soul ->
            import.close()
            import.start(chats, memories, soul)
        }
    }
}

@Composable
internal fun KaiImportDialog(
    export: KaiChatImporter.KaiExport,
    source: ImportSource,
    onDismiss: () -> Unit,
    onImport: (List<KaiChatImporter.KaiConversation>, List<KaiChatImporter.KaiMemory>, String) -> Unit,
) {
    var chosen by remember(export) { mutableStateOf(export.conversations.mapTo(mutableSetOf()) { it.id }.toSet()) }
    var memories by remember(export) { mutableStateOf(export.memories.isNotEmpty()) }
    var soul by remember(export) { mutableStateOf(export.soul.isNotEmpty()) }
    val chats = remember(export) { export.conversations.sortedByDescending { it.updatedAt } }
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = onDismiss,
        title = { Text(stringResource(source.title), fontWeight = FontWeight.Bold) },
        text = {
            LazyColumn(Modifier.heightIn(max = 440.dp)) {
                item {
                    Text(
                        stringResource(source.info),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (export.memories.isNotEmpty()) item {
                    Choice(stringResource(R.string.kai_import_memories, export.memories.size), null, memories) { memories = it }
                }
                if (export.soul.isNotEmpty()) item {
                    Choice(stringResource(R.string.kai_import_prompt), null, soul) { soul = it }
                }
                if (chats.isNotEmpty()) item {
                    HorizontalDivider(Modifier.padding(vertical = 4.dp))
                    val all = chosen.size == chats.size
                    TextButton(onClick = { chosen = if (all) emptySet() else chats.mapTo(mutableSetOf()) { it.id } }) {
                        Text(stringResource(if (all) R.string.deselect_all else R.string.select_all))
                    }
                }
                items(chats, key = { it.id }) { chat ->
                    Choice(chat.name, "${chat.shown} ${stringResource(R.string.claude_import_messages)}", chat.id in chosen) {
                        chosen = if (it) chosen + chat.id else chosen - chat.id
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = chosen.isNotEmpty() || memories || soul,
                onClick = {
                    onImport(
                        export.conversations.filter { it.id in chosen },
                        if (memories) export.memories else emptyList(),
                        if (soul) export.soul else "",
                    )
                },
            ) { Text(stringResource(R.string.import_button)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Choice(title: String, detail: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().toggleable(checked, role = Role.Checkbox, onValueChange = onChange).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null, modifier = Modifier.padding(end = 12.dp))
        Column {
            Text(title, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            detail?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
