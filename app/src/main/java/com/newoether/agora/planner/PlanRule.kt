package com.newoether.agora.planner

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

/** The part of the calendar standard's rules for repeating that people use. [of] gives null for anything else, so it is never guessed. */
internal class PlanRule private constructor(
    private val every: String, private val step: Int, private val count: Int, private val until: LocalDateTime?, private val days: List<Pair<Int, DayOfWeek>>, private val monthDays: List<Int>,
) {
    /** The starts from [from] until before [to], oldest first. */
    fun starts(start: LocalDateTime, from: LocalDateTime, to: LocalDateTime, most: Int = 400): List<LocalDateTime> {
        val found = mutableListOf<LocalDateTime>()
        var number = 0
        for (turn in 0 until MOST_TURNS) {
            val day = start.toLocalDate()
            val dates: List<LocalDate> = when (every) {
                "DAILY" -> listOf(day.plusDays(turn.toLong() * step)).filter { one -> days.isEmpty() || days.any { it.second == one.dayOfWeek } }
                "WEEKLY" -> {
                    val monday = day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)).plusWeeks(turn.toLong() * step)
                    days.map { it.second }.ifEmpty { listOf(day.dayOfWeek) }.map { monday.plusDays(it.value - 1L) }
                }
                "MONTHLY" -> month(YearMonth.from(day).plusMonths(turn.toLong() * step), day)
                else -> month(YearMonth.from(day).plusYears(turn.toLong() * step), day)
            }.distinct().sorted()
            for (date in dates) {
                if (date.isBefore(day)) continue
                val at = date.atTime(start.toLocalTime())
                if (until != null && at.isAfter(until)) return found
                if (count > 0 && number >= count) return found
                number++
                if (!at.isBefore(to) || found.size >= most) return found
                if (!at.isBefore(from)) found += at
            }
        }
        return found
    }

    private fun month(month: YearMonth, start: LocalDate): List<LocalDate> = when {
        days.isNotEmpty() -> days.flatMap { (which, day) ->
            val all = (1..month.lengthOfMonth()).map(month::atDay).filter { it.dayOfWeek == day }
            if (which == 0) all else listOfNotNull(all.getOrNull(if (which > 0) which - 1 else all.size + which))
        }
        else -> monthDays.ifEmpty { listOf(start.dayOfMonth) }.map { if (it < 0) month.lengthOfMonth() + 1 + it else it }.filter { it in 1..month.lengthOfMonth() }.map(month::atDay)
    }

    companion object {
        private const val MOST_TURNS = 40_000
        private val DAYS = mapOf("MO" to DayOfWeek.MONDAY, "TU" to DayOfWeek.TUESDAY, "WE" to DayOfWeek.WEDNESDAY, "TH" to DayOfWeek.THURSDAY, "FR" to DayOfWeek.FRIDAY, "SA" to DayOfWeek.SATURDAY, "SU" to DayOfWeek.SUNDAY)
        private val KNOWN = setOf("FREQ", "INTERVAL", "COUNT", "UNTIL", "BYDAY", "BYMONTHDAY", "BYMONTH", "WKST")

        /** The last moment. Google writes it in UTC, where the evening in America is the next day already. */
        private fun until(text: String, wholeDay: Boolean, zone: ZoneId): LocalDateTime {
            val day = LocalDate.parse(text.take(8), DateTimeFormatter.BASIC_ISO_DATE)
            if (wholeDay || text.length == 8) return day.atTime(LocalTime.MAX)
            val clock = LocalDateTime.parse(text.take(15), DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss"))
            return if (text.endsWith("Z")) clock.atOffset(ZoneOffset.UTC).atZoneSameInstant(zone).toLocalDateTime() else clock
        }

        fun of(rule: String, start: LocalDate, wholeDay: Boolean = false, zone: ZoneId = ZoneId.systemDefault()): PlanRule? = runCatching {
            val parts = rule.removePrefix("RRULE:").split(';').filter { it.isNotBlank() }.associate { it.substringBefore('=').uppercase() to it.substringAfter('=').uppercase() }
            val every = parts["FREQ"].orEmpty()
            require(every in setOf("DAILY", "WEEKLY", "MONTHLY", "YEARLY") && parts.keys.all { it in KNOWN })
            val days = parts["BYDAY"]?.split(',')?.map { it.dropLast(2).ifEmpty { "0" }.toInt() to DAYS.getValue(it.takeLast(2)) }.orEmpty()
            val monthDays = parts["BYMONTHDAY"]?.split(',')?.map { it.toInt() }.orEmpty()
            val step = parts["INTERVAL"]?.toInt() ?: 1
            require(step in 1..1000 && (parts["WKST"] == null || parts["WKST"] == "MO" || step == 1 || every != "WEEKLY"))
            require(parts["BYMONTH"]?.let { every == "YEARLY" && it.toInt() == start.monthValue } != false)
            require(days.isEmpty() || monthDays.isEmpty()) { "Both at once is for another calendar." }
            require(every in setOf("MONTHLY", "YEARLY") || monthDays.isEmpty() && days.all { it.first == 0 })
            // Counted from the whole year, unless a month is named.
            require(every != "YEARLY" || days.isEmpty() && monthDays.isEmpty() || parts["BYMONTH"] != null)
            PlanRule(every, step, parts["COUNT"]?.toInt() ?: 0, parts["UNTIL"]?.let { until(it, wholeDay, zone) }, days, monthDays)
        }.getOrNull()
    }
}

/** What there is from [from] until before [to], each repeating one on its own day. */
internal fun List<PlanEvent>.between(from: LocalDateTime, to: LocalDateTime): List<PlanEvent> = flatMap { event ->
    val time = event.time
    val length = java.time.Duration.between(time.begin(), time.finish())
    val rule = if (event.rule.isEmpty()) null else PlanRule.of(event.rule, time.begin().toLocalDate(), event.wholeDay)
    val starts = rule?.starts(time.begin(), from.minus(length), to)?.filter { it.toLocalDate().toString() !in event.skip } ?: listOf(time.begin())
    starts.filter { it.isBefore(to) && (it.plus(length).isAfter(from) || it == from) }.map(event::on)
}.sortedWith(compareBy({ it.start.take(10) }, { !it.wholeDay }, { it.start }))
