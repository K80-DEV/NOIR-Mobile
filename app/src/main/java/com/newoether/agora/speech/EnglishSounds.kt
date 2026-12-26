package com.newoether.agora.speech

import java.io.File

/**
 * Turns English text into the sounds that Piper, Kitten and Matcha voices were trained on. sherpa-onnx does not do this
 * any more, because the part that did has another licence. The words come from the list of the Kokoro voices.
 */
internal class EnglishSounds(words: ByteArray, tokens: List<String>) {
    constructor(words: File, tokens: File) : this(words.readBytes(), tokens.readLines())

    private val list = words
    /** Checksum and place of every word, sorted. A map of 178,000 texts would need far more memory. */
    private val index: LongArray
    /** The model knows only these. */
    private val known: Set<Int> = tokens.mapNotNull { line -> line.takeIf { it.isNotEmpty() }?.let { if (it[0] == ' ') ' '.code else it.codePointAt(0) } }.toSet()

    init {
        val places = ArrayList<Long>(180_000)
        var start = 0
        while (start < list.size) {
            var end = start
            while (end < list.size && list[end] != ' '.code.toByte() && list[end] != NEW_LINE) end++
            if (end > start) places += (hash(list, start, end).toLong() shl 32) or start.toLong()
            while (end < list.size && list[end] != NEW_LINE) end++
            start = end + 1
        }
        index = places.toLongArray().apply { sort() }
    }

    private fun hash(bytes: ByteArray, from: Int, to: Int): Int {
        var result = 17
        for (i in from until to) result = result * 31 + bytes[i]
        return result
    }

    /** The sounds of a word in the list, or null. */
    private fun listed(word: String): String? {
        val bytes = word.toByteArray()
        val wanted = hash(bytes, 0, bytes.size)
        var low = 0
        var high = index.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if ((index[middle] shr 32).toInt() < wanted) low = middle + 1 else high = middle
        }
        while (low < index.size && (index[low] shr 32).toInt() == wanted) {
            val at = index[low++].toInt()
            val end = at + bytes.size
            if (end < list.size && list[end] == ' '.code.toByte() && bytes.indices.all { list[at + it] == bytes[it] }) {
                var stop = end
                while (stop < list.size && list[stop] != NEW_LINE) stop++
                return list.decodeToString(end, stop).split(' ').joinToString("") { SOUNDS[it] ?: it.trim() }
            }
        }
        return null
    }

    /** One entry for each sentence, in the form the voice wants. */
    fun sentences(text: String): Array<IntArray> = SENTENCE.findAll(spokenEnglish(text)).map { sounds(it.value) }
        .map { line -> line.codePoints().filter { it in known }.toArray() }.filter { it.isNotEmpty() }.toList().toTypedArray()

    fun sounds(text: String): String {
        val shouting = text.none { it.isLowerCase() } && text.split(' ').let { words -> words.size > 1 && words.any { it.count(Char::isLetter) > 3 } }
        val out = StringBuilder()
        for (part in PARTS.findAll(text.replace('’', '\'').replace('\u2014', ','))) {
            val value = part.value
            if (value[0].isLetter()) out.append(word(value, shouting))
            else if (value.isBlank()) out.append(' ')
            else out.append(value)
        }
        return out.toString().replace(Regex(" +"), " ").trim()
    }

    private fun word(original: String, shouting: Boolean): String {
        if (DOTTED.matches(original)) return spell(original.filter { it != '.' })
        val word = original.trim('\'').lowercase()
        WEAK[word]?.let { if (original.length < 2 || !original.all(Char::isUpperCase) || shouting) return it }
        val capitals = !shouting && original.length > 1 && original.all { it.isUpperCase() }
        if (capitals && original.length <= 3) return spell(word)
        listed(word)?.let { return it }
        if (word.endsWith("'s")) return word(original.dropLast(2), shouting).let { it + if (it.isNotEmpty() && it.last() in "ptkfθ") "s" else "z" }
        if (capitals && original.length <= 5 || word.none { it in "aeiouy" }) return spell(word)
        return ended(word) ?: joined(word) ?: guess(word)
    }

    private fun ended(word: String): String? {
        for ((end, sound) in ENDINGS) {
            if (!word.endsWith(end) || word.length < end.length + 3) continue
            val stem = word.dropLast(end.length)
            val base = listed(stem) ?: (if (end[0] in "ei") listed(stem + "e") else null) ?: continue
            return base + when {
                end == "s" && base.last() in "ptkfθ" -> "s"
                end == "ed" && base.last() in "td" -> "ᵻd"
                end == "ed" && base.last() in "pkfsʃθ" -> "t"
                else -> sound
            }
        }
        return null
    }

    /** Names such as "Vaultwarden" are often two words. */
    private fun joined(word: String): String? {
        for (cut in word.length - 3 downTo 3) {
            val first = listed(word.take(cut)) ?: continue
            val second = listed(word.drop(cut)) ?: continue
            return first + second.replace('ˈ', 'ˌ')
        }
        return null
    }

    private fun guess(word: String): String {
        val out = StringBuilder()
        var at = 0
        var stressed = false
        val quietEnd = word.length > 3 && word.endsWith("e") && word[word.length - 2] !in "aeiouy"
        val end = if (quietEnd) word.length - 1 else word.length
        while (at < end) {
            val (letters, sound) = LETTERS.first { word.startsWith(it.first, at) || it.first.isEmpty() }
            if (!stressed && sound.isNotEmpty() && sound[0] in VOWELS) {
                out.append('ˈ')
                stressed = true
            }
            out.append(sound)
            val twice = letters.length == 1 && word.getOrNull(at + 1) == word[at]
            at += maxOf(1, letters.length) + if (twice) 1 else 0
        }
        return out.toString()
    }

    private fun spell(word: String): String = word.lowercase().mapNotNull { NAMES[it] }.joinToString(" ")

    private companion object {
        const val NEW_LINE = '\n'.code.toByte()
        const val VOWELS = "aeiouæɑɔəɛɜɪʊʌᵻ"
        val SENTENCE = Regex("""[^.!?\n]+(?:[.!?]+(?=\S)[^.!?\n]*)*[.!?]*""")
        val PARTS = Regex("""(?:\p{L}\.){2,}|\p{L}[\p{L}']*|\s+|[^\p{L}\s]""")
        val DOTTED = Regex("""(?:\p{L}\.){2,}""")
        /** The list writes some sounds with one letter that the voices know as two. */
        val SOUNDS = mapOf("A" to "eɪ", "I" to "aɪ", "W" to "aʊ", "O" to "oʊ", "Y" to "ɔɪ", "ʤ" to "dʒ", "ʧ" to "tʃ", "ᵊ" to "ə", "T" to "ɾ")
        val WEAK = mapOf("the" to "ðə", "a" to "ə")
        val ENDINGS = listOf("ing" to "ɪŋ", "ness" to "nəs", "less" to "ləs", "able" to "əbəl", "ment" to "mənt", "ers" to "ɚz", "er" to "ɚ", "ed" to "d", "ly" to "li", "es" to "ᵻz", "s" to "z")
        val NAMES = mapOf(
            'a' to "ˈeɪ", 'b' to "bˈi", 'c' to "sˈi", 'd' to "dˈi", 'e' to "ˈi", 'f' to "ˈɛf", 'g' to "dʒˈi", 'h' to "ˈeɪtʃ", 'i' to "ˈaɪ", 'j' to "dʒˈeɪ",
            'k' to "kˈeɪ", 'l' to "ˈɛl", 'm' to "ˈɛm", 'n' to "ˈɛn", 'o' to "ˈoʊ", 'p' to "pˈi", 'q' to "kjˈu", 'r' to "ˈɑɹ", 's' to "ˈɛs", 't' to "tˈi",
            'u' to "jˈu", 'v' to "vˈi", 'w' to "dˈʌbəlju", 'x' to "ˈɛks", 'y' to "wˈaɪ", 'z' to "zˈi",
        )
        val LETTERS = listOf(
            "tion" to "ʃən", "sch" to "ʃ", "tch" to "tʃ", "igh" to "aɪ", "ch" to "tʃ", "sh" to "ʃ", "th" to "θ", "ph" to "f", "ck" to "k", "ng" to "ŋ", "qu" to "kw",
            "wh" to "w", "kn" to "n", "ee" to "i", "ea" to "i", "oo" to "u", "ou" to "aʊ", "ow" to "oʊ", "oi" to "ɔɪ", "oy" to "ɔɪ", "ai" to "eɪ", "ay" to "eɪ",
            "au" to "ɔ", "aw" to "ɔ", "ie" to "i", "ei" to "eɪ", "ar" to "ɑɹ", "or" to "ɔɹ", "er" to "ɚ", "ir" to "ɜɹ", "ur" to "ɜɹ", "ce" to "sɛ", "ci" to "sɪ", "cy" to "si",
            "a" to "æ", "b" to "b", "c" to "k", "d" to "d", "e" to "ɛ", "f" to "f", "g" to "ɡ", "h" to "h", "i" to "ɪ", "j" to "dʒ", "k" to "k", "l" to "l", "m" to "m",
            "n" to "n", "o" to "oʊ", "p" to "p", "q" to "k", "r" to "ɹ", "s" to "s", "t" to "t", "u" to "ʌ", "v" to "v", "w" to "w", "x" to "ks", "y" to "i", "z" to "z", "" to "",
        )
    }
}

private val ONES = ("zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen seventeen eighteen nineteen").split(' ')
private val TENS = "- - twenty thirty forty fifty sixty seventy eighty ninety".split(' ')
private val LARGE = listOf(1_000_000_000_000L to "trillion", 1_000_000_000L to "billion", 1_000_000L to "million", 1_000L to "thousand", 100L to "hundred")
private val ORDINALS = mapOf("one" to "first", "two" to "second", "three" to "third", "five" to "fifth", "eight" to "eighth", "nine" to "ninth", "twelve" to "twelfth")

internal fun englishNumber(number: Long): String {
    if (number < 20) return ONES[number.toInt()]
    if (number < 100) return TENS[(number / 10).toInt()] + if (number % 10 == 0L) "" else " " + ONES[(number % 10).toInt()]
    val (size, name) = LARGE.first { number >= it.first }
    return englishNumber(number / size) + " " + name + if (number % size == 0L) "" else " " + englishNumber(number % size)
}

private fun ordinal(number: Long): String {
    val words = englishNumber(number)
    val last = words.substringAfterLast(' ')
    return words.dropLast(last.length) + (ORDINALS[last] ?: if (last.endsWith("y")) last.dropLast(1) + "ieth" else last + "th")
}

private fun digits(text: String) = text.filter { it.isDigit() }.map { ONES[it - '0'] }.joinToString(" ")

private fun whole(text: String): String {
    val plain = text.replace(",", "")
    if (plain.length > 15 || plain.length > 1 && plain[0] == '0') return digits(plain)
    val number = plain.toLong()
    // Years are spoken in two halves.
    if (plain.length == 4 && ',' !in text && (number in 1100..1999 || number in 2010..2099) && number % 100 != 0L) {
        return englishNumber(number / 100) + " " + (if (number % 100 < 10) "oh " else "") + englishNumber(number % 100)
    }
    return englishNumber(number)
}

/** Writes numbers and signs as words. */
internal fun spokenEnglish(text: String): String {
    val number = """\d{1,3}(?:,\d{3})+|\d+"""
    var out = text
    fun change(pattern: String, to: (List<String>) -> String) {
        out = Regex(pattern).replace(out) { " " + to(it.groupValues) + " " }
    }
    fun money(sign: String, one: String, many: String) = change("$sign($number)(?:\\.(\\d\\d))?(?!\\d)( (?:thousand|million|billion|trillion))?") { (_, sum, small, size) ->
        whole(sum) + size + (if (sum == "1" && size.isEmpty()) " $one" else " $many") + if (small.isEmpty() || small == "00") "" else " and " + englishNumber(small.toLong())
    }
    money("\\$", "dollar", "dollars")
    money("€", "euro", "euros")
    money("£", "pound", "pounds")
    change("""(?<!\d)(\d{1,2}):([0-5]\d)(?![\d:])""") { (_, hour, minute) ->
        englishNumber(hour.toLong()) + when { minute == "00" -> " o'clock"; minute[0] == '0' -> " oh " + ONES[minute[1] - '0']; else -> " " + englishNumber(minute.toLong()) }
    }
    change("""(?<![\d.])(\d{1,9})(?:st|nd|rd|th)\b""") { ordinal(it[1].toLong()) }
    change("""(?<![\d.])(\d+)((?:\.\d+)+)""") { (_, first, rest) -> whole(first) + rest.split('.').drop(1).joinToString("") { " point " + digits(it) } }
    change("""(?<![\p{L}\d])[-\u2212](?=\d)""") { "minus" }
    change("""(?<=\d)\s?[-\u2013](?=\d)""") { "to" }
    change(number) { whole(it[0]) }
    for ((sign, word) in listOf("%" to "percent", "&" to "and", "+" to "plus", "=" to "equals", "@" to "at", "°" to "degrees")) out = out.replace(sign, " $word ")
    return out.replace(Regex(" +([,.;:!?])"), "$1").replace(Regex("[ \\t]+"), " ").trim()
}
