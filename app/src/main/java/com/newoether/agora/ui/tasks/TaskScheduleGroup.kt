package com.newoether.agora.ui.tasks

import android.text.format.DateFormat
import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CalendarMonth
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.newoether.agora.R
import com.newoether.agora.automation.CronExpression
import com.newoether.agora.automation.ScheduleType
import com.newoether.agora.automation.TaskSchedule
import com.newoether.agora.ui.components.AgoraDropdownMenu
import com.newoether.agora.ui.components.AgoraDropdownMenuItem
import com.newoether.agora.ui.settings.SettingsGroup
import com.newoether.agora.ui.settings.SettingsItem
import java.util.Calendar
import java.util.TimeZone

/**
 * The schedule editor mode is explicit UI state. In particular, CUSTOM must not be inferred from
 * whether the current text parses: a partially typed cron is expected to be invalid for a moment,
 * but that must not make the editor jump back to Daily.
 */
internal enum class ScheduleEditorMode {
    HOURLY,
    DAILY,
    WEEKLY,
    MONTHLY,
    YEARLY,
    ONCE,
    CUSTOM,
}

internal fun initialScheduleEditorMode(cronExpr: String, runAt: Long?): ScheduleEditorMode {
    val parsed = TaskSchedule.parse(cronExpr, runAt)
    return parsed?.type?.toEditorMode()
        ?: if (cronExpr.isNotBlank()) ScheduleEditorMode.CUSTOM else ScheduleEditorMode.DAILY
}

internal fun isScheduleDraftValid(mode: ScheduleEditorMode, cronExpr: String): Boolean =
    if (mode == ScheduleEditorMode.CUSTOM) {
        cronExpr.isNotBlank() && CronExpression.isValid(cronExpr)
    } else {
        cronExpr.isBlank() || CronExpression.isValid(cronExpr)
    }

private fun ScheduleType.toEditorMode(): ScheduleEditorMode = when (this) {
    ScheduleType.ONCE -> ScheduleEditorMode.ONCE
    ScheduleType.HOURLY -> ScheduleEditorMode.HOURLY
    ScheduleType.DAILY -> ScheduleEditorMode.DAILY
    ScheduleType.WEEKLY -> ScheduleEditorMode.WEEKLY
    ScheduleType.MONTHLY -> ScheduleEditorMode.MONTHLY
    ScheduleType.YEARLY -> ScheduleEditorMode.YEARLY
}

private fun ScheduleEditorMode.toScheduleType(): ScheduleType? = when (this) {
    ScheduleEditorMode.ONCE -> ScheduleType.ONCE
    ScheduleEditorMode.HOURLY -> ScheduleType.HOURLY
    ScheduleEditorMode.DAILY -> ScheduleType.DAILY
    ScheduleEditorMode.WEEKLY -> ScheduleType.WEEKLY
    ScheduleEditorMode.MONTHLY -> ScheduleType.MONTHLY
    ScheduleEditorMode.YEARLY -> ScheduleType.YEARLY
    ScheduleEditorMode.CUSTOM -> null
}

/**
 * Preserve a literal time when leaving a custom expression. The rest of a custom cron may be too
 * rich for the structured editor, but its `minute hour` prefix is still useful and lossless.
 */
private fun scheduleSeedFromCron(cronExpr: String): TaskSchedule {
    val fields = cronExpr.trim().split(Regex("\\s+"))
    val minute = fields.getOrNull(0)?.toIntOrNull()?.takeIf { it in 0..59 }
    val hour = fields.getOrNull(1)?.toIntOrNull()?.takeIf { it in 0..23 }
    val default = TaskSchedule.default()
    return default.copy(
        hour = hour ?: default.hour,
        minute = minute ?: default.minute,
    )
}

/** The time of day the way this phone shows it, 9:30 PM or 21:30. */
@Composable
private fun timeOfDay(hour: Int, minute: Int): String {
    val time = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, minute)
    }
    return DateFormat.getTimeFormat(LocalContext.current).format(time.time)
}

/** "In 3 hours, 21:30", "Yesterday, 09:00" or, a week away, a date. */
@Composable
internal fun nearTime(millis: Long, now: Long = System.currentTimeMillis()): String =
    DateUtils.getRelativeTimeSpanString(millis, now, DateUtils.MINUTE_IN_MILLIS).toString() + ", " +
        DateFormat.getTimeFormat(LocalContext.current).format(millis)

@Composable
internal fun nextRun(millis: Long, now: Long = System.currentTimeMillis()): String =
    stringResource(R.string.task_next_run, if (millis <= now) stringResource(R.string.task_any_moment) else nearTime(millis, now))

/** A schedule as one would say it, such as "Every Mon, Wed at 09:00". */
@Composable
internal fun scheduleInWords(cronExpr: String, runAt: Long?): String {
    val schedule = TaskSchedule.parse(cronExpr, runAt)
        ?: return cronExpr.ifBlank { stringResource(R.string.task_schedule_not_set) }
    val time = timeOfDay(schedule.hour, schedule.minute)
    return when (schedule.type) {
        ScheduleType.HOURLY -> everyHours(schedule.everyHours) +
            if (schedule.minute == 0) "" else ", " + stringResource(R.string.task_words_minute, schedule.minute)
        ScheduleType.DAILY -> stringResource(R.string.task_words_daily, time)
        ScheduleType.WEEKLY -> if (schedule.daysOfWeek.size == 7) stringResource(R.string.task_words_daily, time) else {
            stringResource(R.string.task_words_weekly, dayList(schedule.daysOfWeek, weekOrder(), weekdayNames()), time)
        }
        ScheduleType.MONTHLY -> stringResource(R.string.task_words_monthly, schedule.dayOfMonth, time)
        ScheduleType.YEARLY -> stringResource(R.string.task_words_yearly, schedule.formatOnDate(), time)
        ScheduleType.ONCE -> stringResource(R.string.task_words_once, schedule.formatOnDate(), time)
    }
}

/** "Mon, Wed", or "Mon–Fri" for days in a row. */
internal fun dayList(days: Set<Int>, order: List<Int>, names: List<String>): String {
    val sorted = order.filter { it in days }
    val together = sorted.size > 2 && order.indexOf(sorted.last()) - order.indexOf(sorted.first()) == sorted.size - 1
    return if (together) names[sorted.first()] + "–" + names[sorted.last()] else sorted.joinToString(", ") { names[it] }
}

@Composable
private fun everyHours(hours: Int): String =
    if (hours == 1) stringResource(R.string.task_words_hour) else stringResource(R.string.task_words_hours, hours)

@Composable
private fun repeatLabel(mode: ScheduleEditorMode): String = stringResource(
    when (mode) {
        ScheduleEditorMode.HOURLY -> R.string.task_repeat_hourly
        ScheduleEditorMode.DAILY -> R.string.task_repeat_daily
        ScheduleEditorMode.WEEKLY -> R.string.task_repeat_weekly
        ScheduleEditorMode.MONTHLY -> R.string.task_repeat_monthly
        ScheduleEditorMode.YEARLY -> R.string.task_repeat_yearly
        ScheduleEditorMode.ONCE -> R.string.task_repeat_once
        ScheduleEditorMode.CUSTOM -> R.string.task_schedule_custom
    },
)

/** Short weekday names in the user's locale, indexed 0=Sunday..6=Saturday to match cron. */
@Composable
internal fun weekdayNames(): List<String> {
    val locale = LocalConfiguration.current.locales[0]
    return remember(locale) {
        val cal = Calendar.getInstance()
        val fmt = java.text.SimpleDateFormat("EEE", locale)
        (0..6).map { dow ->
            cal.set(Calendar.DAY_OF_WEEK, Calendar.SUNDAY + dow)
            fmt.format(cal.time)
        }
    }
}

/** Cron's weekdays, from the first day of the week here. */
@Composable
private fun weekOrder(): List<Int> {
    val locale = LocalConfiguration.current.locales[0]
    return remember(locale) { (0..6).map { (Calendar.getInstance(locale).firstDayOfWeek - 1 + it) % 7 } }
}

/**
 * When the task runs: how often, on which day, at what time, and whether it is switched on. Off means
 * that it only runs by hand, so "manual only" is no choice of its own.
 *
 * Once stores a moment instead of a cron: a cron has no year, so "once on March 3rd" would come back
 * every year. A cron that the choices cannot express stays as it is until another one is picked.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ScheduleGroup(
    cronExpr: String,
    runAt: Long?,
    onScheduleChange: (cron: String, runAt: Long?) -> Unit,
    editorMode: ScheduleEditorMode,
    onEditorModeChange: (ScheduleEditorMode) -> Unit,
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    zone: TimeZone,
) {
    val context = LocalContext.current
    val parsed = remember(cronExpr, runAt) { TaskSchedule.parse(cronExpr, runAt) }
    val custom = editorMode == ScheduleEditorMode.CUSTOM
    val schedule = parsed ?: remember(cronExpr) { scheduleSeedFromCron(cronExpr) }
    var dialog by remember { mutableStateOf<ScheduleDialog?>(null) }
    var minuteMenu by remember { mutableStateOf(false) }

    fun apply(next: TaskSchedule) = onScheduleChange(next.toCron(), next.toRunAt())
    fun selectMode(next: ScheduleEditorMode) {
        onEditorModeChange(next)
        if (next == ScheduleEditorMode.CUSTOM) {
            // ONCE has no cron to keep. Start from the same time every day.
            onScheduleChange(cronExpr.ifBlank { schedule.copy(type = ScheduleType.DAILY, onceAtMillis = 0L).toCron() }, null)
        } else {
            apply(schedule.switchedTo(checkNotNull(next.toScheduleType())))
        }
    }

    val valid = isScheduleDraftValid(editorMode, cronExpr)
    val armable = cronExpr.isNotBlank() || (runAt != null && runAt > 0L)
    val oncePast = schedule.type == ScheduleType.ONCE && (runAt ?: 0L) in 1 until System.currentTimeMillis()

    SettingsGroup(title = stringResource(R.string.task_schedule), items = buildList {
        add {
            Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ScheduleEditorMode.entries.forEach { mode ->
                        FilterChip(editorMode == mode, { if (editorMode != mode) selectMode(mode) }, { Text(repeatLabel(mode)) })
                    }
                }
                val names = weekdayNames()
                val days = schedule.daysOfWeek
                // The last day cannot be taken away: a weekly task without a day would run every day.
                if (editorMode == ScheduleEditorMode.WEEKLY) Circles(weekOrder(), { it in days }, { names[it] }, Role.Checkbox) { day ->
                    val next = if (day in days) days - day else days + day
                    if (next.isNotEmpty()) apply(schedule.copy(daysOfWeek = next))
                }
                if (editorMode == ScheduleEditorMode.HOURLY) {
                    Text(everyHours(schedule.everyHours), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Circles(TaskSchedule.HOUR_STEPS, { it == schedule.everyHours }, { it.toString() }, Role.RadioButton) {
                        apply(schedule.copy(everyHours = it))
                    }
                }
            }
        }
        when (editorMode) {
            ScheduleEditorMode.MONTHLY -> add {
                ScheduleRow(R.string.task_day_of_month, stringResource(R.string.task_day_ordinal, schedule.dayOfMonth)) { dialog = ScheduleDialog.DAY }
            }
            ScheduleEditorMode.YEARLY -> add { ScheduleRow(R.string.task_on, schedule.formatOnDate()) { dialog = ScheduleDialog.MONTH_DAY } }
            ScheduleEditorMode.ONCE -> add { ScheduleRow(R.string.task_on, schedule.formatOnDate()) { dialog = ScheduleDialog.DATE } }
            else -> Unit
        }
        if (custom) add {
            val wrong = cronExpr.isBlank() || !CronExpression.isValid(cronExpr)
            TaskLabeledField(
                label = stringResource(R.string.task_schedule_custom),
                icon = Icons.Rounded.Code,
                value = cronExpr,
                onValueChange = { onScheduleChange(it, null) },
                placeholder = stringResource(R.string.task_cron_hint),
                singleLine = true,
                isError = wrong,
                supporting = if (wrong) stringResource(R.string.task_cron_invalid) else null,
                supportingIsError = true,
            )
        } else if (editorMode == ScheduleEditorMode.HOURLY) add {
            Box {
                ScheduleRow(R.string.task_minute, schedule.minute.toString(), clock = true) { minuteMenu = true }
                AgoraDropdownMenu(minuteMenu, { minuteMenu = false }, containerColor = MaterialTheme.colorScheme.surfaceContainer) {
                    ((0..55 step 5) + schedule.minute).distinct().sorted().forEach { minute ->
                        AgoraDropdownMenuItem(text = { Text(minute.toString()) }, onClick = {
                            minuteMenu = false
                            apply(schedule.copy(minute = minute))
                        })
                    }
                }
            }
        } else add {
            ScheduleRow(R.string.task_at, timeOfDay(schedule.hour, schedule.minute), clock = true) { dialog = ScheduleDialog.TIME }
        }
        add {
            val next = remember(cronExpr, runAt, enabled, zone.id) {
                when {
                    !enabled -> null
                    runAt != null && runAt > System.currentTimeMillis() -> runAt
                    cronExpr.isNotBlank() -> CronExpression.parse(cronExpr)?.next(System.currentTimeMillis(), zone)
                    else -> null
                }
            }
            val canSwitch = armable && valid && (!oncePast || enabled)
            SettingsItem(
                modifier = Modifier.clickable(enabled = canSwitch) { onEnabledChange(!enabled) },
                headlineContent = {
                    Text(stringResource(R.string.task_enabled),
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (armable) 1f else 0.5f))
                },
                supportingContent = {
                    Text(
                        when {
                            !armable -> stringResource(R.string.task_enabled_needs_schedule)
                            oncePast -> stringResource(R.string.task_once_past)
                            next != null -> scheduleInWords(cronExpr, runAt) + "\n" + nextRun(next)
                            else -> stringResource(R.string.task_enabled_desc)
                        },
                        color = if (oncePast) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                leadingContent = { Icon(Icons.Rounded.Timer, null, tint = MaterialTheme.colorScheme.primary) },
                trailingContent = { Switch(enabled && armable, onEnabledChange, enabled = canSwitch) },
            )
        }
    })

    val close = { dialog = null }
    val confirm = { next: TaskSchedule -> apply(next); dialog = null }
    when (dialog) {
        ScheduleDialog.DAY -> DayOfMonthDialog(schedule.dayOfMonth, { confirm(schedule.copy(dayOfMonth = it)) }, close)
        ScheduleDialog.MONTH_DAY -> TaskMonthDayPickerDialog(schedule = schedule, onConfirm = confirm, onDismiss = close)
        ScheduleDialog.DATE -> TaskDatePickerDialog(schedule = schedule, onConfirm = confirm, onDismiss = close)
        ScheduleDialog.TIME -> TaskTimePickerDialog(schedule = schedule, use24HourFormat = DateFormat.is24HourFormat(context),
            onConfirm = confirm, onDismiss = close)
        null -> Unit
    }
}

private enum class ScheduleDialog { DAY, MONTH_DAY, DATE, TIME }

@Composable
private fun ScheduleRow(title: Int, value: String, clock: Boolean = false, onClick: () -> Unit) = SettingsItem(
    modifier = Modifier.clickable(onClick = onClick),
    headlineContent = { Text(stringResource(title)) },
    supportingContent = { Text(value) },
    leadingContent = {
        Icon(if (clock) Icons.Rounded.Schedule else Icons.Rounded.CalendarMonth, null, tint = MaterialTheme.colorScheme.primary)
    },
)

@Composable
private fun Circles(values: List<Int>, on: (Int) -> Boolean, label: (Int) -> String, role: Role, onClick: (Int) -> Unit) =
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        values.forEach { value ->
            Surface(
                modifier = Modifier.weight(1f).toggleable(on(value), role = role) { onClick(value) },
                shape = CircleShape,
                color = if (on(value)) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surfaceVariant,
            ) {
                Box(Modifier.heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
                    Text(label(value), style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
            }
        }
    }
