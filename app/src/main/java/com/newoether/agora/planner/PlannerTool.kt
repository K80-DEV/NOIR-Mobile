package com.newoether.agora.planner

import com.newoether.agora.helper.Appointment
import com.newoether.agora.helper.EventBook
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate

/** What the agent can do with the user's to-do list. */
internal suspend fun Planner.todoTool(input: JSONObject): String {
    fun line(it: Todo) = "${it.id}: ${if (it.done) "[x]" else "[ ]"} ${it.text}" + (if (it.due.isEmpty()) "" else ", due ${it.due}") + if (it.list.isEmpty()) "" else ", list ${it.list}"
    val words = input.optString("text").trim()
    val list = input.optString("list").trim()
    val due = input.optString("due").trim().let { if (it.isEmpty()) "" else moment(it) ?: return "Error: due has to be a day such as 2026-05-01, or with a time, 2026-05-01T14:30." }
    val all = load().todos
    fun chosen(): Todo? = all.find { it.id == input.optLong("id", 0) } ?: if (words.isEmpty() || input.has("id")) null else all.filter { it.done == (input.optString("action") == "open") && it.text.contains(words, true) }.singleOrNull()
    val answer = when (val action = input.optString("action").ifBlank { "list" }) {
        "list" -> all.filter { (!it.done || input.optBoolean("with_done")) && (list.isEmpty() || it.list.equals(list, true)) }.let { found -> if (found.isEmpty()) "Nothing is open." else found.take(200).joinToString("\n", transform = ::line) }
        "add" -> {
            val each = words.lines().map { it.trim().removePrefix("- ").trim() }.filter { it.isNotEmpty() }.take(50)
            if (each.isEmpty()) return "Error: text is missing."
            val known = all.map { it.list }.find { it.equals(list, true) } ?: list
            each.forEach { put(Todo(0, it, known, due, agent = true)) }
            "Added: ${each.joinToString("; ")}."
        }
        "done", "open", "remove", "change" -> {
            val it = chosen() ?: return "Error: not clear which one. Use list, and then its id."
            when (action) {
                "remove" -> drop { one -> one.id == it.id }
                "change" -> put(it.copy(text = if (input.has("id") && words.isNotEmpty()) words else it.text, due = due.ifEmpty { it.due }, list = list.ifEmpty { it.list }))
                else -> tick(it.id, action == "done")
            }
            if (action == "remove") "Removed: ${it.text}." else line(load().todos.first { one -> one.id == it.id })
        }
        else -> return "Error: action has to be list, add, change, done, open or remove."
    }
    plan()
    return answer
}

/** A new event in NOIR's own calendar. */
internal suspend fun Planner.addTool(input: JSONObject): String {
    val start = moment(input.optString("start")) ?: return "Error: times look like 2026-01-31T14:30."
    val end = input.optString("end").let { if (it.isBlank()) "" else moment(it) ?: return "Error: times look like 2026-01-31T14:30." }
    val event = PlanEvent(0, input.optString("title"), start, end.takeIf { it.length == start.length }.orEmpty(), input.optString("location"), input.optString("notes"), alert = 30, agent = true)
    if (!event.valid()) return "Error: the event has no title, or ends before it starts."
    val id = put(event)
    plan()
    return "\"${event.title}\" is saved in NOIR's own calendar, with a reminder 30 minutes before. Its id is $id."
}

/** Moves or removes one of NOIR's own events, or one day of it. Which of the two is never guessed. */
internal suspend fun Planner.changeTool(input: JSONObject): String {
    val event = load().events.find { it.id == input.optLong("id", 0) } ?: return "Error: only an event of NOIR's own calendar can be changed. agenda gives its id."
    val action = input.optString("action")
    if (action != "remove" && action != "change") return "Error: action has to be change or remove."
    val day = input.optString("day").trim()
    val one = if (event.rule.isEmpty() || day.equals("all", true)) null else {
        if (day.isEmpty()) return "Error: \"${event.title}\" repeats. day has to be the one day that is meant, such as 2026-01-31, or all for every day of it. Ask the user if that is not clear."
        val date = runCatching { LocalDate.parse(day) }.getOrNull() ?: return "Error: day looks like 2026-01-31, or is all."
        listOf(event).between(date.atStartOfDay(), date.plusDays(1).atStartOfDay()).find { it.start.startsWith(date.toString()) } ?: return "Error: \"${event.title}\" is not on $day. agenda shows its days."
    }
    val answer = if (action == "remove") {
        if (one != null) { skip(event.id, LocalDate.parse(day)); "\"${event.title}\" is left out on $day." }
        else { remove(event.id); "\"${event.title}\" is removed." }
    } else {
        val old = one ?: event
        val start = input.optString("start").let { if (it.isBlank()) old.start else moment(it) ?: return "Error: times look like 2026-01-31T14:30." }
        val end = input.optString("end").let { given -> if (given.isBlank()) null else moment(given) ?: return "Error: times look like 2026-01-31T14:30." }
        val moved = when {
            start == old.start -> old
            one == null && event.rule.isNotEmpty() -> event.series(start) ?: return "Error: this event repeats on fixed days, so only its time can be changed here. The user can set it up anew in the planner."
            start.length == old.start.length -> old.on(Appointment("", start).begin())
            else -> old.copy(start = start, end = "")
        }
        val until = end?.takeIf { it.length == moved.start.length }?.let { given ->
            // For all days, the end is given for one of them.
            if (one == null && event.rule.isNotEmpty() && !moved.wholeDay) moved.start.take(10) + given.drop(10) else given
        }
        val new = moved.copy(end = until ?: moved.end, title = input.optString("title").ifBlank { event.title }, place = input.optString("location").ifBlank { event.place })
        if (!new.valid()) return "Error: the event ends before it starts."
        if (one == null) put(new) else {
            // This day becomes an event of its own.
            put(new.copy(id = 0, rule = "", skip = emptySet(), uid = ""))
            skip(event.id, LocalDate.parse(day))
        }
        "Now: \"${new.title}\", ${new.start}${if (new.end.isEmpty()) "" else " to ${new.end}"}${if (one == null && event.rule.isNotEmpty()) ", and all other days of it" else ""}."
    }
    plan()
    return answer
}

/** All days of an event that repeats, moved so that one of them is at [start]. Null if the rule names days that would not fit any more. */
private fun PlanEvent.series(start: String): PlanEvent? {
    val given = Appointment("", start).begin()
    if (start.length != this.start.length) return null
    val first = time.begin()
    val rule = PlanRule.of(rule, first.toLocalDate(), wholeDay) ?: return null
    val dates = rule.starts(first, first, given.toLocalDate().plusDays(1).atStartOfDay(), Int.MAX_VALUE).map { it.toLocalDate() }
    if (given.toLocalDate() in dates) return on(first.toLocalDate().atTime(given.toLocalTime()))
    if ("BY" in this.rule || given.isBefore(first)) return null
    val days = java.time.temporal.ChronoUnit.DAYS.between(dates.lastOrNull() ?: return null, given.toLocalDate())
    return on(first.toLocalDate().plusDays(days).atTime(given.toLocalTime())).copy(skip = skip.mapTo(mutableSetOf()) { LocalDate.parse(it).plusDays(days).toString() })
}

/** Own events for the agent, or null if there are none. */
internal fun Planner.agenda(input: JSONObject, today: LocalDate): JSONArray? {
    val from = input.optString("from").let { if (it.isBlank()) today else runCatching { LocalDate.parse(it.take(10)) }.getOrNull() ?: return null }
    val found = load().events.between(from.atStartOfDay(), from.plusDays(input.optInt("days", 1).coerceIn(1, 60).toLong()).atStartOfDay()).take(60)
    return if (found.isEmpty()) null else JSONArray(found.map { event ->
        JSONObject().put("id", event.id).put("title", event.title.take(200)).put(if (event.wholeDay) "day" else "start", event.start).apply {
            if (event.end.isNotEmpty()) put("end", event.end)
            if (event.place.isNotEmpty()) put("location", event.place.take(200))
            if (event.rule.isNotEmpty()) put("repeats", event.rule)
        }
    })
}

/** Appointments from messages: into NOIR's calendar or the phone's. Own ones have a negative number, so that undo finds the right place even after the user changed their mind. */
internal class PlannerBook(private val planner: Planner, private val phone: EventBook, private val scope: CoroutineScope) : EventBook {
    private fun own() = planner.load().own
    override val ready get() = own() || phone.ready
    override fun find(event: Appointment): Long? = if (!own()) phone.find(event) else planner.load().events.find { it.start == event.start && it.title.equals(event.title.trim(), true) }?.let { -it.id }
    override fun add(event: Appointment, notes: String): Long? =
        if (!own()) phone.add(event, notes) else -planner.put(PlanEvent(0, event.title, event.start, event.end, event.place, notes, alert = 30, agent = true)).also { plan() }

    override fun change(id: Long, event: Appointment, notes: String?): Boolean {
        if (id >= 0) return phone.change(id, event, notes)
        val old = planner.load().events.find { it.id == -id } ?: return false
        planner.put(old.copy(title = event.title, start = event.start, end = event.end, place = event.place, notes = notes ?: old.notes))
        plan()
        return true
    }

    override fun remove(id: Long): Boolean = if (id >= 0) phone.remove(id) else planner.remove(-id).also { plan() }
    private fun plan() { scope.launch { planner.plan() } }
}
