package com.newoether.agora.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.Assistant
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.assistant.ChatKinds
import com.newoether.agora.model.ChatConversation
import com.newoether.agora.ui.components.NoirDropdownMenuItem
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/** Which list the drawer shows, and the chats picked to move to the other one. */
internal class DrawerKinds(
    private val kinds: ChatKinds?,
    private val scope: CoroutineScope,
    private val ids: Set<String>,
    private val name: String,
    /** Null while nothing is being picked. */
    val picked: Set<String>?,
    val assistant: Boolean,
    val onTab: (Boolean) -> Unit,
    val onPick: (Set<String>?) -> Unit,
) {
    /** The tab is there once there is a chat with the assistant. */
    val visible get() = ids.isNotEmpty() || assistant

    @Composable
    fun shown(all: List<ChatConversation>): List<ChatConversation> =
        remember(all, ids, assistant) { if (ids.isEmpty() && !assistant) all else all.filter { (it.id in ids) == assistant } }

    fun label(id: String): String? = name.takeIf { id in ids }

    fun isAssistant(id: String) = id in ids

    /** Returns false if chats are not being picked. */
    fun pick(id: String): Boolean {
        val now = picked ?: return false
        onPick(if (id in now) now - id else now + id)
        return true
    }

    fun move(chats: Collection<String>, toAssistant: Boolean) {
        scope.launch { kinds?.move(chats, toAssistant) }
        onPick(null)
    }
}

@Composable
internal fun rememberDrawerKinds(kinds: ChatKinds?, open: String?): DrawerKinds {
    val scope = rememberCoroutineScope()
    val ids by remember(kinds) { kinds?.assistant ?: flowOf(emptySet()) }.collectAsState(emptySet())
    var assistant by rememberSaveable { mutableStateOf(false) }
    var picked by remember { mutableStateOf<Set<String>?>(null) }
    // The list with the open chat is the one to see, also when that chat moves over.
    LaunchedEffect(open, open in ids) { if (open != null) assistant = open in ids }
    return DrawerKinds(
        kinds, scope, ids, stringResource(R.string.kind_assistant), picked, assistant,
        onTab = { assistant = it; picked = null }, onPick = { picked = it },
    )
}

@Composable
internal fun DrawerKindTabs(kinds: DrawerKinds, empty: Boolean) {
    if (!kinds.visible) return
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            listOf(R.string.kind_chats, R.string.kind_assistant).forEachIndexed { index, title ->
                SegmentedButton(
                    selected = kinds.assistant == (index == 1), onClick = { kinds.onTab(index == 1) },
                    shape = SegmentedButtonDefaults.itemShape(index, 2), icon = {},
                ) { Text(stringResource(title), maxLines = 1) }
            }
        }
        val picked = kinds.picked
        if (picked != null) Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { kinds.onPick(null) }) { Text(stringResource(R.string.cancel)) }
            Spacer(Modifier.weight(1f))
            TextButton(onClick = { kinds.move(picked, !kinds.assistant) }, enabled = picked.isNotEmpty()) {
                Text(pluralStringResource(if (kinds.assistant) R.plurals.kind_move_to_chats else R.plurals.kind_move_to_assistant, picked.size, picked.size))
            }
        } else if (empty && kinds.assistant) Text(
            stringResource(R.string.kind_empty), Modifier.padding(16.dp),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(4.dp))
    }
}

@Composable
internal fun DrawerPick(kinds: DrawerKinds, id: String) {
    val picked = kinds.picked ?: return
    // The row itself takes the tap.
    Checkbox(checked = id in picked, onCheckedChange = null, modifier = Modifier.padding(end = 12.dp).size(20.dp))
}

/** What can be done with one chat of the list. */
@Composable
internal fun DrawerConversationMenu(
    conversation: ChatConversation,
    kinds: DrawerKinds,
    enabled: Boolean,
    deleteEnabled: Boolean,
    synced: Boolean,
    dismiss: () -> Unit,
    onPin: () -> Unit,
    onTitle: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    val item = @Composable { title: Int, icon: ImageVector, action: () -> Unit ->
        NoirDropdownMenuItem(
            text = { Text(stringResource(title)) }, leadingIcon = { Icon(icon, contentDescription = null) }, enabled = enabled,
            onClick = { dismiss(); action() },
        )
    }
    if (conversation.isPinned) item(R.string.unpin_conversation, Icons.Outlined.PushPin, onPin)
    else item(R.string.pin_conversation, Icons.Rounded.PushPin, onPin)
    item(R.string.generate_title, Icons.Rounded.Refresh, onTitle)
    item(R.string.rename, Icons.Rounded.Edit, onRename)
    val assistant = kinds.isAssistant(conversation.id)
    item(if (assistant) R.string.kind_to_chats else R.string.kind_to_assistant, if (assistant) Icons.Rounded.Forum else Icons.Rounded.Assistant) {
        kinds.move(listOf(conversation.id), !assistant)
    }
    item(R.string.kind_pick, Icons.Rounded.Checklist) { kinds.onPick(setOf(conversation.id)) }
    val color = MaterialTheme.colorScheme.error.copy(alpha = if (deleteEnabled) 1f else 0.5f)
    NoirDropdownMenuItem(
        text = { Text(stringResource(if (synced) R.string.peer_trash_action else R.string.delete), color = color) },
        leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null, tint = color) }, enabled = deleteEnabled,
        onClick = { dismiss(); onDelete() },
    )
}
