package com.newoether.agora.ears

import java.text.Normalizer
import java.util.Locale

/** Looks up how the words of a name sound, in the list that comes with the small model: one word per line, then its sounds. */
internal object Sounds {
    /** One entry for each way to say it, or none if a word is not in the list. Then the name has to be taught. */
    fun of(name: String, list: Sequence<String>): List<String> {
        val words = plain(name).uppercase(Locale.ROOT).split(Regex("[^\\p{L}\\p{N}']+")).filter { it.isNotEmpty() }
        if (words.isEmpty() || words.size > MOST_WORDS) return emptyList()
        val found = HashMap<String, MutableSet<String>>()
        for (line in list) {
            val word = line.substringBefore(' ')
            if (word in words) found.getOrPut(word) { linkedSetOf() } += line.substringAfter(' ').trim()
        }
        return words.fold(listOf("")) { ways, word -> ways.flatMap { way -> found[word].orEmpty().map { "$way $it".trim() } } }
            .flatMap { listOf(it, it.replace(OPEN, "EH1 R $1")) }.distinct().take(MOST_WAYS)
    }

    /** Before an R and a vowel, many say the A of "Lara" like the one in "Sarah". */
    private val OPEN = Regex("AA1 R ([AEIOU])")
    private const val MOST_WORDS = 3
    private const val MOST_WAYS = 8
}

/** Without accents: the model only knows plain letters. */
private fun plain(text: String) = Normalizer.normalize(text, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

internal object EarsWords {
    private val WORD = Regex("[\\p{L}\\p{M}\\p{N}']+")
    private val BEFORE = setOf("hey", "hi", "hello", "ok", "okay", "yo", "oh", "um", "uh", "so", "hallo", "hola", "salut", "oi", "ciao", "привет", "эй")

    /**
     * What comes after the name in something that was said, or null if it does not begin with the name. Speech recognition
     * writes names in many ways, so something close is enough. [names] are the name and how it was heard while teaching.
     */
    fun afterName(said: String, names: List<String>): String? {
        val words = WORD.findAll(said).take(6).toList()
        for (first in words.indices.take(3)) {
            if (first > 0 && plain(words[first - 1].value).lowercase(Locale.ROOT) !in BEFORE) return null
            for (name in names) {
                val count = WORD.findAll(name).count().coerceAtLeast(1)
                for (many in setOf(count, count + 1, 1)) {
                    val last = first + many - 1
                    if (last !in words.indices) continue
                    if (alike((first..last).joinToString("") { words[it].value }, name)) {
                        return said.substring(words[last].range.last + 1).trimStart { !it.isLetterOrDigit() }.trim()
                    }
                }
            }
        }
        return null
    }

    internal fun alike(heard: String, name: String): Boolean {
        fun letters(text: String) = plain(text).lowercase(Locale.ROOT).filter { it.isLetterOrDigit() }
        val a = letters(heard)
        val b = letters(name)
        if (a.isEmpty() || b.isEmpty()) return false
        if (a == b) return true
        return 1f - distance(a, b).toFloat() / maxOf(a.length, b.length) >= CLOSE
    }

    private fun distance(a: String, b: String): Int {
        var row = IntArray(b.length + 1) { it }
        for (i in a.indices) {
            val next = IntArray(b.length + 1).also { it[0] = i + 1 }
            for (j in b.indices) next[j + 1] = minOf(row[j + 1] + 1, next[j] + 1, row[j] + if (a[i] == b[j]) 0 else 1)
            row = next
        }
        return row[b.length]
    }

    private const val CLOSE = 0.6f
}
