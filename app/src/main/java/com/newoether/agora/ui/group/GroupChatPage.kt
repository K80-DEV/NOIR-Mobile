package com.newoether.agora.ui.group

import android.Manifest
import android.os.Build
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.newoether.agora.R
import com.newoether.agora.viewmodel.FaceMarks
import com.newoether.agora.group.AiState
import com.newoether.agora.group.GroupAsk
import com.newoether.agora.group.GroupChats
import com.newoether.agora.group.GroupException
import com.newoether.agora.group.GroupMessage
import com.newoether.agora.group.GroupNotice
import com.newoether.agora.group.GroupSeat
import com.newoether.agora.group.GroupService
import com.newoether.agora.group.GroupStage
import com.newoether.agora.group.GroupText
import com.newoether.agora.group.GroupView
import com.newoether.agora.group.label
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun GroupChatPage(groups: GroupChats, seat: GroupSeat, keepScreenOn: (Boolean) -> Unit, onSettings: () -> Unit, onBack: () -> Unit) {
    val view by seat.view.collectAsState()
    val messages by seat.messages.collectAsState()
    LifecycleStartEffect(seat.id) {
        groups.show(seat.id)
        onStopOrDispose { groups.hide(seat.id) }
    }
    val lit = view.seat.settings.screenOn
    LifecycleStartEffect(lit) {
        keepScreenOn(lit)
        onStopOrDispose { keepScreenOn(false) }
    }
    val time by produceState(SystemClock.elapsedRealtime()) { while (true) { value = SystemClock.elapsedRealtime(); delay(1_000) } }
    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(view.seat.title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val people = view.people.filter { it.state == "in" }.joinToString(", ") { it.name + if (it.ai.isEmpty()) "" else " + ${it.ai}" }
                        Text(people.ifEmpty { stringResource(R.string.group_not_connected) }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                },
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(R.string.back)) } },
                actions = { IconButton(onClick = onSettings) { Icon(Icons.Rounded.Tune, stringResource(R.string.group_settings)) } },
            )
        },
    ) { inner ->
        Column(Modifier.fillMaxSize().padding(inner).imePadding()) {
            GroupMessages(messages, view.seat.member, Modifier.weight(1f))
            view.notice?.let { Notice(it, seat::dismiss) }
            if (view.seat.state == "waits") Hint(stringResource(R.string.group_waiting_long))
            view.people.filter { it.state == "waits" }.takeIf { groups.isHost(view.seat) }?.forEach { person ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.group_wants_in, person.name + if (person.ai.isEmpty()) "" else " + ${person.ai}"), Modifier.weight(1f))
                    TextButton(onClick = { runCatching { groups.home.remove(view.seat.group, person.id) } }) { Text(stringResource(R.string.group_refuse)) }
                    Button(onClick = { runCatching { groups.home.admit(view.seat.group, person.id) } }) { Text(stringResource(R.string.group_let_in)) }
                }
            }
            view.asks.firstOrNull()?.let { ask -> key(ask.id) { AskCard(view, ask, time, seat::answer) } }
            if (view.seat.ai.isNotEmpty()) AiBar(view, time, onTurn = { groups.turn(seat.id, it) }, onStop = seat::stopWork, onRevoke = seat::revoke)
            Composer(seat, enabled = view.seat.state == "in")
        }
    }
}

@Composable
private fun GroupMessages(messages: List<GroupMessage>, member: String, modifier: Modifier) {
    val state = rememberLazyListState()
    val turned = remember(messages) { messages.asReversed() }
    val atEnd by remember { derivedStateOf { state.firstVisibleItemIndex <= 1 } }
    LaunchedEffect(messages.lastOrNull()?.seq) { if (atEnd) state.scrollToItem(0) }
    LazyColumn(modifier.fillMaxWidth(), state = state, reverseLayout = true, contentPadding = PaddingValues(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom)) {
        items(turned, key = { it.seq }) { message ->
            val mine = message.member == member
            if (message.kind == "note") {
                Text(message.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp))
                return@items
            }
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp), contentAlignment = if (mine) Alignment.CenterEnd else Alignment.CenterStart) {
                Surface(
                    shape = RoundedCornerShape(20.dp), modifier = Modifier.widthIn(max = 520.dp).padding(start = if (mine) 40.dp else 0.dp, end = if (mine) 0.dp else 40.dp),
                    color = if (mine && message.kind == "person") MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                ) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        val who = if (message.kind == "ai") stringResource(R.string.group_ai_of, message.name, message.aiOf) else message.name
                        val at = remember(message.at) { DateFormat.getTimeInstance(DateFormat.SHORT).format(Date((message.at * 1000).toLong())) }
                        Text("$who \u00b7 $at", style = MaterialTheme.typography.labelMedium,
                            color = if (message.kind == "ai") MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary)
                        // Plain text on purpose: a stranger's formatting could hide where a link leads or load a picture.
                        SelectionContainer { Text(if (message.kind == "ai") FaceMarks.clean(message.text) else message.text, style = MaterialTheme.typography.bodyLarge) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Notice(notice: GroupNotice, onDismiss: () -> Unit) {
    val text = when (notice.kind) {
        GroupNotice.Kind.NO_CONNECTION -> stringResource(R.string.group_notice_connection)
        GroupNotice.Kind.UNEXPECTED -> stringResource(R.string.group_notice_unexpected)
        GroupNotice.Kind.JOINED -> stringResource(R.string.group_notice_joined)
        GroupNotice.Kind.LIMIT -> stringResource(R.string.group_notice_limit, notice.detail)
        GroupNotice.Kind.HOST -> notice.detail
        GroupNotice.Kind.AI_FAILED -> stringResource(R.string.group_notice_failed, notice.detail)
        GroupNotice.Kind.WENT_AWAY -> stringResource(R.string.group_notice_away)
    }
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = RoundedCornerShape(16.dp), onClick = onDismiss, modifier = Modifier.fillMaxWidth().padding(16.dp, 6.dp)) {
        Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(12.dp))
    }
}

/** What the AI is about to do. Only here and on its notification it can be allowed. */
@Composable
internal fun AskCard(view: GroupView, ask: GroupAsk, time: Long, onAnswer: (String, Boolean, Int?) -> Unit) {
    // The question can appear under a finger that was about to tap something else.
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { delay(800); ready = true }
    var longer by remember { mutableStateOf(false) }
    val window = LocalView.current
    // Another app that draws over this window must not be able to steer the tap.
    SideEffect { window.rootView.filterTouchesWhenObscured = true }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, border = BorderStroke(2.dp, MaterialTheme.colorScheme.tertiary), shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth().padding(16.dp, 6.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.group_ask_title, view.seat.ai, stringResource(ask.kind.label)), style = MaterialTheme.typography.titleMedium)
            Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceContainerHighest) {
                Text("${ask.tool}\n${ask.text}", style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily(Font(R.font.jetbrains_mono_regular))),
                    modifier = Modifier.fillMaxWidth().heightIn(max = 200.dp).verticalScroll(rememberScrollState()).padding(12.dp))
            }
            Text(stringResource(R.string.group_ask_left, GroupService.minutes(ask.until - time)), style = MaterialTheme.typography.bodySmall)
            if (longer) {
                DurationButtons(most = GroupSeat.UNTIL_MINUTES, enabled = ready) { onAnswer(ask.id, true, it) }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(enabled = ready, onClick = { onAnswer(ask.id, false, null) }) { Text(stringResource(R.string.group_refuse)) }
                    Button(enabled = ready, onClick = { onAnswer(ask.id, true, null) }) { Text(stringResource(R.string.group_allow_once)) }
                }
                if (ask.once) Text(stringResource(R.string.group_ask_address), style = MaterialTheme.typography.bodySmall)
                else TextButton(enabled = ready, onClick = { longer = true }) { Text(stringResource(R.string.group_allow_longer)) }
            }
        }
    }
}

@Composable
private fun AiBar(view: GroupView, time: Long, onTurn: (Boolean) -> Unit, onStop: () -> Unit, onRevoke: () -> Unit) {
    val asks = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onTurn(true) }
    Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = RoundedCornerShape(20.dp), modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
        Column(Modifier.padding(start = 16.dp, end = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(view.seat.ai, style = MaterialTheme.typography.titleSmall)
                    Text(
                        when {
                            view.ai == AiState.OFF -> stringResource(R.string.group_ai_off)
                            view.ai == AiState.WAITS -> stringResource(R.string.group_ai_waits)
                            view.stage == GroupStage.WAITS_FOR_USER -> stringResource(R.string.group_ai_asks)
                            view.stage == GroupStage.USES -> stringResource(R.string.group_ai_uses, view.tool)
                            view.stage == GroupStage.THINKS -> stringResource(R.string.group_ai_thinks)
                            else -> stringResource(R.string.group_ai_online)
                        },
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (view.stage != GroupStage.IDLE) TextButton(onClick = onStop) { Text(stringResource(R.string.group_stop)) }
                Switch(checked = view.ai != AiState.OFF, enabled = view.seat.state == "in", onCheckedChange = { on ->
                    // Without notifications the AI still works, but a question is seen only in the app.
                    if (on && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) asks.launch(Manifest.permission.POST_NOTIFICATIONS) else onTurn(on)
                })
            }
            if (view.grants.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically) {
                Text(view.grants.map { "${stringResource(it.kind.label)} ${GroupService.minutes(it.until - time)}" }.joinToString(", "),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error, modifier = Modifier.weight(1f))
                TextButton(onClick = onRevoke) { Text(stringResource(R.string.group_stop_allowing)) }
            }
        }
    }
}

@Composable
private fun Composer(seat: GroupSeat, enabled: Boolean) {
    var text by rememberSaveable(seat.id) { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val failed = stringResource(R.string.group_failed_connection)
    problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 24.dp)) }
    Row(Modifier.fillMaxWidth().padding(12.dp).navigationBarsPadding(), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = text, onValueChange = { text = it.take(GroupText.MOST) }, enabled = enabled, maxLines = 6, shape = RoundedCornerShape(24.dp),
            placeholder = { Text(stringResource(R.string.group_write)) }, modifier = Modifier.weight(1f),
        )
        IconButton(enabled = enabled && !sending && text.isNotBlank(), onClick = {
            val sent = text
            sending = true
            problem = null
            scope.launch {
                try {
                    seat.say(sent)
                    if (text == sent) text = ""
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (refused: GroupException) {
                    problem = refused.message
                } catch (_: IOException) {
                    problem = failed
                } catch (_: Exception) {
                    problem = failed
                } finally {
                    sending = false
                }
            }
        }) { Icon(Icons.AutoMirrored.Rounded.Send, stringResource(R.string.send), tint = MaterialTheme.colorScheme.primary) }
    }
}

/** The host may reach everybody only if the user knows what that means. */
@Composable
internal fun InternetWarning(onYes: () -> Unit, onNo: () -> Unit) = AlertDialog(
    onDismissRequest = onNo, title = { Text(stringResource(R.string.group_internet)) }, text = { Text(stringResource(R.string.group_internet_warning)) },
    confirmButton = { TextButton(onClick = onYes) { Text(stringResource(R.string.group_internet_yes)) } },
    dismissButton = { TextButton(onClick = onNo) { Text(stringResource(R.string.cancel)) } },
)
