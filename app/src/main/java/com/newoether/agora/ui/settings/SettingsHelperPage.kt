package com.newoether.agora.ui.settings

import android.Manifest
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.NotificationsPaused
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.assistant.DeviceReplies
import com.newoether.agora.assistant.NoirNotificationService
import com.newoether.agora.data.repository.SettingsRepository
import com.newoether.agora.helper.HelperOptions
import com.newoether.agora.helper.HelperService
import com.newoether.agora.helper.Mode
import com.newoether.agora.helper.QuietTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Appointments and questions in new messages: what is looked at, by which model, and what may happen without a question. */
@Composable
internal fun SettingsHelperPage(service: HelperService, settings: SettingsRepository, visit: Int, openAccess: () -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state by service.helper.state.collectAsState()
    val options = state.options
    var list by rememberSaveable { mutableStateOf(false) }
    var quiet by rememberSaveable { mutableStateOf(false) }
    // Something that waits until the user has agreed to a model on the internet.
    var agree by remember { mutableStateOf<Pair<String, HelperOptions>?>(null) }
    var reminders by rememberSaveable { mutableStateOf(false) }
    if (reminders) {
        BackHandler { reminders = false }
        RemindersPage { reminders = false }
        return
    }
    if (list) {
        BackHandler { list = false }
        HelperCards(service, null, null) { list = false }
        return
    }
    fun save(new: HelperOptions) { scope.launch { service.helper.options { new.copy(quiet = it.quiet) } } }
    /** Before anything is read, the user knows where the texts go. */
    fun change(new: HelperOptions) {
        val used = listOfNotNull(new.reads ?: settings.selectedModel.value, (new.writes ?: settings.selectedModel.value).takeIf { new.replies })
        val online = used.firstNotNullOfOrNull { model -> service.online(model)?.takeIf { it !in new.agreed } }
        if (new.on && online != null) agree = online to new else save(new)
    }
    val calendar = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }
    val allowed = remember(visit) { NoirNotificationService.isAllowed(context) }
    CollapsingSettingsScaffold(title = stringResource(R.string.helper_title), onBack = onBack) {
        SettingsGroupColumn {
            val waiting = state.cards.count { it.open }
            SettingsGroup(items = listOf(
                { Entry(Icons.Rounded.Inbox, stringResource(R.string.helper_list), if (waiting == 0) stringResource(R.string.helper_empty) else stringResource(R.string.helper_waiting, waiting)) { list = true } },
                { Entry(Icons.Rounded.Schedule, stringResource(R.string.reminders_title), stringResource(R.string.reminders_empty_short)) { reminders = true } },
            ))
            SettingsGroup(items = listOf(
                {
                    val modes = listOf(Mode.OFF to R.string.helper_off, Mode.ASK to R.string.helper_ask, Mode.AUTO to R.string.helper_auto).map { (mode, text) -> mode.name to stringResource(text) }
                    SpeechDropdownItem(
                        title = stringResource(R.string.helper_appointments), description = stringResource(R.string.helper_appointments_desc), icon = Icons.Rounded.CalendarMonth,
                        selectedLabel = modes.first { it.first == options.appointments.name }.second, options = modes, selectedKey = options.appointments.name,
                        onSelect = { mode ->
                            if (mode != Mode.OFF.name && !service.book.ready) calendar.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR))
                            change(options.copy(appointments = Mode.valueOf(mode)))
                        },
                    )
                },
                { Toggle(null, stringResource(R.string.helper_snippet), stringResource(R.string.helper_snippet_desc), options.snippet) { save(options.copy(snippet = it)) } },
                { Toggle(Icons.AutoMirrored.Rounded.Reply, stringResource(R.string.helper_replies), stringResource(R.string.helper_replies_desc), options.replies) { change(options.copy(replies = it)) } },
                { Toggle(Icons.Rounded.Schedule, stringResource(R.string.reminders_found), stringResource(R.string.reminders_found_desc), options.tasks) { change(options.copy(tasks = it)) } },
            ))
            if (!allowed) SettingsGroup(items = listOf({ Entry(Icons.Rounded.Inbox, stringResource(R.string.helper_access), stringResource(R.string.helper_access_desc), openAccess) }))
            else {
                val apps by produceState(emptyList<Pair<String, String>>(), visit) { value = withContext(Dispatchers.IO) { DeviceReplies.candidates(context, options.apps, everything = true) } }
                if (apps.isNotEmpty()) SettingsGroup(title = stringResource(R.string.helper_apps), items = apps.map { (name, label) ->
                    { Toggle(null, label, null, name in options.apps) { on -> change(options.copy(apps = if (on) options.apps + name else options.apps - name)) } }
                })
            }
            val boxes = remember(visit) { service.mail.boxes() }
            if (boxes.isEmpty()) ProfileHint(R.string.helper_mail_none) else SettingsGroup(title = stringResource(R.string.helper_mails), items = boxes.map<Pair<String, String>, @Composable () -> Unit> { (id, label) ->
                { Toggle(null, label, null, id in options.mails) { on -> change(options.copy(mails = if (on) options.mails + id else options.mails - id)) } }
            } + {
                val every = listOf(15, 30, 60, 180).map { "$it" to stringResource(R.string.helper_minutes, it) }
                SpeechDropdownItem(
                    title = stringResource(R.string.helper_every), description = stringResource(R.string.helper_every_desc), icon = Icons.Rounded.Schedule,
                    selectedLabel = stringResource(R.string.helper_minutes, options.minutes), options = every, selectedKey = "${options.minutes}", onSelect = { save(options.copy(minutes = it.toInt())) },
                )
            })
            SettingsGroup(title = stringResource(R.string.helper_models), items = listOfNotNull(
                { AssistantModel(options.reads, { change(options.copy(reads = it)) }, settings, R.string.helper_reads, R.string.helper_reads_desc) },
                { AssistantModel(options.writes, { change(options.copy(writes = it)) }, settings, R.string.helper_writes, R.string.helper_writes_desc) },
                service.online(service.model(false))?.let { name ->
                    {
                        val known = name in options.agreed
                        Entry(Icons.Rounded.CloudUpload, stringResource(R.string.helper_online, name), stringResource(if (known || !options.on) R.string.helper_online_desc else R.string.helper_online_paused, name)) {
                            if (!known && options.on) agree = name to options
                        }
                    }
                },
            ))
            SettingsGroup(title = stringResource(R.string.helper_quiet), items = buildList<@Composable () -> Unit> {
                add { Entry(Icons.Rounded.NotificationsPaused, stringResource(R.string.helper_quiet_now), stringResource(R.string.helper_quiet_desc)) { quiet = true } }
                val now = System.currentTimeMillis()
                options.quiet.filter { it.until > now }.forEach { each -> add {
                    SettingsItem(
                        headlineContent = { Text(each.name) },
                        supportingContent = { Text(stringResource(R.string.helper_minutes_left, QuietTime.left(each.until, now).toMinutes().toInt() + 1)) },
                        trailingContent = { TextButton({ scope.launch { service.helper.loud(each) } }) { Text(stringResource(R.string.helper_quiet_end)) } },
                    )
                } }
                add { Toggle(null, stringResource(R.string.helper_rest), stringResource(R.string.helper_rest_desc), options.rest) { save(options.copy(rest = it)) } }
            })
            ProfileHint(R.string.helper_safe)
        }
        Spacer(Modifier.height(24.dp))
    }
    if (quiet) QuietDialog(service, null) { quiet = false }
    agree?.let { (name, new) ->
        AlertDialog(
            onDismissRequest = { agree = null }, title = { Text(stringResource(R.string.helper_online, name)) }, text = { Text(stringResource(R.string.helper_online_ask, name)) },
            confirmButton = { TextButton({ agree = null; change(new.copy(agreed = new.agreed + name)) }) { Text(stringResource(R.string.ears_online_go)) } },
            dismissButton = { TextButton({ agree = null }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

@Composable
private fun Entry(icon: ImageVector, title: String, description: String, onClick: () -> Unit) = SettingsItem(
    headlineContent = { Text(title) }, supportingContent = { Text(description) },
    leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) }, modifier = Modifier.clickable(onClick = onClick),
)

@Composable
private fun Toggle(icon: ImageVector?, title: String, description: String?, on: Boolean, onChange: (Boolean) -> Unit) = SettingsItem(
    headlineContent = { Text(title) }, supportingContent = description?.let { { Text(it) } },
    leadingContent = icon?.let { { Icon(it, null, tint = MaterialTheme.colorScheme.primary) } },
    trailingContent = { Switch(on, onChange) }, modifier = Modifier.clickable { onChange(!on) },
)
