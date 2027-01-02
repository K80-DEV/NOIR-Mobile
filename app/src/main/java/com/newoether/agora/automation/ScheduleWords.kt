package com.newoether.agora.automation

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * The schedule of a task in plain words, for the model. The server reads them in the same way (schedule_words.py), and both are
 * tested with schedule_words.json.
 */
object ScheduleWords {
    sealed interface Read {
        data class Cron(val fields: String) : Read
        data class Once(val at: LocalDateTime) : Read
        data class In(val minutes: Long) : Read
    }

    private const val HELP = "Write one of these, in local time: \"2027-01-05 09:00\", \"tomorrow 09:00\" or \"in 30 minutes\" for once; \"every 15 minutes\"," +
        " \"every 2 hours\", \"daily 09:00\", \"weekdays 09:00\", \"mon,thu 18:30\", \"monthly 1 09:00\" or \"yearly 12-24 09:00\" for again and again;" +
        " or five cron fields."
    private val week = listOf("sunday", "monday", "tuesday", "wednesday", "thursday", "friday", "saturday")
    private val minutesIn = mapOf("minute" to 1L, "hour" to 60L, "day" to 1_440L, "week" to 10_080L)
    private val fillers = setOf("every", "each", "at", "on", "and", "the", "of", "once", "weekly")
    private val later = Regex("in (\\d{1,5}|an?) (minute|hour|day|week)s?")
    private val steps = Regex("every (?:(\\d{1,3}) )?(minute|hour)s?|hourly")
    private val dateAndTime = Regex("(\\d{4}-\\d\\d-\\d\\d)t(?=\\d)")
    private val clock = Regex("\\b(\\d{1,2}):(\\d\\d)(?::00)?(?:\\s*([ap]m))?\\b|\\b(\\d{1,2})\\s*([ap]m)\\b")
    private val spaces = Regex("\\s+")

    /** Throws [IllegalArgumentException] with an explanation for the model. */
    fun read(words: String, now: LocalDateTime): Read {
        val text = words.trim().lowercase().replace(spaces, " ")
        if (CronExpression.isValid(text)) return Read.Cron(text)
        fun unclear(): Nothing = throw IllegalArgumentException("The schedule \"${text.take(80)}\" is not clear. $HELP")
        later.matchEntire(text)?.destructured?.let { (count, unit) ->
            val minutes = (if (count[0] == 'a') 1L else count.toLong()) * minutesIn.getValue(unit)
            return if (minutes in 1..527_040) Read.In(minutes) else unclear()
        }
        steps.matchEntire(text)?.let { return Read.Cron(repeated(it)) }
        val spaced = text.replace(dateAndTime, "$1 ")
        val found = clock.findAll(spaced).singleOrNull() ?: unclear()
        val (fullHour, minuteText, half, shortHour, shortHalf) = found.destructured
        val hour = fullHour.ifEmpty { shortHour }.toInt()
        val minute = minuteText.ifEmpty { "0" }.toInt()
        val afternoon = half.ifEmpty { shortHalf }
        if (hour > 23 || minute > 59 || afternoon.isNotEmpty() && hour !in 1..12) unclear()
        val time = LocalTime.of(if (afternoon.isEmpty()) hour else hour % 12 + if (afternoon == "pm") 12 else 0, minute)
        val rest = (spaced.take(found.range.first) + " " + spaced.drop(found.range.last + 1)).split(' ', ',').filter { it.isNotEmpty() && it !in fillers }
        val at = "${time.minute} ${time.hour}"
        when (rest.singleOrNull()) {
            "today" -> return Read.Once(now.toLocalDate().atTime(time))
            "tomorrow" -> return Read.Once(now.toLocalDate().plusDays(1).atTime(time))
            "daily", "day" -> return Read.Cron("$at * * *")
            "weekdays", "weekday", "workdays" -> return Read.Cron("$at * * 1-5")
            "weekends", "weekend" -> return Read.Cron("$at * * 0,6")
        }
        rest.singleOrNull()?.takeIf { Regex("\\d{4}-\\d\\d-\\d\\d").matches(it) }?.let { return Read.Once((date(it) ?: unclear()).atTime(time)) }
        if (rest.size == 2 && rest.any { it in setOf("monthly", "month", "yearly", "year") }) {
            val yearly = rest.any { it.startsWith("year") }
            val day = rest.single { !it.startsWith(if (yearly) "year" else "month") }
            if (yearly) {
                // A leap year, for February 29.
                val date = day.takeIf { Regex("\\d\\d-\\d\\d").matches(it) }?.let { date("2000-$it") } ?: unclear()
                return Read.Cron("$at ${date.dayOfMonth} ${date.monthValue} *")
            }
            val number = Regex("(\\d{1,2})(?:st|nd|rd|th)?").matchEntire(day)?.groupValues?.get(1)?.toInt()
            return if (number != null && number in 1..31) Read.Cron("$at $number * *") else unclear()
        }
        val days = rest.flatMap { word ->
            val ends = word.split('-').map { part -> week.indexOfFirst { part.length > 2 && "${it}s".startsWith(part) } }
            if (ends.size > 2 || -1 in ends) unclear()
            (0..(ends.last() - ends.first()).mod(7)).map { (ends.first() + it) % 7 }
        }.toSortedSet()
        return if (days.isEmpty()) unclear() else Read.Cron("$at * * ${days.joinToString(",")}")
    }

    /** Cron fields in the words that [read] takes, or the fields themselves when there are none. */
    fun say(cron: String): String {
        val fields = cron.trim().split(spaces)
        if (fields.size != 5) return "only by hand"
        val (minute, hour, day, month, week) = fields
        if (day == "*" && month == "*" && week == "*" && (minute == "0" || hour == "*")) {
            Regex("\\*(?:/(\\d+))?").matchEntire(if (minute == "0") hour else minute)?.let { step ->
                val unit = if (minute == "0") "hour" else "minute"
                return step.groupValues[1].let { if (it.isEmpty()) "every $unit" else "every $it ${unit}s" }
            }
        }
        val at = "%02d:%02d".format(java.util.Locale.ROOT, hour.toIntOrNull() ?: return cron, minute.toIntOrNull() ?: return cron)
        val onDay = day.toIntOrNull()
        val inMonth = month.toIntOrNull()
        return when {
            day == "*" && month == "*" && week == "*" -> "daily $at"
            day == "*" && month == "*" && week == "1-5" -> "weekdays $at"
            day == "*" && month == "*" && Regex("[0-7](,[0-7])*").matches(week) ->
                week.split(',').joinToString(",") { this.week[it.toInt() % 7].take(3) } + " $at"
            onDay != null && week == "*" && month == "*" -> "monthly $onDay $at"
            onDay != null && week == "*" && inMonth != null -> "yearly %02d-%02d $at".format(java.util.Locale.ROOT, inMonth, onDay)
            else -> cron
        }
    }

    private fun repeated(found: MatchResult): String {
        val inMinutes = found.groupValues[2] == "minute"
        val count = found.groupValues[1].ifEmpty { "1" }.toInt()
        val hours = !inMinutes || count == 60
        val each = if (inMinutes && count == 60) 1 else count
        val whole = if (hours) 24 else 60
        require(each in 1 until whole && whole % each == 0) {
            val (unit, examples) = if (hours) "a day" to "1, 2, 3, 4, 6, 8 or 12 hours" else "an hour" to "5, 10, 15, 20 or 30 minutes"
            "A schedule can only repeat in steps that divide $unit evenly, such as $examples. For a day or more, use daily, weekly or monthly with a time."
        }
        val step = if (each == 1) "*" else "*/$each"
        return if (hours) "0 $step * * *" else "$step * * * *"
    }

    private fun date(text: String): LocalDate? = runCatching { LocalDate.parse(text) }.getOrNull()
}
