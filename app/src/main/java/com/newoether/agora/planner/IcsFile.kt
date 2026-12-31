package com.newoether.agora.planner

import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** What a calendar file (.ics) holds. [odd]: how many repeat in a way that is not known here, so that only their first day is there. */
internal data class IcsFile(val events: List<PlanEvent>, val todos: List<Todo>, val odd: Int = 0)

internal object Ics {
    private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")
    private val DAY = DateTimeFormatter.BASIC_ISO_DATE
    private const val MOST = 10_000

    private class Line(val name: String, val options: Map<String, String>, val value: String)

    /** Null if it is no calendar file. Everything in it is text from somebody else. */
    fun read(text: String, zone: ZoneId = ZoneId.systemDefault()): IcsFile? {
        if ("BEGIN:VCALENDAR" !in text.take(2000)) return null
        val parts = mutableListOf<Pair<String, List<Line>>>()
        var kind = ""
        var inside = 0
        var lines = mutableListOf<Line>()
        for (raw in text.replace(Regex("\r?\n[ \t]"), "").lineSequence()) {
            val line = line(raw) ?: continue
            when {
                line.name == "BEGIN" && kind.isEmpty() -> if (line.value in setOf("VEVENT", "VTODO")) { kind = line.value; lines = mutableListOf() }
                line.name == "BEGIN" -> inside++
                line.name == "END" && inside > 0 -> inside--
                line.name == "END" -> { if (kind.isNotEmpty() && line.value == kind && parts.size < MOST) parts += kind to lines; if (line.value == kind) kind = "" }
                // Of what is inside an event, only when to remind.
                kind.isNotEmpty() && (inside == 0 || line.name == "TRIGGER") -> lines += line
            }
        }
        var odd = 0
        val changed = mutableListOf<Pair<String, String>>()
        val events = parts.filter { it.first == "VEVENT" }.mapNotNull { (_, fields) ->
            fun field(name: String) = fields.firstOrNull { it.name == name }
            val uid = field("UID")?.value.orEmpty().take(300)
            val special = field("RECURRENCE-ID")?.let { time(it, zone) }
            if (special != null) changed += uid to special.take(10)
            if (field("STATUS")?.value.equals("CANCELLED", true)) return@mapNotNull null
            val start = field("DTSTART")?.let { time(it, zone) } ?: return@mapNotNull null
            val end = field("DTEND")?.let { time(it, zone) }?.let { if ('T' in it) it else LocalDate.parse(it).minusDays(1).toString() }
                ?: field("DURATION")?.let { length(it.value) }?.let { if ('T' in start) LocalDateTime.parse(start).plus(it).format(FORM) else LocalDate.parse(start).plusDays(it.toDays() - 1).toString() }
            val rule = field("RRULE")?.value.orEmpty()
            val known = rule.isEmpty() || PlanRule.of(rule, LocalDate.parse(start.take(10)), 'T' !in start, zone) != null
            if (!known) odd++
            PlanEvent(
                0, plain(field("SUMMARY")).ifBlank { "\u2013" }.take(300), start, end?.takeIf { it.length == start.length && it > start }.orEmpty(), plain(field("LOCATION")).take(300), plain(field("DESCRIPTION")).take(4000),
                if (known) rule else "", fields.filter { it.name == "EXDATE" }.flatMap { line -> line.value.split(',').mapNotNull { time(Line("", line.options, it), zone)?.take(10) } }.toSet(),
                field("TRIGGER")?.let { length(it.value) }?.takeIf { it.isNegative || it.isZero }?.toMinutes()?.let { -it }?.takeIf { it in 0..40_320 }?.toInt(), uid = if (special == null) uid else "$uid#$special",
            ).takeIf(PlanEvent::valid)
        }.map { event -> event.copy(skip = event.skip + changed.filter { it.first == event.uid }.map { it.second }) }
        val todos = parts.filter { it.first == "VTODO" }.mapNotNull { (_, fields) ->
            fun field(name: String) = fields.firstOrNull { it.name == name }
            Todo(0, plain(field("SUMMARY")).take(500), due = field("DUE")?.let { time(it, zone) }.orEmpty(), done = field("COMPLETED") != null || field("STATUS")?.value.equals("COMPLETED", true), uid = field("UID")?.value.orEmpty().take(300), list = plain(field("CATEGORIES")).substringBefore(',').take(60)).takeIf(Todo::valid)
        }
        return IcsFile(events, todos, odd)
    }

    private fun line(raw: String): Line? {
        var quoted = false
        val colon = raw.indices.firstOrNull { if (raw[it] == '"') quoted = !quoted; raw[it] == ':' && !quoted } ?: return null
        val head = raw.take(colon).split(';')
        return Line(head[0].uppercase(), head.drop(1).associate { it.substringBefore('=').uppercase() to it.substringAfter('=').trim('"') }, raw.drop(colon + 1).trim())
    }

    private fun plain(line: Line?) = Regex("""\\([nN,;\\])""").replace(line?.value.orEmpty()) { if (it.groupValues[1].equals("n", true)) "\n" else it.groupValues[1] }.trim()

    private fun time(line: Line, zone: ZoneId): String? = runCatching {
        val value = line.value.trim()
        if (value.length == 8) return LocalDate.parse(value, DAY).toString()
        val clock = LocalDateTime.parse(value.take(15), STAMP)
        // A name of a time zone that is not known counts as the time here.
        val from = if (value.endsWith("Z")) ZoneOffset.UTC else line.options["TZID"]?.let { runCatching { ZoneId.of(it.trimStart('/')) }.getOrNull() }
        (if (from == null) clock else clock.atZone(from).withZoneSameInstant(zone).toLocalDateTime()).format(FORM)
    }.getOrNull()

    private fun length(text: String): Duration? = Regex("""([+-]?)P(?:(\d{1,4})W)?(?:(\d{1,5})D)?(?:T(?:(\d{1,5})H)?(?:(\d{1,6})M)?(?:(\d{1,7})S)?)?""").matchEntire(text.trim())?.let { match ->
        val (sign, weeks, days, hours, minutes, seconds) = match.destructured
        fun number(it: String) = it.toLongOrNull() ?: 0
        Duration.ofDays(number(weeks) * 7 + number(days)).plusHours(number(hours)).plusMinutes(number(minutes)).plusSeconds(number(seconds)).let { if (sign == "-") it.negated() else it }
    }

    fun write(events: List<PlanEvent>, todos: List<Todo>, zone: ZoneId = ZoneId.systemDefault(), now: java.time.Instant = java.time.Instant.now()): String {
        val out = StringBuilder()
        fun put(line: String) {
            // At most 75 bytes in a line, and never through the middle of a sign.
            var room = 75
            var i = 0
            while (i < line.length) {
                val sign = String(Character.toChars(line.codePointAt(i)))
                val size = sign.encodeToByteArray().size
                if (size > room) { out.append("\r\n "); room = 74 }
                out.append(sign); room -= size; i += sign.length
            }
            out.append("\r\n")
        }
        fun safe(text: String) = text.replace("\\", "\\\\").replace("\r", "").replace("\n", "\\n").replace(",", "\\,").replace(";", "\\;")
        val stamp = STAMP.format(LocalDateTime.ofInstant(now, ZoneOffset.UTC)) + "Z"
        fun utc(at: LocalDateTime) = STAMP.format(at.atZone(zone).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime()) + "Z"
        put("BEGIN:VCALENDAR"); put("VERSION:2.0"); put("PRODID:-//K80.DEV//NOIR//EN"); put("X-WR-TIMEZONE:${zone.id}")
        for (event in events) {
            val time = event.time
            put("BEGIN:VEVENT"); put("UID:${event.uid.replace(Regex("[\r\n]"), "").ifEmpty { "${event.id}@noir" }}"); put("DTSTAMP:$stamp")
            // One that comes again keeps its time of day in summer and winter.
            fun at(name: String, at: LocalDateTime) = put(if (time.wholeDay) "$name;VALUE=DATE:${DAY.format(at)}" else if (event.rule.isEmpty()) "$name:${utc(at)}" else "$name;TZID=${zone.id}:${STAMP.format(at)}")
            at("DTSTART", time.begin()); at("DTEND", time.finish())
            if (event.rule.isNotEmpty()) put("RRULE:${event.rule.replace(Regex("[\r\n]"), "")}")
            for (day in event.skip) runCatching { at("EXDATE", LocalDate.parse(day).atTime(time.begin().toLocalTime())) }
            put("SUMMARY:${safe(event.title)}")
            if (event.place.isNotEmpty()) put("LOCATION:${safe(event.place)}")
            if (event.notes.isNotEmpty()) put("DESCRIPTION:${safe(event.notes)}")
            event.alert?.let { put("BEGIN:VALARM"); put("ACTION:DISPLAY"); put("DESCRIPTION:${safe(event.title)}"); put("TRIGGER:-PT${it}M"); put("END:VALARM") }
            put("END:VEVENT")
        }
        for (todo in todos) {
            put("BEGIN:VTODO"); put("UID:${todo.uid.replace(Regex("[\r\n]"), "").ifEmpty { "${todo.id}@noir" }}"); put("DTSTAMP:$stamp"); put("SUMMARY:${safe(todo.text)}")
            if (todo.due.isNotEmpty()) put(if ('T' in todo.due) "DUE:${utc(todo.dueAt()!!)}" else "DUE;VALUE=DATE:${DAY.format(LocalDate.parse(todo.due))}")
            if (todo.list.isNotEmpty()) put("CATEGORIES:${safe(todo.list)}")
            put("STATUS:${if (todo.done) "COMPLETED" else "NEEDS-ACTION"}"); put("END:VTODO")
        }
        put("END:VCALENDAR")
        return out.toString()
    }
}
