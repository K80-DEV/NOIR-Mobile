package com.newoether.agora.ui.chat

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.MenuBook
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.data.NotebookChoice
import com.newoether.agora.data.NotebookSettings
import com.newoether.agora.ui.components.AgoraDropdownMenuItem
import com.newoether.agora.viewmodel.ChatNotebook
import com.newoether.agora.viewmodel.ChatViewModel
import com.newoether.agora.viewmodel.NotebookLine
import com.newoether.agora.viewmodel.changeNotebook
import com.newoether.agora.viewmodel.readNotebook
import kotlinx.coroutines.launch

internal fun kindName(kind: String): Int = when (kind) {
    "decision" -> R.string.notebook_decision
    "person" -> R.string.notebook_person
    "file" -> R.string.notebook_file
    "task" -> R.string.notebook_task
    else -> R.string.notebook_fact
}

@Composable
internal fun NotebookMenuItem(enabled: Boolean, onClick: () -> Unit) = AgoraDropdownMenuItem(
    text = { Text(stringResource(R.string.notebook_title)) },
    leadingIcon = { Icon(Icons.Rounded.MenuBook, null) },
    enabled = enabled,
    onClick = onClick,
)

/** What stays word for word of this chat. The user can correct it, and choose how far back the AI sees. */
@Composable
internal fun NotebookDialog(viewModel: ChatViewModel, conversationId: String, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val store = viewModel.settings.settingsManager.notebook
    val usual by remember { store.settings }.collectAsState(NotebookSettings())
    val choice by remember(conversationId) { store.choice(conversationId) }.collectAsState(NotebookChoice())
    val now = choice.over(usual)
    var lines by remember { mutableStateOf<List<NotebookLine>?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<NotebookLine?>(null) }
    LaunchedEffect(conversationId) { lines = viewModel.readNotebook(conversationId); loaded = true }
    fun save(change: (List<NotebookLine>) -> List<NotebookLine>) {
        scope.launch { viewModel.changeNotebook(conversationId, change); lines = viewModel.readNotebook(conversationId) }
    }
    editing?.let { line ->
        NotebookLineDialog(line, onSave = { new -> editing = null; save { all -> if (all.any { it.id == new.id }) all.map { if (it.id == new.id) new else it } else all + new } }, onDismiss = { editing = null })
        return
    }
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.notebook_title)) },
        text = {
            Column(Modifier.heightIn(max = 520.dp).verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                val written = lines
                if (written != null) ChatNotebook.KINDS.forEach { kind ->
                    val some = written.filter { it.kind == kind }
                    if (some.isNotEmpty()) Text(stringResource(kindName(kind)), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    some.forEach { line ->
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(line.text, Modifier.weight(1f).clickable { editing = line }.padding(vertical = 6.dp))
                            IconButton({ save { all -> all.filterNot { it.id == line.id } } }) { Icon(Icons.Rounded.Delete, stringResource(R.string.delete)) }
                        }
                    }
                }
                if (loaded && written.isNullOrEmpty()) Text(stringResource(if (written == null) R.string.notebook_none else R.string.notebook_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(stringResource(R.string.notebook_here), Modifier.padding(top = 12.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.notebook_on), Modifier.weight(1f))
                    Switch(now.on, { on -> scope.launch { store.choose(conversationId, choice.copy(on = on.takeIf { it != usual.on })) } })
                }
                if (now.on) {
                    BackCounts(R.string.notebook_tools, now.tools, TOOL_COUNTS) { n -> scope.launch { store.choose(conversationId, choice.copy(tools = n.takeIf { it != usual.tools })) } }
                    BackCounts(R.string.notebook_thinking, now.thinking, THINKING_COUNTS) { n -> scope.launch { store.choose(conversationId, choice.copy(thinking = n.takeIf { it != usual.thinking })) } }
                }
            }
        },
        confirmButton = { TextButton(onDismiss) { Text(stringResource(R.string.notebook_close)) } },
        dismissButton = if (lines == null) null else { { TextButton({ editing = NotebookLine(ChatNotebook.newId(), "fact", "", byUser = true) }) { Text(stringResource(R.string.notebook_add)) } } },
    )
}

internal val TOOL_COUNTS = listOf(0, 10, 40, 100, NotebookSettings.MOST_TOOLS)
internal val THINKING_COUNTS = listOf(0, 5, 20, 50, NotebookSettings.MOST_THINKING)

@Composable
private fun BackCounts(label: Int, value: Int, choices: List<Int>, onChoose: (Int) -> Unit) = Column {
    Text(stringResource(label))
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) { choices.forEach { FilterChip(it == value, { onChoose(it) }, { Text(it.toString(), maxLines = 1) }) } }
}

@Composable
private fun NotebookLineDialog(line: NotebookLine, onSave: (NotebookLine) -> Unit, onDismiss: () -> Unit) {
    var kind by remember { mutableStateOf(line.kind) }
    var text by remember { mutableStateOf(line.text) }
    AlertDialog(
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
        onDismissRequest = onDismiss,
        title = { Text(stringResource(if (line.text.isEmpty()) R.string.notebook_add else R.string.notebook_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ChatNotebook.KINDS.forEach { FilterChip(it == kind, { kind = it }, { Text(stringResource(kindName(it))) }) }
                }
                OutlinedTextField(text, { text = it.take(ChatNotebook.TEXT_CHARS) }, Modifier.fillMaxWidth(), minLines = 2)
            }
        },
        confirmButton = { TextButton({ onSave(line.copy(kind = kind, text = ChatNotebook.clean(text), byUser = true)) }, enabled = text.isNotBlank()) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
