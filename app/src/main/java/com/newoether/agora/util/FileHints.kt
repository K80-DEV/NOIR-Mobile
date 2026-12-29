package com.newoether.agora.util

import java.io.File

/** What helps a model that was nearly right about a file, so that it does not have to search first. */

private const val MOST_LINES = 5_000
private const val MOST_SHOWN = 4_000

/** Why [old] was not found, with what stands there instead. Empty if there is nothing like it. */
internal fun editMissedHint(content: String, old: String): String {
    val lines = content.split('\n').map { it.removeSuffix("\r") }
    val wanted = old.trim('\n', '\r').split('\n').map(::plain)
    if (wanted.all(String::isEmpty) || lines.size > MOST_LINES) return ""
    val here = lines.map(::plain)
    val same = (0..here.size - wanted.size).firstOrNull { at -> wanted.indices.all { here[at + it] == wanted[it] } }
    if (same != null) {
        return ". Lines ${same + 1}-${same + wanted.size} differ only in spaces or tabs. Exactly there:\n" +
            lines.subList(same, same + wanted.size).joinToString("\n").take(MOST_SHOWN)
    }
    val near = nearest(wanted.first(String::isNotEmpty), here, 1).firstOrNull() ?: return ". Nothing in it is like the first line; read the file again"
    val at = here.indexOf(near)
    return ". The nearest place is line ${at + 1}:\n" +
        lines.subList(maxOf(0, at - 1), minOf(lines.size, at + wanted.size + 1)).joinToString("\n").take(MOST_SHOWN)
}

/** For a file that does not exist: what is called nearly the same in its folder. */
internal fun fileMissingHint(file: File): String {
    val folder = file.parentFile ?: return ""
    if (!folder.isDirectory) return ". Its folder does not exist either"
    val near = nearest(file.name, folder.list()?.take(MOST_LINES).orEmpty(), 3)
    return if (near.isEmpty()) "" else ". In that folder there is: ${near.joinToString()}"
}

private fun plain(line: String) = line.split(' ', '\t', '\r').filter(String::isNotEmpty).joinToString(" ")

/** The [most] texts that are most like [wanted], best first, and only those that are really like it. */
internal fun nearest(wanted: String, all: List<String>, most: Int): List<String> {
    val target = pairs(wanted.lowercase())
    if (target.isEmpty()) return emptyList()
    return all.distinct()
        .filter { it.length in wanted.length / 3..wanted.length * 3 }
        .map { it to alike(target, pairs(it.lowercase())) }
        .filter { it.second >= 0.5 }
        .sortedByDescending { it.second }
        .take(most)
        .map { it.first }
}

private fun pairs(text: String): Map<String, Int> = " $text ".windowed(2).groupingBy { it }.eachCount()

private fun alike(a: Map<String, Int>, b: Map<String, Int>): Double =
    2.0 * a.entries.sumOf { (pair, count) -> minOf(count, b[pair] ?: 0) } / (a.values.sum() + b.values.sum())
