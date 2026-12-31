package com.newoether.agora.planner

import com.newoether.agora.helper.Appointment
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.LocalDateTime

/** Times are those on the clock of wherever the phone is, such as 2026-05-01T14:30. A whole day has no time, and its end is the last day. */
@Serializable
internal data class PlanEvent(
    val id: Long, val title: String, val start: String, val end: String = "", val place: String = "", val notes: String = "",
    /** How it comes again, as calendars write it, such as FREQ=WEEKLY;BYDAY=MO. */
    val rule: String = "",
    /** Days on which a repeating one is left out. */
    val skip: Set<String> = emptySet(),
    /** Minutes before the start, or null for no reminder. For a whole day they count from nine in the morning. */
    val alert: Int? = null,
    /** From the agent or from a message, and not by hand. */
    val agent: Boolean = false,
    /** The name in a calendar file, so that nothing is brought in twice. */
    val uid: String = "",
    /** It was too late for [alert] when this was written down, so the reminder comes at the start. */
    val late: Boolean = false,
) {
    val time get() = Appointment(title, start, end, place)
    val wholeDay get() = time.wholeDay

    /** The same event on another day. */
    fun on(day: LocalDateTime): PlanEvent {
        val old = time
        if (day == old.begin()) return this
        val until = if (end.isEmpty()) "" else day.plus(java.time.Duration.between(old.begin(), if (old.wholeDay) LocalDate.parse(end).atStartOfDay() else old.finish()))
            .let { if (old.wholeDay) it.toLocalDate().toString() else it.format(FORM) }
        return copy(start = if (old.wholeDay) day.toLocalDate().toString() else day.format(FORM), end = until)
    }

    fun alertAt(): LocalDateTime? = (if (late) 0 else alert)?.let { (if (wholeDay) time.begin().withHour(9) else time.begin()).minusMinutes(it.toLong()) }
}

/** Something the user wants to do. This is not the agent's own list for its work. */
@Serializable
internal data class Todo(
    val id: Long, val text: String,
    /** Such as shopping. Empty: no list. */
    val list: String = "",
    /** A day, or a day and a time. With a time, the user is reminded. */
    val due: String = "",
    val done: Boolean = false, val agent: Boolean = false, val uid: String = "",
) {
    fun dueAt(): LocalDateTime? = if (due.isEmpty()) null else if ('T' in due) LocalDateTime.parse(due) else LocalDate.parse(due).atTime(9, 0)
}

@Serializable
internal data class PlannerState(
    val events: List<PlanEvent> = emptyList(), val todos: List<Todo> = emptyList(),
    /** New events of the agent and from messages go in here, and not into the phone's calendar. */
    val own: Boolean = false,
    /** Shows the phone's calendars next to it. */
    val phone: Boolean = false,
)

internal val FORM: java.time.format.DateTimeFormatter = java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")

/** One way to write it, or null. */
internal fun moment(text: String): String? = text.trim().let { given ->
    runCatching { LocalDate.parse(given).toString() }.getOrNull() ?: runCatching { LocalDateTime.parse(given.replace(' ', 'T').take(16)).format(FORM) }.getOrNull()
}

internal fun PlanEvent.valid() = title.isNotBlank() && runCatching { time.begin(); alertAt(); !time.finish().isBefore(time.begin()) }.getOrDefault(false)
internal fun Todo.valid() = text.isNotBlank() && runCatching { dueAt(); true }.getOrDefault(false)
