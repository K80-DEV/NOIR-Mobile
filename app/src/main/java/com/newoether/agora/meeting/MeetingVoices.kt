package com.newoether.agora.meeting

import kotlin.math.sqrt
import kotlinx.serialization.Serializable

/** When somebody spoke, in milliseconds. */
@Serializable
internal data class Span(val start: Long, val end: Long) {
    val length: Long get() = end - start
}

/**
 * One voice within one part of a recording. [print] describes how it sounds, if that could be calculated.
 * The same person has one of these in every part where they speak, and [groupVoices] finds out which belong together.
 */
@Serializable
internal class VoicePiece(val spans: List<Span>, val print: FloatArray? = null) {
    val length: Long get() = spans.sumOf { it.length }
}

internal fun likeness(a: FloatArray, b: FloatArray): Float {
    if (a.size != b.size) return 0f
    var dot = 0.0
    var one = 0.0
    var two = 0.0
    for (i in a.indices) { dot += a[i] * b[i]; one += a[i] * a[i]; two += b[i] * b[i] }
    return if (one <= 0 || two <= 0) 0f else (dot / sqrt(one * two)).toFloat()
}

/** The average voice. Longer pieces count more, up to a point. */
internal fun averagePrint(pieces: List<VoicePiece>): FloatArray? {
    val usable = pieces.filter { it.print != null }
    val size = usable.firstOrNull()?.print?.size ?: return null
    val sum = FloatArray(size)
    for (piece in usable) {
        val print = piece.print!!
        if (print.size != size) continue
        val length = sqrt(print.sumOf { (it * it).toDouble() }).toFloat().takeIf { it > 0 } ?: continue
        val weight = piece.length.coerceAtMost(LONG_ENOUGH) / length
        for (i in sum.indices) sum[i] += print[i] * weight
    }
    return sum
}

/**
 * Puts the pieces of each person together, the most talkative person first. The most alike groups join first until none
 * are alike enough, or until [expected] people are left. A short "yes" says little about a voice, so such pieces do not
 * decide anything and are only added at the end.
 */
internal fun groupVoices(pieces: List<VoicePiece>, expected: Int? = null, sameFrom: Float = SAME_VOICE): List<List<VoicePiece>> {
    val (heard, unheard) = pieces.partition { it.print != null }
    val clear = heard.filter { it.length >= CLEAR_MS }.ifEmpty { heard }
    val groups = clear.map { mutableListOf(it) }.toMutableList()
    val prints = groups.map { averagePrint(it)!! }.toMutableList()
    while (groups.size > 1 && (expected == null || groups.size > expected)) {
        var best = -1f
        var pair = 0 to 0
        for (i in groups.indices) for (j in i + 1 until groups.size) {
            val alike = likeness(prints[i], prints[j])
            if (alike > best) { best = alike; pair = i to j }
        }
        if (expected == null && best < sameFrom) break
        val (i, j) = pair
        groups[i] += groups.removeAt(j)
        prints.removeAt(j)
        prints[i] = averagePrint(groups[i])!!
    }
    for (piece in heard) {
        if (piece in clear) continue
        val near = prints.indices.maxByOrNull { likeness(prints[it], piece.print!!) }
        val alike = near?.let { likeness(prints[it], piece.print!!) } ?: 0f
        if (near != null && (alike >= minOf(PROBABLY_SAME, sameFrom) || piece.length < TOO_SHORT_MS || expected != null)) groups[near] += piece
        else { groups += mutableListOf(piece); prints += piece.print!! }
    }
    // Without a sound to compare, every piece stays a person of its own.
    return (groups + unheard.map { listOf(it) }).sortedByDescending { group -> group.sumOf { it.length } }
}

/**
 * How alike two voices have to be in this recording. Rooms and microphones differ, so what the user corrected counts more
 * than the usual value: two that are the same person make NOIR more generous, and a mix-up makes it stricter.
 */
internal fun sameFrom(usual: Float, corrections: List<Correction>): Float {
    val same = corrections.filter { it.same }.mapNotNull { it.alike }.minOrNull()
    val different = corrections.filter { !it.same }.mapNotNull { it.alike }.maxOrNull()
    val value = when {
        // Both cannot be right for one value, so it is in the middle.
        same != null && different != null && same <= different -> (same + different) / 2
        else -> usual.let { if (same != null) minOf(it, same - MARGIN) else it }.let { if (different != null) maxOf(it, different + MARGIN) else it }
    }
    return value.coerceIn(0.35f, 0.88f)
}

/** Calculates how alike the corrected voices are, for corrections where nobody did that yet. */
internal fun measured(corrections: List<Correction>, prints: Map<Int, FloatArray>, print: (start: Long, end: Long) -> FloatArray?): List<Correction> = corrections.map { one ->
    if (one.alike != null || one.same) one
    // Half a second of "yes" would only mislead.
    else if (one.end - one.start < 1_000) one
    else prints[one.from]?.let { before -> print(one.start, one.end)?.let { one.copy(alike = likeness(before, it)) } } ?: one
}

private const val MARGIN = 0.02f

/** A voice that the user had NOIR remember. */
@Serializable
internal class KnownVoice(val id: String, val name: String, val print: FloatArray, val heardMs: Long = 0)

/** Who the groups are. Each known voice is given only once, to the group that sounds most like it. */
internal fun recognize(prints: List<FloatArray?>, known: List<KnownVoice>): List<KnownVoice?> {
    val found = arrayOfNulls<KnownVoice>(prints.size)
    val pairs = prints.flatMapIndexed { index, print -> known.map { Triple(index, it, print?.let { p -> likeness(p, it.print) } ?: 0f) } }
    for ((index, voice, alike) in pairs.sortedByDescending { it.third }) {
        if (alike < SAME_VOICE) break
        if (found[index] == null && voice !in found) found[index] = voice
    }
    return found.toList()
}

/**
 * Measured with ten speakers in English and Chinese who came back several times, cut into parts of 1, 1.5, 2.5 and
 * 5 minutes: from 0.65 on the number of people found was right, with one too many in one of four cases.
 */
internal const val SAME_VOICE = 0.65f
private const val PROBABLY_SAME = 0.5f
private const val CLEAR_MS = 3_000L
private const val TOO_SHORT_MS = 1_500L
private const val LONG_ENOUGH = 30_000L
