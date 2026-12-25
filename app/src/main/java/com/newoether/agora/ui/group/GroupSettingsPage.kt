package com.newoether.agora.ui.group

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.data.modelAliasDisplayName
import com.newoether.agora.group.AiState
import com.newoether.agora.group.GroupChats
import com.newoether.agora.group.GroupException
import com.newoether.agora.group.GroupHome
import com.newoether.agora.group.GroupKind
import com.newoether.agora.group.GroupPort
import com.newoether.agora.group.GroupSeat
import com.newoether.agora.group.GroupSettings
import com.newoether.agora.group.HostedGroup
import com.newoether.agora.group.label
import com.newoether.agora.ui.settings.CollapsingSettingsScaffold
import com.newoether.agora.ui.settings.SettingsGroup
import com.newoether.agora.ui.settings.SettingsGroupColumn
import com.newoether.agora.ui.settings.SettingsItem
import java.util.Calendar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun GroupSettingsPage(models: GroupModels, groups: GroupChats, seat: GroupSeat, onGone: () -> Unit, onBack: () -> Unit) {
    val view by seat.view.collectAsState()
    val hosted by groups.home.groups.collectAsState()
    val mine = hosted[view.seat.group]?.takeIf { it.own == view.seat.member }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val settings = view.seat.settings
    var problem by remember { mutableStateOf<String?>(null) }
    var allowing by remember { mutableStateOf<GroupKind?>(null) }
    var shown by remember { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }
    var leaving by remember { mutableStateOf(false) }
    val other = stringResource(R.string.group_failed_other)
    fun tried(what: suspend () -> Unit) {
        problem = null
        scope.launch {
            try { what() } catch (cancelled: CancellationException) { throw cancelled } catch (refused: GroupException) { problem = refused.message } catch (_: Exception) { problem = other }
        }
    }
    fun set(next: GroupSettings) = tried { withContext(Dispatchers.IO) { seat.settings(next) } }

    CollapsingSettingsScaffold(title = view.seat.title, onBack = onBack) {
        SettingsGroupColumn {
            problem?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp)) }
            if (mine != null) HostSection(groups, mine, ::tried)
            val nobody: List<@Composable () -> Unit> = listOf { SettingsItem(headlineContent = { Text(stringResource(R.string.group_not_connected)) }) }
            val people: List<@Composable () -> Unit> = view.people.map { person -> {
                val state = when (person.aiState) {
                    "on" -> R.string.group_ai_online
                    "waits" -> R.string.group_ai_waits
                    "muted" -> R.string.group_ai_muted
                    else -> R.string.group_ai_off
                }
                SettingsItem(
                    headlineContent = { Text(person.name + if (person.id == view.seat.member) " (${stringResource(R.string.group_you)})" else "") },
                    supportingContent = {
                        Column {
                            if (person.ai.isNotEmpty()) Text("${person.ai}: ${stringResource(state)}")
                            if (person.state == "waits") Text(stringResource(R.string.group_waiting))
                            if (mine != null) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                val muted = mine.members.find { it.id == person.id }?.muted == true
                                if (person.state == "waits") TextButton(onClick = { tried { groups.home.admit(mine.id, person.id) } }) { Text(stringResource(R.string.group_let_in)) }
                                else if (person.ai.isNotEmpty()) TextButton(onClick = { tried { groups.home.mute(mine.id, person.id, !muted) } }) {
                                    Text(stringResource(if (muted) R.string.group_unmute else R.string.group_mute))
                                }
                                if (person.id != mine.own) TextButton(onClick = { tried { groups.home.remove(mine.id, person.id) } }) { Text(stringResource(R.string.group_remove)) }
                            }
                        }
                    },
                )
            } }
            SettingsGroup(title = stringResource(R.string.group_people), items = people.ifEmpty { nobody })
            if (view.seat.ai.isNotEmpty()) {
                if (view.ai != AiState.OFF) SettingsGroup(
                    title = stringResource(R.string.group_allow_for),
                    items = GroupKind.entries.filter { settings.has(it) }.map { kind -> {
                        val until = view.grants.find { it.kind == kind }?.until
                        SettingsItem(
                            headlineContent = { Text(stringResource(kind.label)) },
                            supportingContent = { Text(until?.let { com.newoether.agora.group.GroupService.minutes(it - SystemClock.elapsedRealtime()) } ?: stringResource(R.string.group_asked_each_time)) },
                            modifier = Modifier.clickable { allowing = kind },
                        )
                    } },
                )
                SettingsGroup(title = stringResource(R.string.group_answers), items = listOf("mention" to R.string.group_answers_mention, "people" to R.string.group_answers_people, "all" to R.string.group_answers_all)
                    .map { (key, label) -> { Choice(label, null, settings.answers == key) { set(settings.copy(answers = key)) } } })
                SettingsGroup(title = stringResource(R.string.group_may_use), items = kindSwitches(settings, ::set))
                Hint(stringResource(R.string.group_always_asked))
                SettingsGroup(title = view.seat.ai, items = listOf(
                    {
                        val aliases by models.aliases.collectAsState()
                        val custom by models.custom.collectAsState()
                        SettingsItem(
                            headlineContent = { Text(stringResource(R.string.group_model)) },
                            supportingContent = { Text(if (settings.model.isEmpty()) stringResource(R.string.group_model_app) else modelAliasDisplayName(settings.model, aliases, custom)) },
                            modifier = Modifier.clickable { picking = true },
                        )
                    },
                    { SwitchItem(R.string.group_own_prompt, R.string.group_own_prompt_desc, settings.prompt) { set(settings.copy(prompt = it)) } },
                    {
                        val nothing = stringResource(R.string.group_prompt_empty)
                        SettingsItem(
                            headlineContent = { Text(stringResource(R.string.group_prompt_show)) }, supportingContent = { Text(stringResource(R.string.group_prompt_show_desc)) },
                            modifier = Modifier.clickable { tried { shown = models.prompt(settings.model).ifBlank { nothing } } },
                        )
                    },
                ))
                var about by remember { mutableStateOf(settings.about) }
                Field(about, { about = it.take(2_000) }, stringResource(R.string.group_about), stringResource(R.string.group_about_desc), lines = 3)
                if (about.trim() != settings.about) TextButton(onClick = { set(settings.copy(about = about.trim())) }) { Text(stringResource(R.string.save)) }
                SettingsGroup(title = stringResource(R.string.group_phone), items = listOf {
                    SwitchItem(R.string.group_screen_on, R.string.group_screen_on_desc, settings.screenOn) { set(settings.copy(screenOn = it)) }
                })
                Hint(stringResource(R.string.group_leaving_desc))
            }
            SettingsGroup(title = "", items = listOf {
                SettingsItem(
                    headlineContent = { Text(stringResource(if (mine != null) R.string.group_delete else R.string.group_leave), color = MaterialTheme.colorScheme.error) },
                    supportingContent = { Text(stringResource(if (mine != null) R.string.group_delete_desc else R.string.group_leave_desc)) },
                    modifier = Modifier.clickable { leaving = true },
                )
            })
        }
    }

    allowing?.let { kind -> AllowDialog(kind, onAllow = { seat.allow(kind, it); allowing = null }, onClose = { allowing = null }) }
    shown?.let { text ->
        AlertDialog(onDismissRequest = { shown = null }, title = { Text(stringResource(R.string.group_prompt_show)) },
            text = { SelectionContainer { Text(text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) } },
            confirmButton = { TextButton(onClick = { shown = null }) { Text(stringResource(R.string.ok)) } })
    }
    if (picking) ModelDialog(models, onPick = { set(settings.copy(model = it)); picking = false }, onClose = { picking = false })
    if (leaving) AlertDialog(
        onDismissRequest = { leaving = false }, title = { Text(stringResource(if (mine != null) R.string.group_delete else R.string.group_leave)) },
        text = { Text(stringResource(if (mine != null) R.string.group_delete_desc else R.string.group_leave_desc)) },
        confirmButton = { TextButton(onClick = { leaving = false; tried { groups.forget(seat.id); onGone() } }) { Text(stringResource(if (mine != null) R.string.group_delete else R.string.group_leave)) } },
        dismissButton = { TextButton(onClick = { leaving = false }) { Text(stringResource(R.string.cancel)) } },
    )
}

/** Everything that only the host decides. */
@Composable
private fun HostSection(groups: GroupChats, group: HostedGroup, tried: (suspend () -> Unit) -> Unit) {
    val context = LocalContext.current
    val portProblem by groups.portProblem.collectAsState()
    var warning by remember { mutableStateOf(false) }
    var inviting by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var limiting by remember { mutableStateOf(false) }
    portProblem?.let { Text(stringResource(R.string.group_port_used, it), color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp)) }
    SettingsGroup(title = stringResource(R.string.group_you_host), items = buildList {
        add { SwitchItem(R.string.group_is_open, R.string.group_is_open_desc, group.open) { on -> tried { withContext(Dispatchers.IO) { groups.home.open(group.id, on) } } } }
        if (group.open) add {
            SettingsItem(headlineContent = { Text(stringResource(R.string.group_invite)) }, supportingContent = { Text(stringResource(R.string.group_invite_desc)) },
                modifier = Modifier.clickable { inviting = true })
        }
        add { SwitchItem(R.string.group_ask_join, R.string.group_ask_join_desc, group.askJoin) { on -> tried { groups.home.rules(group.id, askJoin = on) } } }
        add { SwitchItem(R.string.group_internet, R.string.group_internet_desc, group.internet) { on -> if (on) warning = true else tried { groups.home.rules(group.id, internet = false) } } }
        add {
            SettingsItem(headlineContent = { Text(stringResource(R.string.group_limit)) }, supportingContent = { Text(stringResource(R.string.group_limit_desc, group.aiLimit)) },
                modifier = Modifier.clickable { limiting = true })
        }
        add {
            SettingsItem(headlineContent = { Text(stringResource(R.string.group_port)) }, supportingContent = { Text(stringResource(R.string.group_port_desc)) },
                modifier = Modifier.clickable { editing = !editing })
        }
    })
    if (editing) {
        val port = remember { groups.port() }
        var number by remember { mutableStateOf(port.port.toString()) }
        var addresses by remember { mutableStateOf(port.addresses.joinToString("\n")) }
        Hint(stringResource(R.string.group_port_long))
        Field(number, { number = it.filter(Char::isDigit).take(5) }, stringResource(R.string.group_port_number))
        Field(addresses, { addresses = it }, stringResource(R.string.group_addresses), stringResource(R.string.group_addresses_desc), lines = 3)
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { runCatching { number = GroupPort.freePort().toString() } }) { Text(stringResource(R.string.group_port_other)) }
            Button(onClick = {
                tried { groups.setPort(number.toIntOrNull() ?: 0, addresses.lines().map(String::trim).filter(String::isNotEmpty)); editing = false }
            }) { Text(stringResource(R.string.save)) }
        }
    }
    Hint(stringResource(R.string.group_battery))
    if (warning) InternetWarning(onYes = { warning = false; tried { groups.home.rules(group.id, internet = true) } }, onNo = { warning = false })
    if (limiting) AlertDialog(
        onDismissRequest = { limiting = false }, title = { Text(stringResource(R.string.group_limit)) },
        text = { NumberChips(listOf(1, 2, 4, 6, 10, 20, 50), group.aiLimit) { count -> limiting = false; tried { groups.home.rules(group.id, aiLimit = count) } } },
        confirmButton = { TextButton(onClick = { limiting = false }) { Text(stringResource(R.string.cancel)) } },
    )
    if (inviting) {
        var uses by remember { mutableStateOf(1) }
        var hours by remember { mutableStateOf(24) }
        AlertDialog(
            onDismissRequest = { inviting = false }, title = { Text(stringResource(R.string.group_invite)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.group_invite_long))
                    Text(stringResource(R.string.group_invite_people), style = MaterialTheme.typography.labelLarge)
                    NumberChips(listOf(1, 2, 5, 10, GroupHome.MOST_MEMBERS - 1), uses) { uses = it }
                    Text(stringResource(R.string.group_invite_hours), style = MaterialTheme.typography.labelLarge)
                    NumberChips(listOf(1, 24, 72, 168, 720), hours) { hours = it }
                }
            },
            confirmButton = {
                Row {
                    fun make(then: (String) -> Unit) {
                        inviting = false
                        tried {
                            val link = withContext(Dispatchers.IO) { groups.invite(group.id, uses, hours) }
                            then(link)
                        }
                    }
                    TextButton(onClick = { make { copySecretly(context, it) } }) { Text(stringResource(R.string.copy)) }
                    TextButton(onClick = {
                        make { context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, it), null)) }
                    }) { Text(stringResource(R.string.group_invite_send)) }
                }
            },
            dismissButton = { TextButton(onClick = { inviting = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** The link lets somebody in, so the clipboard preview must not show it. */
private fun copySecretly(context: Context, link: String) {
    val clip = ClipData.newPlainText("", link)
    clip.description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
    context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(clip)
}

@Composable
private fun AllowDialog(kind: GroupKind, onAllow: (Int) -> Unit, onClose: () -> Unit) = AlertDialog(
    onDismissRequest = onClose, title = { Text(stringResource(kind.label)) },
    text = {
        // Another app that draws over this window must not be able to steer the tap.
        val window = LocalView.current
        SideEffect { window.rootView.filterTouchesWhenObscured = true }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(when (kind) { GroupKind.ALL -> R.string.group_all_warning; GroupKind.PERSONAL -> R.string.group_personal_warning; else -> R.string.group_allow_desc }))
            DurationButtons(if (kind == GroupKind.ALL) GroupSeat.ALL_MINUTES else GroupSeat.UNTIL_MINUTES, true, onAllow)
        }
    },
    confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.cancel)) } },
)

/** 5, 15, 30 or 60 minutes, or until a time that is not further away than [most] minutes. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun DurationButtons(most: Int, enabled: Boolean, onPick: (Int) -> Unit) {
    var clock by remember { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(5, 15, 30, 60).forEach { minutes -> OutlinedButton(enabled = enabled, onClick = { onPick(minutes) }) { Text("$minutes min") } }
        OutlinedButton(enabled = enabled, onClick = { clock = true }) { Text(stringResource(R.string.group_until)) }
    }
    if (clock) {
        val now = remember { Calendar.getInstance() }
        val state = rememberTimePickerState(initialHour = (now.get(Calendar.HOUR_OF_DAY) + 1) % 24, initialMinute = now.get(Calendar.MINUTE))
        val minutes = minutesUntil(now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE), state.hour * 60 + state.minute)
        AlertDialog(
            onDismissRequest = { clock = false }, title = { Text(stringResource(R.string.group_until)) },
            text = { Column { TimeInput(state); if (minutes > most) Text(stringResource(R.string.group_until_most, most / 60), color = MaterialTheme.colorScheme.error) } },
            confirmButton = { TextButton(enabled = minutes <= most, onClick = { clock = false; onPick(minutes) }) { Text(stringResource(R.string.ok)) } },
            dismissButton = { TextButton(onClick = { clock = false }) { Text(stringResource(R.string.cancel)) } },
        )
    }
}

/** Minutes from [now] to the next [then], both as minutes of a day. */
internal fun minutesUntil(now: Int, then: Int): Int = ((then - now + 1440) % 1440).let { if (it == 0) 1440 else it }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NumberChips(numbers: List<Int>, chosen: Int, onPick: (Int) -> Unit) = FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    numbers.forEach { FilterChip(selected = it == chosen, onClick = { onPick(it) }, label = { Text("$it") }) }
}

@Composable
private fun ModelDialog(models: GroupModels, onPick: (String) -> Unit, onClose: () -> Unit) {
    val enabled by models.enabled.collectAsState()
    val aliases by models.aliases.collectAsState()
    val custom by models.custom.collectAsState()
    val names = remember(enabled, aliases, custom) { enabled.map { it to modelAliasDisplayName(it, aliases, custom) }.sortedBy { it.second.lowercase() } }
    AlertDialog(
        onDismissRequest = onClose, title = { Text(stringResource(R.string.group_model)) },
        text = {
            LazyColumn(Modifier.heightIn(max = 420.dp)) {
                item { TextButton(onClick = { onPick("") }) { Text(stringResource(R.string.group_model_app)) } }
                items(names, key = { it.first }) { (id, name) -> TextButton(onClick = { onPick(id) }) { Text(name) } }
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text(stringResource(R.string.cancel)) } },
    )
}
