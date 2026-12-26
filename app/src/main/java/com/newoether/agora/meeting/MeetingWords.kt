package com.newoether.agora.meeting

import kotlinx.serialization.Serializable

/** Something that was heard wrong once and is likely to be heard wrong again. */
@Serializable
internal data class Fix(val wrong: String, val right: String)

private val WORD = Regex("[\\p{L}\\p{N}](?:[\\p{L}\\p{N}'\u2019.-]*[\\p{L}\\p{N}])?")

/** A name, an abbreviation or something with a number, which models get wrong the most. */
private fun special(text: String) = text.any { it.isUpperCase() || it.isDigit() } || text.any { it.code > 0x2E80 }

/**
 * What the user changed from [old] to [new]. Only short changes of words count: a sentence that was written anew says
 * nothing about hearing, and a rule from "a" to "the" would only do harm.
 */
internal fun fixesIn(old: String, new: String): List<Fix> {
    val a = WORD.findAll(old).map { it.value }.toList()
    val b = WORD.findAll(new).map { it.value }.toList()
    if (a.size > 600 || b.size > 600) return emptyList()
    // The longest run of words that both have in common.
    val same = Array(a.size + 1) { IntArray(b.size + 1) }
    for (i in a.indices.reversed()) for (j in b.indices.reversed()) same[i][j] = if (a[i] == b[j]) same[i + 1][j + 1] + 1 else maxOf(same[i + 1][j], same[i][j + 1])
    val fixes = mutableListOf<Fix>()
    var i = 0
    var j = 0
    while (i < a.size || j < b.size) {
        if (i < a.size && j < b.size && a[i] == b[j]) { i++; j++; continue }
        val from = i
        val to = j
        while ((i < a.size || j < b.size) && !(i < a.size && j < b.size && a[i] == b[j])) {
            if (j >= b.size || i < a.size && same[i + 1][j] >= same[i][j + 1]) i++ else j++
        }
        val wrong = a.subList(from, i).joinToString(" ")
        val right = b.subList(to, j).joinToString(" ")
        if (i - from in 1..4 && j - to in 1..4 && wrong.length in 3..40 && right.length in 2..40 && special(right) && soundsLike(wrong, right)) fixes += Fix(wrong, right)
    }
    return fixes.distinct()
}

/** What was heard wrong is still similar. Anything else is a change of mind. */
private fun soundsLike(a: String, b: String): Boolean {
    val one = a.lowercase().filter(Char::isLetterOrDigit)
    val two = b.lowercase().filter(Char::isLetterOrDigit)
    var row = IntArray(two.length + 1) { it }
    for (i in one.indices) {
        val next = IntArray(two.length + 1)
        next[0] = i + 1
        for (j in two.indices) next[j + 1] = minOf(row[j + 1] + 1, next[j] + 1, row[j] + if (one[i] == two[j]) 0 else 1)
        row = next
    }
    return row[two.length] <= maxOf(one.length, two.length) * 0.67
}

/** "here" was heard for "Hera" once, and is still right everywhere else. Such a word is only a hint for the model. */
private fun Fix.isCommon() = wrong.length < 6 && ' ' !in wrong && wrong.none { it.isUpperCase() || it.isDigit() }

/** Corrects whole words, and only when they are written exactly as before: "Bill" may be wrong where "bill" is right. */
internal fun List<Fix>.applyTo(text: String): String = fold(text) { now, fix ->
    if (fix.wrong !in now || fix.isCommon()) now
    else Regex("(?<![\\p{L}\\p{N}])" + fix.wrong.split(' ').joinToString("[ ,]+") { Regex.escape(it) } + "(?![\\p{L}\\p{N}])").replace(now, Regex.escapeReplacement(fix.right))
}

/** The newest rule for a word wins, and one that would undo it goes. */
internal fun learned(before: List<Fix>, new: List<Fix>): List<Fix> =
    (before.filterNot { old -> new.any { it.wrong == old.wrong || it.right == old.wrong && it.wrong == old.right } } + new).takeLast(MOST_WORDS)

private const val MOST_WORDS = 200
