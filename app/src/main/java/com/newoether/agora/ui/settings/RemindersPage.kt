package com.newoether.agora.ui.settings

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.helper.Appointment
import com.newoether.agora.helper.shown
import com.newoether.agora.reminders.ReminderNotifier
import com.newoether.agora.reminders.Reminders
import com.newoether.agora.reminders.Repeat
import com.newoether.agora.planner.Planner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDateTime

/** NOIR's own reminders: what is due, what comes, and a new one by hand. */
@Composable
internal fun RemindersPage(onBack: () -> Unit) = CollapsingSettingsScaffold(title = stringResource(R.string.reminders_title), onBack = onBack) {
    RemindersList()
    Spacer(Modifier.height(24.dp))
}

@Composable
internal fun RemindersList() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val reminders = remember { Reminders.of(context) }
    val known by reminders.state.collectAsState()
    val all = known.filterNot { it.planned }
    var writing by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(Unit) { reminders.all() }
        SettingsGroupColumn {
            SettingsGroup(items = listOf {
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.reminders_add)) }, leadingContent = { Icon(Icons.Rounded.Add, null, tint = MaterialTheme.colorScheme.primary) },
                    modifier = Modifier.clickable { writing = true },
                )
            })
            if (all.isEmpty()) ProfileHint(R.string.reminders_empty) else SettingsGroup(items = all.map { each ->
                {
                    val time = Appointment(each.text, each.at).shown() + if (each.repeat == Repeat.NONE) "" else " \u21bb"
                    SettingsItem(
                        headlineContent = { Text(each.text) },
                        supportingContent = { Text(listOf(time, each.from).filter { it.isNotEmpty() }.joinToString("\n"), color = if (each.told) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant) },
                        trailingContent = {
                            Row {
                                TextButton({ pick(context, reminders.here().plusHours(1)) { at -> scope.launch { reminders.later(each.id, at); reminders.due() } } }) { Text(stringResource(R.string.reminders_snooze)) }
                                if (each.told) TextButton({ scope.launch(Dispatchers.IO) { Planner.of(context).run { answered(reminders.done(each.id)); plan() } } }) { Text(stringResource(R.string.reminders_done)) }
                                else TextButton({ scope.launch { reminders.remove(each.id) } }) { Text(stringResource(R.string.reminders_remove)) }
                            }
                        },
                    )
                }
            })
            if (!ReminderNotifier.exact(context)) SettingsGroup(items = listOf {
                SettingsItem(
                    headlineContent = { Text(stringResource(R.string.reminders_exact)) }, supportingContent = { Text(stringResource(R.string.reminders_exact_desc)) },
                    leadingContent = { Icon(Icons.Rounded.Schedule, null, tint = MaterialTheme.colorScheme.primary) },
                    modifier = Modifier.clickable {
                        if (android.os.Build.VERSION.SDK_INT >= 31) runCatching { context.startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.fromParts("package", context.packageName, null))) }
                    },
                )
            })
        }
    if (writing) {
        var text by rememberSaveable { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { writing = false }, title = { Text(stringResource(R.string.reminders_add)) },
            text = { OutlinedTextField(text, { text = it.take(300) }, label = { Text(stringResource(R.string.reminders_what)) }) },
            confirmButton = {
                TextButton({ pick(context, reminders.here().plusHours(1)) { at -> writing = false; scope.launch { reminders.add(text, at); reminders.due() } } }, enabled = text.isNotBlank()) { Text(stringResource(R.string.reminders_when)) }
            },
            dismissButton = { TextButton({ writing = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

internal fun pick(context: Context, start: LocalDateTime, chosen: (LocalDateTime) -> Unit) = DatePickerDialog(context, { _, year, month, day ->
    TimePickerDialog(context, { _, hour, minute -> chosen(LocalDateTime.of(year, month + 1, day, hour, minute)) }, start.hour, start.minute, DateFormat.is24HourFormat(context)).show()
}, start.year, start.monthValue - 1, start.dayOfMonth).show()
