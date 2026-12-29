package com.newoether.agora.ui.settings

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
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
import com.newoether.agora.helper.Change
import com.newoether.agora.helper.HelperActivity
import com.newoether.agora.helper.HelperService
import com.newoether.agora.helper.Incoming
import com.newoether.agora.helper.QuietScope
import com.newoether.agora.helper.QuietTime
import com.newoether.agora.helper.SourceKind
import com.newoether.agora.helper.Step
import com.newoether.agora.helper.shown
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.ZoneId
import java.time.ZoneOffset
import com.newoether.agora.helper.Card as Found

/** What waits for the user, newest first, and below it what was settled. A reply can only be sent from here. */
@Composable
internal fun HelperCards(service: HelperService, first: String?, action: String?, onBack: () -> Unit) {
    val state by service.helper.state.collectAsState()
    val open = state.cards.filter { it.open }.sortedWith(compareByDescending<Found> { it.id == first }.thenByDescending { it.found })
    val done = state.cards.filter { !it.open && (it.event == Step.DONE || it.reply == Step.DONE || it.id == first) }.sortedByDescending { it.found }.take(30)
    var quiet by rememberSaveable(first, action) { mutableStateOf(first.takeIf { action == HelperActivity.QUIET }) }
    CollapsingSettingsScaffold(title = stringResource(R.string.helper_list), onBack = onBack) {
        SettingsGroupColumn {
            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (open.isEmpty()) ProfileHint(R.string.helper_empty)
                for (card in open) key(card.id) { FoundCard(service, card, writes = card.id == first && action == HelperActivity.WRITE) { quiet = card.id } }
                if (done.isNotEmpty()) Text(stringResource(R.string.helper_settled), style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                for (card in done) key(card.id) { FoundCard(service, card, writes = false) { quiet = card.id } }
            }
        }
        Spacer(Modifier.height(24.dp))
    }
    quiet?.let { id -> QuietDialog(service, state.cards.find { it.id == id }?.source) { quiet = null } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FoundCard(service: HelperService, card: Found, writes: Boolean, onQuiet: () -> Unit) {
    val helper = service.helper
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var problem by remember { mutableStateOf<String?>(null) }
    fun add() = scope.launch { if (!helper.accept(card.id)) problem = context.getString(R.string.helper_no_calendar) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { given ->
        if (given.values.all { it }) add() else { openCalendar(context, card); problem = context.getString(R.string.helper_no_calendar) }
    }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val source = card.source
            Text(stringResource(R.string.helper_from, source.appName, source.sender), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("\u201c${source.text.take(600)}\u201d", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            val event = card.appointment
            if (event != null && (card.event == Step.WAITING || card.event == Step.DONE)) {
                Text(stringResource(when {
                    card.event == Step.WAITING && card.change == Change.CHANGE -> R.string.helper_change_ask
                    card.event == Step.WAITING && card.change == Change.CANCEL -> R.string.helper_cancel_ask
                    card.event == Step.WAITING -> R.string.helper_add_ask
                    card.change == Change.CHANGE -> R.string.helper_changed
                    card.change == Change.CANCEL -> R.string.helper_removed
                    else -> R.string.helper_added
                }, event.title), style = MaterialTheme.typography.titleMedium)
                card.before?.takeIf { card.change == Change.CHANGE }?.let { Text(stringResource(R.string.helper_before, it.shown()), style = MaterialTheme.typography.bodyMedium) }
                Text(event.shown() + if (event.place.isEmpty()) "" else "\n${event.place}")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (card.event == Step.WAITING) {
                        Button({ if (service.book.ready) add() else permission.launch(arrayOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)) }) { Text(stringResource(R.string.helper_yes)) }
                        OutlinedButton({ scope.launch { helper.decline(card.id) } }) { Text(stringResource(R.string.helper_no)) }
                    } else OutlinedButton({ scope.launch { helper.undo(card.id) } }) { Text(stringResource(R.string.helper_undo)) }
                }
            }
            if (card.reply == Step.WAITING) Reply(service, card, writes)
            if (card.reply == Step.DONE) Text(stringResource(R.string.helper_sent) + "\n" + card.draft, style = MaterialTheme.typography.bodySmall)
            problem?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            if (card.open) TextButton(onQuiet) { Text(stringResource(R.string.helper_quiet)) }
        }
    }
}

/** The exact text, who gets it and from where, and only then Send. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Reply(service: HelperService, card: Found, writes: Boolean) {
    val helper = service.helper
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var wish by rememberSaveable { mutableStateOf("") }
    var text by rememberSaveable { mutableStateOf(card.draft) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    fun work(what: suspend () -> Unit) {
        if (busy) return
        busy = true
        problem = null
        scope.launch {
            try {
                what()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                problem = failure.localizedMessage ?: failure.javaClass.simpleName
            } finally {
                busy = false
            }
        }
    }
    fun write() = work { text = helper.write(card.id, wish) }
    LaunchedEffect(writes) { if (writes && text.isEmpty()) write() }
    Text(stringResource(R.string.helper_answer, card.source.sender) + if (card.why.isEmpty()) "" else " ${card.why}", style = MaterialTheme.typography.titleMedium)
    OutlinedTextField(wish, { wish = it.take(1000) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.helper_wish)) }, maxLines = 4)
    if (text.isNotEmpty()) {
        val to = if (card.source.kind == SourceKind.MAIL && card.source.address.isNotEmpty()) "${card.source.sender} <${card.source.address}>" else card.source.chat
        OutlinedTextField(text, { text = it }, Modifier.fillMaxWidth().heightIn(max = 360.dp), label = { Text(stringResource(R.string.helper_to, to, card.source.appName)) })
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (busy) CircularProgressIndicator(Modifier.padding(8.dp).height(24.dp))
        if (text.isNotBlank()) Button({ work { helper.send(card.id, text)?.let { problem = it.removePrefix("Error: ") } } }, enabled = !busy) { Text(stringResource(R.string.assistant_send)) }
        OutlinedButton(::write, enabled = !busy) { Text(stringResource(if (text.isEmpty()) R.string.helper_write else R.string.helper_again)) }
        TextButton({ scope.launch { helper.noReply(card.id) } }, enabled = !busy) { Text(stringResource(R.string.helper_no_reply)) }
    }
    problem?.let {
        Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        // The app itself still takes it.
        val app = remember(card.source.app) { context.packageManager.getLaunchIntentForPackage(card.source.app) }
        if (app != null && text.isNotBlank()) TextButton({
            context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", text))
            runCatching { context.startActivity(app) }
        }) { Text(stringResource(R.string.helper_copy, card.source.appName)) }
    }
}

/** Without access to the calendar, the calendar app shows it filled in, and the user saves it there. */
private fun openCalendar(context: Context, card: Found) {
    val event = card.appointment?.takeIf { card.change != Change.CANCEL } ?: return
    val zone = if (event.wholeDay) ZoneOffset.UTC else ZoneId.systemDefault()
    runCatching {
        context.startActivity(Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).putExtra(CalendarContract.Events.TITLE, event.title)
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, event.begin().atZone(zone).toInstant().toEpochMilli())
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, event.finish().atZone(zone).toInstant().toEpochMilli())
            .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, event.wholeDay).putExtra(CalendarContract.Events.EVENT_LOCATION, event.place))
    }
}

internal val QUIET_TIMES = listOf(
    QuietTime.QUARTER to R.string.helper_quiet_15, QuietTime.HOUR to R.string.helper_quiet_60, QuietTime.FOUR to R.string.helper_quiet_4h,
    QuietTime.EIGHT to R.string.helper_quiet_8h, QuietTime.DAY to R.string.helper_quiet_day,
)

/** For how long, and for what. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QuietDialog(service: HelperService, source: Incoming?, dismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var time by rememberSaveable { mutableStateOf(QuietTime.HOUR) }
    var what by rememberSaveable { mutableStateOf(if (source == null) QuietScope.ALL else QuietScope.SUBJECT) }
    val kinds = mapOf(SourceKind.MESSAGES to R.string.helper_kind_messages, SourceKind.MAIL to R.string.helper_kind_mail, SourceKind.OTHER to R.string.helper_kind_other)
    val all = stringResource(R.string.helper_quiet_all)
    val choices = if (source == null) listOf(Triple(QuietScope.ALL, "", all)) else listOf(
        Triple(QuietScope.SUBJECT, source.subjectKey, if (source.subject.length > 1) source.subject else source.chat),
        Triple(QuietScope.APP, source.app, source.appName),
        Triple(QuietScope.KIND, source.kind.name, stringResource(kinds.getValue(source.kind))),
        Triple(QuietScope.ALL, "", all),
    )
    AlertDialog(
        onDismissRequest = dismiss, title = { Text(stringResource(R.string.helper_quiet)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { QUIET_TIMES.forEach { (each, label) -> FilterChip(time == each, { time = each }, { Text(stringResource(label)) }) } }
                Text(stringResource(R.string.helper_quiet_what), style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { choices.forEach { (scopeOf, _, label) -> FilterChip(what == scopeOf, { what = scopeOf }, { Text(label) }) } }
            }
        },
        confirmButton = {
            TextButton({
                val chosen = choices.first { it.first == what }
                scope.launch { service.helper.quiet(chosen.first, chosen.second, chosen.third, time.until(System.currentTimeMillis())); dismiss() }
            }) { Text(stringResource(R.string.helper_quiet_ok)) }
        },
        dismissButton = { TextButton(dismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
