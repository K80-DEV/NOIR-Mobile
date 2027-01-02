package com.newoether.agora.viewmodel

import java.util.UUID

/**
 * Makes long results of tools fit. The model has to read every character of them, and in the output
 * of a program the beginning and the end tell the most. What is left out stays here for a while, so
 * that the model can open it with `read_more`.
 */
internal class LongResults(private val most: Int = 12, private val characters: Int = 4_000_000) {
    private data class Kept(val chat: String, val text: String)
    private val kept = LinkedHashMap<String, Kept>()

    @Synchronized fun keep(chat: String, text: String): String {
        val id = "r" + UUID.randomUUID().toString().take(6)
        kept[id] = Kept(chat, text)
        while (kept.size > most || kept.size > 1 && kept.values.sumOf { it.text.length } > characters) kept.remove(kept.keys.first())
        return id
    }

    @Synchronized fun list(chat: String): List<String> = kept.filterValues { it.chat == chat }
        .map { (id, it) -> "$id: ${it.text.length} characters, begins with “${it.text.lineSequence().first { line -> line.isNotBlank() }.trim().take(80)}”" }

    /** Only the chat that ran the tool can open its result. */
    @Synchronized fun open(chat: String, id: String): String? = kept[id]?.takeIf { it.chat == chat }?.text
}

/** Longest result of a terminal, an MCP server or a connection that the model gets at once, about 6,000 tokens. */
internal const val LONG_RESULT = 24_000

/** The user's choice, kept up to date by the app. */
@Volatile internal var longestResult = LONG_RESULT

/** With [errors], lines from the middle that name an error stay visible. [keep] returns the id for `read_more`, or null where the model does not have that tool. */
internal fun fitResult(text: String, limit: Int = longestResult, errors: Boolean = false, keep: (String) -> String?): String {
    if (text.length <= limit) return text
    var head = text.lastIndexOf('\n', limit * 2 / 3).takeIf { it > limit / 3 }?.plus(1) ?: (limit * 2 / 3)
    var tail = text.indexOf('\n', text.length - limit / 4).takeIf { it in 0 until text.length - limit / 8 }?.plus(1) ?: (text.length - limit / 4)
    if (text[head - 1].isHighSurrogate()) head--
    if (text[tail].isLowSurrogate()) tail++
    val id = keep(text)
    val how = if (id != null) "Read them with read_more, id=$id, offset=$head, or look for words with find."
        else "Ask for a smaller part if you need them."
    val lines = if (errors) com.newoether.agora.viewmodel.work.WorkRules.errors(text.substring(head, tail)) else emptyList()
    val there = if (lines.isEmpty()) "" else " In there:\n" + lines.joinToString("\n")
    return text.substring(0, head).trimEnd('\n') + "\n\n[… ${tail - head} of ${text.length} characters left out here. $how$there]\n\n" + text.substring(tail)
}

private val ESCAPES = Regex("\u001B(?:\\[[0-?]*[ -/]*[@-~]|\\][^\u0007\u001B]*(?:\u0007|\u001B\\\\)?|[@-Z\\\\-_])")
private const val REPEATS = 4

/** Terminal output without colors, the earlier states of progress bars, and lines that repeat many times. */
internal fun tidyTerminal(text: String): String {
    var result = if ('\u001B' in text) ESCAPES.replace(text, "") else text
    if ('\r' in result) {
        result = result.replace("\r\n", "\n").split('\n')
            .joinToString("\n") { line -> if ('\r' in line) line.split('\r').lastOrNull { it.isNotBlank() }.orEmpty() else line }
    }
    val lines = result.split('\n')
    if (lines.size < REPEATS) return result
    val out = ArrayList<String>(lines.size)
    var at = 0
    while (at < lines.size) {
        var end = at + 1
        while (end < lines.size && lines[end] == lines[at]) end++
        if (end - at >= REPEATS && lines[at].isNotBlank()) {
            out += lines[at]
            out += "[the same line ${end - at - 1} more times]"
        } else {
            for (index in at until end) out += lines[index]
        }
        at = end
    }
    return out.joinToString("\n")
}

/** Up to three offered names that look like what the model asked for. */
internal fun similarTools(asked: String, offered: Collection<String>): List<String> {
    fun words(name: String) = name.lowercase().split('_', '-', '.', ' ').filter { it.length > 2 }.toSet()
    val wanted = asked.lowercase()
    return offered.map { name ->
        val far = distance(wanted, name.lowercase())
        val common = words(asked).intersect(words(name)).size
        name to when {
            far <= maxOf(2, wanted.length / 4) -> 100 - far
            wanted.length > 3 && (wanted in name.lowercase() || name.lowercase() in wanted) -> 50
            else -> common * 10
        }
    }.filter { it.second > 0 }.sortedByDescending { it.second }.take(3).map { it.first }
}

private fun distance(a: String, b: String): Int {
    var row = IntArray(b.length + 1) { it }
    for (i in 1..a.length) {
        val next = IntArray(b.length + 1)
        next[0] = i
        for (j in 1..b.length) next[j] = minOf(row[j] + 1, next[j - 1] + 1, row[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
        row = next
    }
    return row[b.length]
}
