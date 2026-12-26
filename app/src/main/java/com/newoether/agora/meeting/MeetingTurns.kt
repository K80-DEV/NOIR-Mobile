package com.newoether.agora.meeting

/** Something that was heard. [speaker] is only set by services that tell voices apart themselves. */
@kotlinx.serialization.Serializable
internal data class Heard(val start: Long, val end: Long, val text: String, val speaker: String? = null)

private const val PAUSE_MS = 1_500L
private const val SHORTEST_MS = 300L

/** Numbers the people from 1 and puts what they said in order. Where two talk at once, the later one gets what remains. */
internal fun turnsOf(groups: List<List<VoicePiece>>, longestMs: Long): List<Turn> {
    val all = groups.flatMapIndexed { index, pieces -> pieces.flatMap { it.spans }.map { Turn(it.start, it.end, index + 1) } }.sortedBy { it.start }
    val out = mutableListOf<Turn>()
    for (turn in all) {
        val last = out.lastOrNull()
        if (last != null && last.person == turn.person && turn.start - last.end <= PAUSE_MS && turn.end - last.start <= longestMs) {
            out[out.lastIndex] = last.copy(end = maxOf(last.end, turn.end))
            continue
        }
        val start = maxOf(turn.start, last?.end ?: 0)
        if (turn.end - start >= SHORTEST_MS) out += turn.copy(start = start)
    }
    return out.flatMap { split(it, longestMs) }
}

/** Someone who talks for minutes gets several turns, so that the time next to a text stays useful. */
private fun split(turn: Turn, longestMs: Long): List<Turn> {
    val length = turn.end - turn.start
    if (length <= longestMs) return listOf(turn)
    val parts = ((length + longestMs - 1) / longestMs).toInt()
    return (0 until parts).map { turn.copy(start = turn.start + length * it / parts, end = turn.start + length * (it + 1) / parts) }
}

/** Gives each text with a time to whoever spoke most during it. */
internal fun assign(heard: List<Heard>, voices: List<Turn>): List<Turn> = heard.filter { it.text.isNotBlank() }.map { part ->
    val person = voices.filter { it.end > part.start && it.start < part.end }.groupBy { it.person }
        .maxByOrNull { (_, turns) -> turns.sumOf { minOf(it.end, part.end) - maxOf(it.start, part.start) } }?.key
        // Times of a text and of a voice never fit perfectly.
        ?: voices.minByOrNull { minOf(kotlin.math.abs(it.start - part.end), kotlin.math.abs(part.start - it.end)) }?.person
    Turn(part.start, part.end, person, part.text.trim())
}

/** Joins sentences that one person said in a row, for reading. */
internal fun joinTurns(turns: List<Turn>, longestMs: Long = 60_000): List<Turn> {
    val out = mutableListOf<Turn>()
    for (turn in turns.sortedBy { it.start }) {
        val last = out.lastOrNull()
        if (last != null && last.person == turn.person && turn.start - last.end <= PAUSE_MS && turn.end - last.start <= longestMs) {
            out[out.lastIndex] = last.copy(end = maxOf(last.end, turn.end), text = com.newoether.agora.speech.joinSegments(listOf(last.text.orEmpty(), turn.text.orEmpty())))
        } else out += turn
    }
    return out
}
