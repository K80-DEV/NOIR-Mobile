package com.newoether.agora.ui.group

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.data.AgentName
import com.newoether.agora.data.CustomProviderConfig
import com.newoether.agora.di.AppContainer
import com.newoether.agora.group.AiState
import com.newoether.agora.group.GroupChats
import com.newoether.agora.group.GroupException
import com.newoether.agora.group.GroupInvite
import com.newoether.agora.group.GroupLink
import com.newoether.agora.group.GroupSeat
import com.newoether.agora.group.GroupSettings
import com.newoether.agora.ui.settings.CollapsingSettingsScaffold
import com.newoether.agora.ui.settings.SettingsAddItem
import com.newoether.agora.ui.settings.SettingsGroup
import com.newoether.agora.ui.settings.SettingsGroupColumn
import com.newoether.agora.ui.settings.SettingsItem
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

private const val LIST = ""
private const val JOIN = "join"
private const val CREATE = "create"
private const val SETTINGS = "settings/"

/** The models the user can choose for a group, and what their own system prompt gives away there. */
internal class GroupModels(
    val enabled: StateFlow<Set<String>>, val aliases: StateFlow<Map<String, String>>, val custom: StateFlow<List<CustomProviderConfig>>,
    val prompt: suspend (model: String) -> String,
) {
    constructor(container: AppContainer) : this(
        container.settingsRepository.enabledModels, container.settingsRepository.modelAliases, container.settingsRepository.customProviders,
        { container.groupAgent.ownPrompt(it, personal = false) },
    )
}

@Composable
internal fun GroupScreens(groups: GroupChats, models: GroupModels, opened: MutableStateFlow<String?>, keepScreenOn: (Boolean) -> Unit, onClose: () -> Unit) {
    var page by rememberSaveable { mutableStateOf(LIST) }
    var link by rememberSaveable { mutableStateOf("") }
    val fromOutside by opened.collectAsState()
    LaunchedEffect(fromOutside) {
        val target = fromOutside ?: return@LaunchedEffect
        opened.value = null
        if (target.startsWith(GroupInvite.PREFIX)) { link = target; page = JOIN } else if (groups.find(target) != null) page = target
    }
    val seats by groups.seats.collectAsState()
    val id = page.removePrefix(SETTINGS)
    val seat = seats.find { it.id == id }
    BackHandler(enabled = page != LIST) { page = if (page.startsWith(SETTINGS)) id else LIST }
    when {
        page == JOIN -> GroupJoinPage(groups, link, onDone = { page = it }, onBack = { page = LIST })
        page == CREATE -> GroupCreatePage(groups, onDone = { page = it }, onBack = { page = LIST })
        seat == null -> GroupListPage(groups, seats, onOpen = { page = it }, onJoin = { link = ""; page = JOIN }, onCreate = { page = CREATE }, onBack = onClose)
        page.startsWith(SETTINGS) -> GroupSettingsPage(models, groups, seat, onGone = { page = LIST }, onBack = { page = id })
        else -> GroupChatPage(groups, seat, keepScreenOn, onSettings = { page = SETTINGS + id }, onBack = { page = LIST })
    }
}

@Composable
private fun GroupListPage(
    groups: GroupChats, seats: List<GroupSeat>, onOpen: (String) -> Unit, onJoin: () -> Unit, onCreate: () -> Unit, onBack: () -> Unit,
) {
    val hosted by groups.home.groups.collectAsState()
    CollapsingSettingsScaffold(title = stringResource(R.string.group_title), onBack = onBack) {
        SettingsGroupColumn {
            if (!GroupLink.SUPPORTED) {
                Hint(stringResource(R.string.group_too_old))
                return@SettingsGroupColumn
            }
            if (seats.isNotEmpty()) SettingsGroup(title = stringResource(R.string.group_yours), items = seats.map { seat -> {
                val view by seat.view.collectAsState()
                val mine = hosted[view.seat.group]?.takeIf { it.own == view.seat.member }
                val state = listOfNotNull(
                    when { mine == null -> null; mine.open -> stringResource(R.string.group_hosted_open); else -> stringResource(R.string.group_hosted_closed) },
                    if (view.ai != AiState.OFF) stringResource(R.string.group_ai_on, view.seat.ai) else null,
                    if (view.seat.state == "waits") stringResource(R.string.group_waiting) else null,
                )
                SettingsItem(
                    headlineContent = { Text(view.seat.title) },
                    supportingContent = { Text((state + stringResource(R.string.group_you_are, view.seat.name)).joinToString(" \u00b7 ")) },
                    leadingContent = { Icon(Icons.Rounded.Groups, null, tint = MaterialTheme.colorScheme.primary) },
                    modifier = Modifier.clickable { onOpen(seat.id) },
                )
            } })
            SettingsGroup(title = stringResource(R.string.group_new), items = listOf(
                {
                    SettingsItem(
                        headlineContent = { Text(stringResource(R.string.group_join)) },
                        supportingContent = { Text(stringResource(R.string.group_join_desc)) },
                        leadingContent = { Icon(Icons.Rounded.Link, null, tint = MaterialTheme.colorScheme.primary) },
                        modifier = Modifier.clickable(onClick = onJoin),
                    )
                },
                {
                    SettingsItem(
                        headlineContent = { Text(stringResource(R.string.group_create)) },
                        supportingContent = { Text(stringResource(R.string.group_create_desc)) },
                        leadingContent = { Icon(Icons.Rounded.Add, null, tint = MaterialTheme.colorScheme.primary) },
                        modifier = Modifier.clickable(onClick = onCreate),
                    )
                },
            ))
            Hint(stringResource(R.string.group_intro))
        }
    }
}

/** What both pages ask: who one is here, and what the AI may use at all. */
private class Entry(val name: String, val ai: String, val settings: GroupSettings)

@Composable
private fun ColumnScope.EntryFields(button: String, ready: Boolean, onSend: suspend (Entry) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    var ai by rememberSaveable { mutableStateOf(AgentName.current.orEmpty()) }
    var about by rememberSaveable { mutableStateOf("") }
    var web by rememberSaveable { mutableStateOf(false) }
    var custom by rememberSaveable { mutableStateOf(false) }
    val kinds = remember { mutableStateOf(GroupSettings()) }
    var sending by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val unreachable = stringResource(R.string.group_failed_connection)
    val unexpected = stringResource(R.string.group_failed_other)
    Field(name, { name = it }, stringResource(R.string.group_your_name))
    Field(ai, { ai = it }, stringResource(R.string.group_ai_name), stringResource(R.string.group_ai_name_desc))
    if (ai.isNotBlank()) {
        SettingsGroup(title = stringResource(R.string.group_may_use), items = buildList {
            add { Choice(R.string.group_preset_talk, R.string.group_preset_talk_desc, !web && !custom) { web = false; custom = false } }
            add { Choice(R.string.group_preset_help, R.string.group_preset_help_desc, web && !custom) { web = true; custom = false } }
            add { Choice(R.string.group_preset_custom, R.string.group_preset_custom_desc, custom) { custom = true } }
            if (custom) addAll(kindSwitches(kinds.value) { kinds.value = it })
        })
        Hint(stringResource(R.string.group_always_asked))
        Field(about, { about = it.take(2_000) }, stringResource(R.string.group_about), stringResource(R.string.group_about_desc), lines = 4)
    }
    problem?.let { Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp)) }
    Button(
        enabled = ready && name.isNotBlank() && !sending,
        onClick = {
            sending = true
            problem = null
            scope.launch {
                try {
                    onSend(Entry(name, ai, (if (custom) kinds.value else GroupSettings(web = web)).copy(about = about.trim())))
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (refused: GroupException) {
                    problem = refused.message
                } catch (_: IOException) {
                    problem = unreachable
                } catch (_: Exception) {
                    problem = unexpected
                } finally {
                    sending = false
                }
            }
        },
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
    ) { if (sending) CircularProgressIndicator(Modifier.padding(2.dp), strokeWidth = 2.dp) else Text(button) }
}

@Composable
private fun GroupJoinPage(groups: GroupChats, given: String, onDone: (String) -> Unit, onBack: () -> Unit) {
    var link by rememberSaveable(given) { mutableStateOf(given) }
    val invite = remember(link) { GroupInvite.read(link) }
    CollapsingSettingsScaffold(title = stringResource(R.string.group_join), onBack = onBack) {
        SettingsGroupColumn(spacing = 16.dp) {
            Field(link, { link = it.take(8_000) }, stringResource(R.string.group_link), lines = 3)
            if (link.isNotBlank()) Hint(
                if (invite == null) stringResource(R.string.group_link_wrong)
                else stringResource(R.string.group_link_right, invite.t.filterNot(Char::isISOControl).take(80), invite.a.joinToString(", ")),
            )
            EntryFields(stringResource(R.string.group_join_now), invite != null) { entry -> onDone(groups.join(invite!!, entry.name, entry.ai, entry.settings)) }
        }
    }
}

@Composable
private fun GroupCreatePage(groups: GroupChats, onDone: (String) -> Unit, onBack: () -> Unit) {
    var title by rememberSaveable { mutableStateOf("") }
    var internet by rememberSaveable { mutableStateOf(false) }
    var asking by rememberSaveable { mutableStateOf(false) }
    CollapsingSettingsScaffold(title = stringResource(R.string.group_create), onBack = onBack) {
        SettingsGroupColumn(spacing = 16.dp) {
            Hint(stringResource(R.string.group_host_intro))
            Field(title, { title = it.take(80) }, stringResource(R.string.group_name))
            SettingsGroup(title = stringResource(R.string.group_reach), items = listOf {
                SwitchItem(R.string.group_internet, R.string.group_internet_desc, internet) { if (it) asking = true else internet = false }
            })
            EntryFields(stringResource(R.string.group_create), title.isNotBlank()) { entry ->
                onDone(groups.create(title, entry.name, entry.ai, internet, entry.settings))
            }
        }
    }
    if (asking) InternetWarning(onYes = { internet = true; asking = false }, onNo = { asking = false })
}

// Small parts that all pages share

@Composable
internal fun Hint(text: String) = Text(
    text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 16.dp),
)

@Composable
internal fun Field(value: String, onChange: (String) -> Unit, label: String, hint: String? = null, lines: Int = 1) = OutlinedTextField(
    value = value, onValueChange = onChange, label = { Text(label) }, supportingText = hint?.let { { Text(it) } },
    singleLine = lines == 1, minLines = lines, maxLines = maxOf(lines, 8), shape = RoundedCornerShape(24.dp),
    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
)

@Composable
internal fun SwitchItem(title: Int, desc: Int, on: Boolean, onChange: (Boolean) -> Unit) = SettingsItem(
    headlineContent = { Text(stringResource(title)) }, supportingContent = { Text(stringResource(desc)) },
    trailingContent = { Switch(checked = on, onCheckedChange = onChange) }, modifier = Modifier.clickable { onChange(!on) },
)

@Composable
internal fun Choice(title: Int, desc: Int?, chosen: Boolean, onChoose: () -> Unit) = SettingsItem(
    headlineContent = { Text(stringResource(title)) }, supportingContent = desc?.let { { Text(stringResource(it)) } },
    trailingContent = { androidx.compose.material3.RadioButton(selected = chosen, onClick = onChoose) }, modifier = Modifier.clickable(onClick = onChoose),
)

internal fun kindSwitches(settings: GroupSettings, onChange: (GroupSettings) -> Unit): List<@Composable () -> Unit> = listOf(
    { SwitchItem(R.string.group_kind_web, R.string.group_kind_web_desc, settings.web) { onChange(settings.copy(web = it)) } },
    { SwitchItem(R.string.group_kind_memory, R.string.group_kind_memory_desc, settings.memory) { onChange(settings.copy(memory = it)) } },
    { SwitchItem(R.string.group_kind_files, R.string.group_kind_files_desc, settings.files) { onChange(settings.copy(files = it)) } },
    { SwitchItem(R.string.group_kind_commands, R.string.group_kind_commands_desc, settings.commands) { onChange(settings.copy(commands = it)) } },
    { SwitchItem(R.string.group_kind_services, R.string.group_kind_services_desc, settings.services) { onChange(settings.copy(services = it)) } },
)
