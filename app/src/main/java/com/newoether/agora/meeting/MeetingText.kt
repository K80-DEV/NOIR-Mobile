package com.newoether.agora.meeting

import java.util.Locale

/** A meeting as a file or as something for the AI to read. [numbered] is the word for someone without a name, such as "Speaker 2". */
internal class MeetingText(private val meeting: Meeting, private val numbered: (Int) -> String) {
    fun name(person: Int?): String? = person?.let { id -> meeting.people.find { it.id == id }?.name?.ifEmpty { null } ?: numbered(id) }

    fun markdown(date: String): String = buildString {
        append("# ").append(meeting.title.oneLine(Meeting.TITLE_LENGTH)).append("\n\n").append(date).append(" · ").append(clock(meeting.durationMs)).append('\n')
        val marks = ArrayDeque(meeting.marks.sorted())
        for (turn in meeting.spoken) {
            while (marks.isNotEmpty() && marks.first() <= turn.start) append("\n★ ").append(clock(marks.removeFirst())).append('\n')
            append("\n**")
            name(turn.person)?.let { append(it.replace("*", "")).append(' ') }
            append('[').append(clock(turn.start)).append("]** ").append(turn.text!!.trim()).append('\n')
        }
        marks.forEach { append("\n★ ").append(clock(it)).append('\n') }
    }

    fun plain(): String = meeting.spoken.joinToString("\n\n", postfix = "\n") { turn ->
        listOfNotNull(name(turn.person), "[${clock(turn.start)}]").joinToString(" ") + "\n" + turn.text!!.trim()
    }

    /** Subtitles. Long turns are split, because nobody can read them on a video otherwise. */
    fun subtitles(): String {
        var number = 0
        return meeting.spoken.joinToString("") { turn ->
            val parts = pieces(turn.text!!.trim())
            val total = parts.sumOf { it.length }.coerceAtLeast(1)
            var said = 0
            parts.joinToString("") { part ->
                val start = turn.start + (turn.end - turn.start) * said / total
                said += part.length
                val end = turn.start + (turn.end - turn.start) * said / total
                "${++number}\n${stamp(start)} --> ${stamp(end)}\n${name(turn.person)?.let { "$it: " }.orEmpty()}$part\n\n"
            }
        }
    }

    private fun pieces(text: String): List<String> {
        val out = mutableListOf<String>()
        var rest = text.replace(Regex("\\s+"), " ")
        while (rest.length > SUBTITLE) {
            val window = rest.take(SUBTITLE)
            val cut = window.lastIndexOfAny(charArrayOf('.', '?', '!', '。', '？', '！')).takeIf { it >= SUBTITLE / 3 }?.plus(1)
                ?: window.lastIndexOf(' ').takeIf { it > 0 } ?: SUBTITLE
            out += rest.take(cut).trim()
            rest = rest.drop(cut).trim()
        }
        if (rest.isNotEmpty()) out += rest
        return out
    }

    private fun stamp(ms: Long) = "%02d:%02d:%02d,%03d".format(Locale.ROOT, ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)

    private companion object {
        const val SUBTITLE = 84
    }
}
