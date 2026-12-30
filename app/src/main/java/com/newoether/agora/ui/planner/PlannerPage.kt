package com.newoether.agora.ui.planner

import android.Manifest
import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Upload
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.helper.Appointment
import com.newoether.agora.helper.shown
import com.newoether.agora.planner.Ics
import com.newoether.agora.planner.IcsFile
import com.newoether.agora.planner.PhoneEvents
import com.newoether.agora.planner.Planner
import com.newoether.agora.planner.PlannerState
import com.newoether.agora.planner.Todo
import com.newoether.agora.planner.FORM
import com.newoether.agora.ui.settings.CollapsingSettingsScaffold
import com.newoether.agora.ui.settings.ProfileHint
import com.newoether.agora.ui.settings.RemindersList
import com.newoether.agora.ui.settings.SettingsGroup
import com.newoether.agora.ui.settings.SettingsGroupColumn
import com.newoether.agora.ui.settings.SettingsItem
import com.newoether.agora.ui.settings.pick
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.time.LocalDate
import java.time.LocalDateTime

/** Writes in the background and sets the reminders anew. */
internal fun CoroutineScope.change(planner: Planner, work: (Planner) -> Unit) = launch(Dispatchers.IO) {
    try { work(planner); planner.plan() } catch (full: IllegalArgumentException) { DebugLog.w("Planner", "Not saved", full) }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PlannerPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val planner = remember { Planner.of(context) }
    val state by planner.state.collectAsState()
    var tab by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(Unit) { withContext(Dispatchers.IO) { planner.load() } }
    CollapsingSettingsScaffold(title = stringResource(R.string.planner_title), onBack = onBack) {
        SettingsGroupColumn {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(R.string.planner_calendar, R.string.planner_todos, R.string.reminders_title, R.string.planner_more).forEachIndexed { index, name -> FilterChip(tab == index, { tab = index }, { Text(stringResource(name)) }) }
            }
        }
        when (tab) {
            0 -> CalendarPart(planner, state)
            1 -> TodoPart(planner, state)
            2 -> RemindersList()
            else -> MorePart(planner, state)
        }
        Spacer(Modifier.height(24.dp))
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TodoPart(planner: Planner, state: PlannerState) {
    val scope = rememberCoroutineScope()
    val lists = state.todos.map { it.list }.filter { it.isNotEmpty() }.distinct().sorted()
    var list by rememberSaveable { mutableStateOf("") }
    var text by rememberSaveable { mutableStateOf("") }
    var edit by remember { mutableStateOf<Todo?>(null) }
    if (list.isNotEmpty() && list !in lists) list = ""
    SettingsGroupColumn {
        if (lists.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(list.isEmpty(), { list = "" }, { Text(stringResource(R.string.planner_all)) })
            for (each in lists) FilterChip(list == each, { list = each }, { Text(each) })
        }
        fun add() { val new = text; if (new.isNotBlank()) { text = ""; scope.change(planner) { it.put(Todo(0, new, list)) } } }
        OutlinedTextField(
            text, { text = it.take(500) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.planner_todo_new)) }, singleLine = true,
            trailingIcon = { IconButton(::add, enabled = text.isNotBlank()) { Icon(Icons.Rounded.Add, stringResource(R.string.planner_todo_new)) } },
            keyboardActions = androidx.compose.foundation.text.KeyboardActions { add() },
        )
        val shown = state.todos.filter { list.isEmpty() || it.list == list }
        val open = shown.filter { !it.done }.sortedBy { it.due.ifEmpty { "9999" } }
        val done = shown.filter { it.done }.asReversed().take(100)
        if (open.isEmpty()) ProfileHint(R.string.planner_todo_empty)
        for (part in listOf(open, done)) if (part.isNotEmpty()) SettingsGroup(title = if (part === done) stringResource(R.string.reminders_done) else null, items = part.map { todo ->
            {
                val late = !todo.done && todo.dueAt()?.let { if ('T' in todo.due) it.isBefore(LocalDateTime.now()) else it.toLocalDate().isBefore(LocalDate.now()) } == true
                val below = listOf(if (todo.due.isEmpty()) "" else Appointment("", todo.due).shown(), if (list.isEmpty()) todo.list else "").filter { it.isNotEmpty() }.joinToString(" \u00b7 ")
                SettingsItem(
                    headlineContent = { Text(todo.text, textDecoration = if (todo.done) TextDecoration.LineThrough else null) },
                    supportingContent = below.takeIf { it.isNotEmpty() }?.let { { Text(it, color = if (late) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) } },
                    leadingContent = { Checkbox(todo.done, { on -> scope.change(planner) { it.tick(todo.id, on) } }) },
                    modifier = Modifier.clickable { edit = todo },
                )
            }
        })
        if (done.isNotEmpty()) TextButton({ scope.change(planner) { it.drop { one -> one.done && (list.isEmpty() || one.list == list) } } }) { Text(stringResource(R.string.planner_todo_clear)) }
    }
    edit?.let { old -> TodoDialog(old, { edit = null }, { new -> edit = null; scope.change(planner) { it.put(new) } }) { edit = null; scope.change(planner) { it.drop { one -> one.id == old.id } } } }
}

@Composable
private fun TodoDialog(old: Todo, onClose: () -> Unit, onSave: (Todo) -> Unit, onRemove: () -> Unit) {
    val context = LocalContext.current
    var new by remember(old.id) { mutableStateOf(old) }
    AlertDialog(
        onDismissRequest = onClose, title = { Text(stringResource(R.string.planner_edit)) },
        text = {
            androidx.compose.foundation.layout.Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(new.text, { new = new.copy(text = it.take(500)) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.planner_name)) })
                OutlinedTextField(new.list, { new = new.copy(list = it.take(60)) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.planner_list)) }, singleLine = true)
                androidx.compose.foundation.layout.Row {
                    TextButton({ pick(context, new.dueAt() ?: LocalDateTime.now().plusHours(1)) { new = new.copy(due = it.format(FORM)) } }) { Text(if (new.due.isEmpty()) stringResource(R.string.planner_due) else Appointment("", new.due).shown()) }
                    if (new.due.isNotEmpty()) IconButton({ new = new.copy(due = "") }) { Icon(Icons.Rounded.Close, stringResource(R.string.reminders_remove)) }
                }
                TextButton(onRemove) { Text(stringResource(R.string.reminders_remove), color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = { TextButton({ onSave(new.copy(text = new.text.trim(), list = new.list.trim())) }, enabled = new.text.isNotBlank()) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClose) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun MorePart(planner: Planner, state: PlannerState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var read by remember { mutableStateOf<IcsFile?>(null) }
    var said by remember { mutableStateOf<String?>(null) }
    val wrong = stringResource(R.string.planner_import_wrong)
    val saved = stringResource(R.string.planner_exported)
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { given -> if (given) scope.change(planner) { it.update { old -> old.copy(phone = true) } } }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch { read = withContext(Dispatchers.IO) { runCatching { Ics.read(text(context, uri))?.let(planner::fresh)?.also { planner.load() } }.getOrNull() }; said = if (read == null) wrong else null }
    }
    val write = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/calendar")) { uri ->
        if (uri != null) scope.launch {
            val good = withContext(Dispatchers.IO) { runCatching { planner.load().let { all -> checkNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(Ics.write(all.events, all.todos).encodeToByteArray()) } } }.isSuccess }
            said = if (good) saved else wrong
        }
    }
    SettingsGroupColumn {
        SettingsGroup(items = listOf(
            { Choice(R.string.planner_own, R.string.planner_own_desc, state.own) { on -> scope.change(planner) { it.update { old -> old.copy(own = on) } } } },
            { Choice(R.string.planner_phone, R.string.planner_phone_desc, state.phone) { on -> if (on && !PhoneEvents.allowed(context)) permission.launch(Manifest.permission.READ_CALENDAR) else scope.change(planner) { it.update { old -> old.copy(phone = on) } } } },
        ))
        SettingsGroup(items = listOf(
            { SettingsItem(headlineContent = { Text(stringResource(R.string.planner_import)) }, supportingContent = { Text(stringResource(R.string.planner_import_desc)) }, leadingContent = { Icon(Icons.Rounded.Download, null, tint = MaterialTheme.colorScheme.primary) }, modifier = Modifier.clickable { open.launch(arrayOf("text/calendar", "application/ics", "text/plain", "application/octet-stream")) }) },
            { SettingsItem(headlineContent = { Text(stringResource(R.string.planner_export)) }, supportingContent = { Text(stringResource(R.string.planner_export_desc)) }, leadingContent = { Icon(Icons.Rounded.Upload, null, tint = MaterialTheme.colorScheme.primary) }, modifier = Modifier.clickable { write.launch("NOIR-${LocalDate.now()}.ics") }) },
        ))
        said?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
    }
    read?.let { file ->
        AlertDialog(
            onDismissRequest = { read = null }, title = { Text(stringResource(R.string.planner_import)) },
            text = {
                val lines = listOf(stringResource(R.string.planner_import_ask, file.events.size, file.todos.size)) + file.events.take(5).map { "${it.title}, ${it.time.shown()}" } + if (file.odd > 0) listOf(stringResource(R.string.planner_import_odd, file.odd)) else emptyList()
                Text(lines.joinToString("\n"))
            },
            confirmButton = { TextButton({ read = null; scope.change(planner) { it.bring(file) } }, enabled = file.events.size + file.todos.size > 0) { Text(stringResource(R.string.planner_import_go)) } },
            dismissButton = { TextButton({ read = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun Choice(title: Int, description: Int, on: Boolean, onChange: (Boolean) -> Unit) = SettingsItem(
    headlineContent = { Text(stringResource(title)) }, supportingContent = { Text(stringResource(description)) }, trailingContent = { Switch(on, onChange) }, modifier = Modifier.clickable { onChange(!on) },
)

/** At most 10 MB, because the file comes from somewhere else. */
private fun text(context: Context, uri: Uri): String = checkNotNull(context.contentResolver.openInputStream(uri)).use { from ->
    val all = ByteArrayOutputStream()
    val part = ByteArray(64 * 1024)
    while (true) {
        val size = from.read(part)
        if (size < 0) break
        all.write(part, 0, size)
        require(all.size() <= 10 * 1024 * 1024) { "The file is too large." }
    }
    all.toString("UTF-8")
}
