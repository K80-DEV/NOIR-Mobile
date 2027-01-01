package com.newoether.agora.data

/**
 * Finds the parts of a long skill. The server has the same rules in skill_parts.py, and both are tested with the same text.
 */
internal object SkillSections {
    /** In bytes. A longer skill is read section by section. */
    const val READ_WHOLE = 32 * 1024
    private const val MOST = 60

    private data class Heading(val level: Int, val title: String, val start: Int, val end: Int)

    private val fenceMark = Regex("^ {0,3}(`{3,}|~{3,})")
    private val heading = Regex("^ {0,3}(#{1,6})[ \\t]+(.*?)(?:[ \\t]+#+)?[ \\t]*\\r?\\n?$")
    private val lines = Regex("[^\\n]*\\n|[^\\n]+")
    private val spaces = Regex("\\s+")

    /** A section goes to the next heading that is not below it. Code blocks are left out. */
    private fun outline(text: String): List<Heading> {
        val found = mutableListOf<Heading>()
        var fence = ""
        for (match in lines.findAll(text)) {
            val line = match.value
            val mark = fenceMark.find(line)?.groupValues?.get(1)
            if (fence.isNotEmpty()) {
                if (mark != null && mark.startsWith(fence) && line.trim().trim(fence[0]).isEmpty()) fence = ""
            } else if (mark != null) {
                fence = mark
            } else {
                heading.find(line)?.takeIf { it.groupValues[2].isNotEmpty() }?.let {
                    found += Heading(it.groupValues[1].length, it.groupValues[2], match.range.first, text.length)
                }
            }
        }
        return found.mapIndexed { i, here ->
            here.copy(end = found.drop(i + 1).firstOrNull { it.level <= here.level }?.start ?: text.length)
        }
    }

    /** The headings as a list. The deepest ones are left out first if there are too many. Empty if there is nothing to choose from. */
    fun contents(text: String): String {
        val all = outline(text)
        if (all.size < 2) return ""
        val shown = (6 downTo 1).map { deepest -> all.filter { it.level <= deepest } }
            .let { tries -> tries.firstOrNull { it.size <= MOST } ?: tries.last() }.ifEmpty { all }
        val top = shown.minOf { it.level }
        val more = shown.size - MOST
        return shown.take(MOST).joinToString("\n") { "  ".repeat(it.level - top) + "- " + it.title } +
            if (more > 0) "\n- and $more more" else ""
    }

    private fun plain(text: String) =
        text.replace("`", "").replace("*", "").trim().trimStart('#').trim().replace(spaces, " ").lowercase()

    /** The section with this heading. The start of the heading is enough, such as its number. An error names the headings. */
    fun section(text: String, section: String): String {
        val want = plain(section)
        val all = outline(text)
        val fits = listOf<(String) -> Boolean>(
            { it == want },
            { it.startsWith(want) && it.getOrNull(want.length)?.isLetterOrDigit() != true },
            { want in it },
        )
        for (fit in fits) {
            val hits = all.filter { fit(plain(it.title)) }
            if (hits.size == 1) return text.substring(hits[0].start, hits[0].end).trimEnd()
            if (hits.isNotEmpty()) return "Error: several sections fit: " + hits.take(20).joinToString("; ") { it.title }
        }
        return "Error: no section like that. " +
            if (all.size > 1) "The sections are:\n" + contents(text) else "This skill has no sections. Read it without section."
    }

    /** What the AI gets when it reads a skill. */
    fun read(text: String, section: String): String {
        if (section.isNotBlank()) return section(text, section)
        val contents = contents(text)
        if (contents.isEmpty() || text.encodeToByteArray().size <= READ_WHOLE) return text
        val all = outline(text)
        val first = if (all[0].level < all[1].level) all[1].start else all[0].start
        return text.take(minOf(first, 4000)).trimEnd() +
            "\n\n[NOIR: this skill is long, so this is only its beginning. Read what you need with section, one at a time. Its sections:\n$contents]"
    }
}
