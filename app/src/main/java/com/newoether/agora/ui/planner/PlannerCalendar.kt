package com.newoether.agora.ui.planner

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.helper.shown
import com.newoether.agora.planner.FORM
import com.newoether.agora.planner.PhoneEvents
import com.newoether.agora.planner.PlanEvent
import com.newoether.agora.planner.Planner
import com.newoether.agora.planner.PlannerState
import com.newoether.agora.planner.between
import com.newoether.agora.planner.valid
import com.newoether.agora.ui.settings.ProfileHint
import com.newoether.agora.ui.settings.SettingsGroup
import com.newoether.agora.ui.settings.SettingsGroupColumn
import com.newoether.agora.ui.settings.SettingsItem
import com.newoether.agora.ui.settings.pick
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.format.TextStyle
import java.time.temporal.WeekFields

/** A month, and below it what there is on the chosen day. */
@Composable
internal fun CalendarPart(planner: Planner, state: PlannerState) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var picked by rememberSaveable { mutableStateOf(LocalDate.now().toString()) }
    val day = LocalDate.parse(picked)
    val month = YearMonth.from(day)
    // The one that is changed, and the day of it that was pressed.
    var edit by remember { mutableStateOf<Pair<PlanEvent, LocalDate>?>(null) }
    val locale = LocalConfiguration.current.locales[0]
    val first = WeekFields.of(locale).firstDayOfWeek
    val lead = (month.atDay(1).dayOfWeek.value - first.value + 7) % 7
    val events by produceState(emptyList<PlanEvent>(), state, month) {
        value = withContext(Dispatchers.Default) {
            val from = month.atDay(1).atStartOfDay()
            val to = month.plusMonths(1).atDay(1).atStartOfDay()
            (state.events.between(from, to) + if (state.phone) PhoneEvents.between(context, from, to) else emptyList()).sortedWith(compareBy({ !it.wholeDay }, { it.start }))
        }
    }
    fun on(date: LocalDate) = events.filter { it.time.begin().isBefore(date.plusDays(1).atStartOfDay()) && (it.time.finish().isAfter(date.atStartOfDay()) || it.time.begin() == date.atStartOfDay()) }
    val marked = remember(events) { (1..month.lengthOfMonth()).filter { on(month.atDay(it)).isNotEmpty() }.toSet() }
    SettingsGroupColumn {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton({ picked = month.minusMonths(1).atDay(1).toString() }) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowLeft, stringResource(R.string.planner_before)) }
            Text(DateTimeFormatter.ofPattern("LLLL yyyy").format(month), Modifier.weight(1f).clickable { picked = LocalDate.now().toString() }, style = MaterialTheme.typography.titleMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            IconButton({ picked = month.plusMonths(1).atDay(1).toString() }) { Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, stringResource(R.string.planner_after)) }
        }
        Column {
            Row(Modifier.fillMaxWidth()) {
                for (step in 0L..6L) Text(first.plus(step).getDisplayName(TextStyle.NARROW_STANDALONE, locale), Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
            for (week in 0 until (lead + month.lengthOfMonth() + 6) / 7) Row(Modifier.fillMaxWidth()) {
                for (column in 0..6) Box(Modifier.weight(1f).height(46.dp), Alignment.Center) {
                    val number = week * 7 + column - lead + 1
                    if (number in 1..month.lengthOfMonth()) Day(month.atDay(number), number == day.dayOfMonth, number in marked) { picked = month.atDay(number).toString() }
                }
            }
        }
        val today = on(day)
        SettingsGroup(title = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).format(day), items = today.map<PlanEvent, @Composable () -> Unit> { event ->
            {
                val origin = stringResource(if (event.id == 0L) R.string.planner_from_phone else if (event.agent) R.string.planner_from_agent else R.string.planner_mine)
                SettingsItem(
                    headlineContent = { Text(event.title) },
                    supportingContent = { Text(listOf(event.time.shown() + if (event.rule.isEmpty()) "" else " \u21bb", event.place, origin.takeIf { event.id == 0L || event.agent }.orEmpty()).filter { it.isNotEmpty() }.joinToString("\n")) },
                    modifier = if (event.id == 0L) Modifier else Modifier.clickable { state.events.find { it.id == event.id }?.let { edit = it to event.time.begin().toLocalDate() } },
                )
            }
        } + {
            SettingsItem(
                headlineContent = { Text(stringResource(R.string.planner_event_new)) }, leadingContent = { Icon(Icons.Rounded.Add, null, tint = MaterialTheme.colorScheme.primary) },
                modifier = Modifier.clickable { edit = PlanEvent(0, "", day.atTime(LocalDateTime.now().plusHours(1).hour, 0).format(FORM), alert = 30) to day },
            )
        })
        if (state.events.isEmpty() && today.isEmpty()) ProfileHint(R.string.planner_empty)
    }
    edit?.let { (old, on) ->
        EventDialog(old, { edit = null }, { new -> edit = null; scope.change(planner) { it.put(new) } }, { all -> edit = null; scope.change(planner) { if (all) it.remove(old.id) else it.skip(old.id, on) } })
    }
}

@Composable
private fun Day(date: LocalDate, chosen: Boolean, marked: Boolean, onClick: () -> Unit) {
    val name = DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).format(date)
    val back = if (chosen) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface.copy(alpha = 0f)
    val front = if (chosen) MaterialTheme.colorScheme.onPrimary else if (date == LocalDate.now()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
    Column(Modifier.size(42.dp).clip(CircleShape).background(back).clickable(onClick = onClick).semantics { contentDescription = name; selected = chosen }, Arrangement.Center, Alignment.CenterHorizontally) {
        Text("${date.dayOfMonth}", color = front, style = MaterialTheme.typography.bodyMedium)
        Box(Modifier.padding(top = 2.dp).size(5.dp).clip(CircleShape).background(if (marked) front else back))
    }
}

/** [onRemove] with true: all of it. With false: only the day that was pressed. */
@Composable
private fun EventDialog(old: PlanEvent, onClose: () -> Unit, onSave: (PlanEvent) -> Unit, onRemove: (Boolean) -> Unit) {
    val context = LocalContext.current
    var new by remember(old.id) { mutableStateOf(old) }
    AlertDialog(
        onDismissRequest = onClose, title = { Text(stringResource(if (old.id == 0L) R.string.planner_event_new else R.string.planner_edit)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(new.title, { new = new.copy(title = it.take(300)) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.planner_name)) })
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.planner_whole), Modifier.weight(1f))
                    Switch(new.wholeDay, { whole -> new = new.copy(start = if (whole) new.start.take(10) else new.start + "T09:00", end = "") })
                }
                val begin = new.time.begin()
                TextButton({ pick(context, begin) { at -> new = new.on(if (new.wholeDay) at.toLocalDate().atStartOfDay() else at) } }) { Text(stringResource(R.string.planner_start) + ": " + new.copy(end = "").time.shown()) }
                val last = if (new.wholeDay) new.time.finish().minusDays(1) else new.time.finish()
                TextButton({ pick(context, last) { at -> new = new.copy(end = if (new.wholeDay) at.toLocalDate().toString() else at.format(FORM)) } }) {
                    Text(stringResource(R.string.planner_end) + ": " + new.copy(start = if (new.wholeDay) last.toLocalDate().toString() else last.format(FORM), end = "").time.shown())
                }
                val rules = listOf("" to R.string.planner_never, "FREQ=DAILY" to R.string.planner_daily, "FREQ=WEEKLY" to R.string.planner_weekly, "FREQ=MONTHLY" to R.string.planner_monthly, "FREQ=YEARLY" to R.string.planner_yearly)
                Pick(R.string.planner_repeat, rules.map { it.first to stringResource(it.second) } + if (rules.any { it.first == old.rule }) emptyList() else listOf(old.rule to stringResource(R.string.planner_own_rule)), new.rule) { new = new.copy(rule = it) }
                val alerts = listOf<Int?>(null, 0, 10, 30, 60, 1440)
                Pick(R.string.planner_alert, (alerts + listOf(old.alert).filter { it !in alerts }).map { "$it" to when (it) {
                    null -> stringResource(R.string.planner_alert_none)
                    0 -> stringResource(R.string.planner_alert_start)
                    1440 -> stringResource(R.string.planner_alert_day)
                    else -> stringResource(R.string.planner_alert_minutes, it)
                } }, "${new.alert}") { new = new.copy(alert = it.toIntOrNull()) }
                OutlinedTextField(new.place, { new = new.copy(place = it.take(300)) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.planner_place)) }, singleLine = true)
                OutlinedTextField(new.notes, { new = new.copy(notes = it.take(4000)) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.planner_notes)) }, maxLines = 5)
                if (old.id != 0L) {
                    if (old.rule.isNotEmpty()) TextButton({ onRemove(false) }) { Text(stringResource(R.string.planner_remove_day), color = MaterialTheme.colorScheme.error) }
                    TextButton({ onRemove(true) }) { Text(stringResource(if (old.rule.isEmpty()) R.string.reminders_remove else R.string.planner_remove_all), color = MaterialTheme.colorScheme.error) }
                }
            }
        },
        confirmButton = { TextButton({ onSave(new) }, enabled = new.valid()) { Text(stringResource(R.string.save)) } },
        dismissButton = { TextButton(onClose) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
private fun Pick(title: Int, options: List<Pair<String, String>>, chosen: String, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton({ open = true }) { Text(stringResource(title) + ": " + options.find { it.first == chosen }?.second.orEmpty()) }
        androidx.compose.material3.DropdownMenu(open, { open = false }) { for ((key, name) in options) DropdownMenuItem({ Text(name) }, { open = false; onPick(key) }) }
    }
}
