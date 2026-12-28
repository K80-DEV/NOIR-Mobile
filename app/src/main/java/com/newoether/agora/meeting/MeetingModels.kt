package com.newoether.agora.meeting

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal enum class MeetingState { RECORDING, WAITING, WORKING, DONE, FAILED }

/** Someone who spoke. Without a [name] they are shown with a number. */
@Serializable
internal data class Person(
    val id: Int,
    val name: String = "",
    /** Set when NOIR recognized a voice that the user had it remember. */
    val voice: String? = null,
    /** They said the name themselves. */
    val heard: Boolean = false,
)

/**
 * The user said who somebody is. [same] means that [from] and [to] are one person, otherwise this passage was not [from].
 * [alike] says how much the two voices sound the same in this room and with this microphone, once it was calculated.
 */
@Serializable
internal data class Correction(val same: Boolean, val from: Int, val to: Int, val start: Long = 0, val end: Long = 0, val alike: Float? = null)

/** What one person said in one go. Without [text] it was found but not written down yet. */
@Serializable
internal data class Turn(val start: Long, val end: Long, val person: Int? = null, val text: String? = null)

/** Times are milliseconds from the start of the recording, except for [created]. */
@Serializable
internal data class Meeting(
    val id: String,
    val title: String,
    val created: Long,
    val durationMs: Long = 0,
    val state: MeetingState = MeetingState.WAITING,
    val problem: String? = null,
    val people: List<Person> = emptyList(),
    val turns: List<Turn> = emptyList(),
    /** Moments that the user marked while recording. */
    val marks: List<Long> = emptyList(),
    val corrections: List<Correction> = emptyList(),
    /** How many people there are, if the user said so. */
    val expected: Int? = null,
    /** What wrote it down, for example the name of a model. */
    val writtenBy: String? = null,
    /** Never deleted by itself. */
    val keep: Boolean = false,
    /** The sound is deleted once the text is there. */
    val textOnly: Boolean = false,
) {
    val spoken: List<Turn> get() = turns.filter { !it.text.isNullOrBlank() }

    fun renamed(person: Int, name: String, voice: String? = null) =
        copy(people = people.map { if (it.id == person) it.copy(name = name.oneLine(NAME_LENGTH), voice = voice ?: it.voice, heard = false) else it })

    /** Two that turned out to be the same person. */
    fun merged(from: Int, into: Int): Meeting = if (from == into) this else {
        val gone = people.find { it.id == from }
        copy(
            people = people.filterNot { it.id == from }.map { if (it.id == into && it.name.isEmpty()) it.copy(name = gone?.name.orEmpty(), voice = gone?.voice) else it },
            turns = turns.map { if (it.person == from) it.copy(person = into) else it },
        )
    }

    /** A number that nobody has or had, or what is known about a voice would go to the wrong person. */
    fun newPerson(): Int = (people.map { it.id } + turns.mapNotNull { it.person } + corrections.flatMap { listOf(it.from, it.to) }).maxOrNull()?.plus(1) ?: 1

    /** Null as [person] makes a new one. */
    fun reassigned(turn: Int, person: Int?): Meeting {
        val id = person ?: newPerson()
        val turns = turns.mapIndexed { index, it -> if (index == turn) it.copy(person = id) else it }
        val all = if (people.any { it.id == id }) people else people + Person(id)
        return copy(turns = turns, people = all.filter { one -> turns.any { it.person == one.id } })
    }

    companion object {
        const val NAME_LENGTH = 60
        const val TITLE_LENGTH = 120
    }
}

internal val meetingJson = Json { ignoreUnknownKeys = true; coerceInputValues = true }

internal fun String.oneLine(length: Int) = replace(Regex("\\s+"), " ").trim().take(length)

/** 1:02:03 or 2:03. */
internal fun clock(ms: Long): String {
    val seconds = ms / 1000
    val rest = "%02d:%02d".format(java.util.Locale.ROOT, seconds / 60 % 60, seconds % 60)
    return if (seconds >= 3600) "${seconds / 3600}:$rest" else rest.removePrefix("0")
}
