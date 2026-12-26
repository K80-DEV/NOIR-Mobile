package com.newoether.agora.meeting

/** What is deleted by itself. Zero means no limit. */
internal data class Cleanup(val newest: Int = 0, val days: Int = 0, val texts: Boolean = false) {
    val on: Boolean get() = newest > 0 || days > 0

    companion object {
        val COUNTS = listOf(0, 3, 5, 10, 25, 50, 100)
        val DAYS = listOf(0, 1, 7, 14, 30, 90, 180, 365)
    }
}

/**
 * The meetings that [rule] is over for. If only the sound is deleted, one without a text stays, because nothing would be
 * left of it. What the user wants to keep stays in any case and does not count.
 */
internal fun overdue(meetings: List<Meeting>, rule: Cleanup, now: Long, hasSound: (Meeting) -> Boolean): List<Meeting> {
    if (!rule.on) return emptyList()
    val open = meetings.filter { !it.keep && it.state != MeetingState.RECORDING && it.state != MeetingState.WORKING }
        .filter { if (rule.texts) true else it.spoken.isNotEmpty() && hasSound(it) }.sortedByDescending { it.created }
    return open.filterIndexed { index, meeting ->
        rule.newest in 1..index || rule.days > 0 && now - meeting.created > rule.days * 86_400_000L
    }
}
