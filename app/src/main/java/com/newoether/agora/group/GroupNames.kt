package com.newoether.agora.group

import java.text.Normalizer

/**
 * Everybody in a group has another name, also for the eye: "Kat" and a "Kat" with a Cyrillic letter
 * would be the same person. The NOIR server has the same rules (`_gr_look`, `_gr_name`).
 */
internal object GroupNames {
    private const val FROM = "0135|!\u0456\u0131\u0430\u0435\u043e\u0441\u0440\u0445\u0443\u0455\u0458\u0501\u04cf\u03b1\u03bf\u03c1\u03c5\u03bd\u03b9\u03ba\u03c4\u03b2\u03b7\u0447\u051b\u051d"
    private const val TO = "olesllliaeocpxysjdlaopuviktbn4qw"
    private val SAME = FROM.zip(TO).toMap()
    private val RESERVED = setOf("noir", "system", "host", "everyone", "all", "person", "ai", "you", "user", "assistant")
    private val ALIKE = setOf(
        Character.UnicodeScript.LATIN, Character.UnicodeScript.CYRILLIC, Character.UnicodeScript.GREEK,
        Character.UnicodeScript.ARMENIAN, Character.UnicodeScript.CHEROKEE, Character.UnicodeScript.COPTIC,
    )

    fun look(name: String): String = Normalizer.normalize(name, Normalizer.Form.NFKD).lowercase().filter(Char::isLetterOrDigit)
        .map { SAME[it] ?: it }.joinToString("").replace("rn", "m").replace("vv", "w").replace("i", "l")

    /** The name as it will be shown, or a [GroupException] that says why not. */
    fun checked(value: String?): String {
        val name = GroupText.ownName(value.orEmpty())?.takeIf { look(it).isNotEmpty() }
            ?: throw GroupException("Please choose a name with 1 to 32 letters, digits or spaces.")
        val scripts = name.codePoints().toArray().filter(Character::isLetter).map { Character.UnicodeScript.of(it) }.toSet()
        if (scripts.count { it in ALIKE } > 1) throw GroupException("The name \"$name\" mixes alphabets that look alike.")
        if (name.lowercase() in RESERVED) throw GroupException("The name \"$name\" is reserved.")
        return name
    }

    fun free(taken: List<String>, wanted: List<String>) {
        val looks = wanted.filter(String::isNotEmpty).map(::look)
        val others = taken.filter(String::isNotEmpty).map(::look).toSet()
        if (looks.toSet().size < looks.size || looks.any { it in others }) {
            throw GroupException("This name is taken in the group, or looks like another one. Please choose a different one.")
        }
    }
}
