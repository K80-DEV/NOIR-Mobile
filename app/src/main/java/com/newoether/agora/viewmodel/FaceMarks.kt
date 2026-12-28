package com.newoether.agora.viewmodel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import com.newoether.agora.api.StreamEvent
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.Participant
import com.newoether.agora.ui.fold.Feeling
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * The AI writes how it feels into its answer as a mark, `[face: happy]`. This takes the marks out before anything stores,
 * shows or speaks the text, and remembers for the face where they were. No text is kept for that, only how the letters
 * after a mark add up. Models are not exact, so `(Face: happy 😊)`, `**[mood: curious, amused]**` and `[curious]` count too.
 */
internal object FaceMarks {
    @Serializable
    data class Mark(val feeling: String, val length: Int = 0, val sum: Int = 0)

    const val OPEN = "[face:"
    private const val LONGEST = 64
    private const val REMEMBERED = 1_000
    private const val LETTERS = 12
    private const val OPENERS = "[(<{【［*_`"
    private const val CLOSERS = "])>}】］"
    private const val STARS = "[*_`]{0,3}"
    private val WORDS = listOf("face", "feeling", "mood", "emotion", "expression")
    private val whole = Regex("""($STARS)([\[(<{【［]{1,3})\s*$STARS(${WORDS.joinToString("|")})\s*$STARS\s*[:=：-]\s*([^\[\]()<>{}【】［］\n]{1,45})[\])>}】］]""", RegexOption.IGNORE_CASE)
    private val tag = Regex("""()()<(face)>([^<>\n]{1,45})</face>""", RegexOption.IGNORE_CASE)
    private val alone = Regex("""($STARS)[\[【［]\s*(\p{L}{3,20})[^\p{L}\p{N}\[\]\n]{0,8}[\]】］]""")
    private val maybe = Regex("""(?:${WORDS.joinToString("|")})[\s*_`]*[:=：-]|<face>""", RegexOption.IGNORE_CASE)

    /** The feeling in what may be a complete mark, and the stars around it. */
    private fun read(text: CharSequence): Pair<String, String>? {
        val (stars, open, word, said) = (whole.matchEntire(text) ?: tag.matchEntire(text) ?: return null).destructured
        val known = said.split(Regex("[^\\p{L}]+")).firstNotNullOfOrNull(Feeling::meant)?.name?.lowercase()
        // Any other word is only one if it is written as the AI was told.
        val other = said.trim().lowercase().takeIf { open.endsWith("[") && word.equals("face", true) && it.matches(Regex("[\\p{L}_ -]{1,30}")) }
        return (known ?: other)?.let { it to stars }
    }

    /** Only the name of a feeling. That is one from an AI that knows about its face, and not the text of a link. */
    private fun readAlone(text: CharSequence): Pair<String, String>? =
        alone.matchEntire(text)?.destructured?.let { (stars, name) -> Feeling.meant(name)?.let { it.name.lowercase() to stars } }

    /** Whether the AI ever knew about its face here. Only then is `[happy]` surely a mark. */
    @Volatile
    var used = false
        private set
    private val names = Feeling.names.joinToString("|", "(?:", ")")
    private val lone = Regex("""(?<![\p{L}\p{N}\[\]\\`])([*_]{0,3})[\[【［]([\s:：]*)$names(?:[\s,&/]+$names)*[^\p{L}\p{N}\[\]\n]{0,8}[\]】］]\1(?![(\[:])[ \t]?""", RegexOption.IGNORE_CASE)
    private val code = Regex("""```[\s\S]*?(?:```|$)|`[^`\n]+`""")

    // The rest is the same in the server (persona.py) and its page (chat.html), and all three have the same examples in their tests.
    private const val LINK = """(?!\((?:https?:|mailto:|[/#.]))"""
    private val loose = Regex("""([*_`]{0,3})([\[(<{【［]{1,3})\s*[*_`]{0,3}\s*(${WORDS.joinToString("|")})\s*[*_`]{0,3}\s*[:=：-]\s*""" +
        """((?:[^\[\]()<>{}【】［］\n]|[\[(][^\[\]()\n]{0,30}[\])]){1,60})[\])>}】］]{1,3}\1$LINK[ \t]?""", RegexOption.IGNORE_CASE)
    private val closing = Regex("""[ \t]?[\[<]\s*/\s*(?:${WORDS.joinToString("|")}|$names)\s*[\]>]""", RegexOption.IGNORE_CASE)
    private val unfinished = Regex("""\s*(?:[*_`]{0,3}[\[【［]{1,3}\s*(?:${WORDS.joinToString("|")})\s*[:=：-][^\[\]\n`]{0,45}|(\[{1,3}(?:\s*(?:fac?|${WORDS.joinToString("|")}))?))$""", RegexOption.IGNORE_CASE)

    private fun isMark(open: String, word: String, said: String): Boolean {
        val words = Regex("\\p{L}+").findAll(said).map { it.value }.toList()
        if (words.any { Feeling.meant(it) != null }) return true
        return open.any { it in "[【［" } && (words.size == 1 || word.equals("face", true) && words.size in 1..4)
    }

    /**
     * A text without its marks, for thoughts, other people's messages and what was stored before NOIR knew them. `[ happy]` is a
     * mark too, and if [known] also `[happy]`. Code and links stay as they are.
     */
    fun clean(text: String, known: Boolean = used): String = clean(text, known, finished = true)

    private fun clean(text: String, known: Boolean, finished: Boolean): String {
        if (text.none { it in "[(<{【［" }) return text
        val ended = EndTokens.strip(text)
        var exact = if (!maybe.containsMatchIn(ended)) ended else Filter(null, false).whole(ended)
        for (round in 1..4) {
            val spans = code.findAll(exact).map { it.range }.toList()
            fun Regex.drop(from: String, which: (MatchResult) -> Boolean) = replace(from) { mark ->
                if (spans.any { mark.range.first in it && mark.range.first != it.first } || !which(mark)) mark.value else ""
            }
            val next = loose.drop(exact) { isMark(it.groupValues[2], it.groupValues[3], it.groupValues[4]) }
                .let { left -> if (left == exact) closing.drop(left) { true } else left }
            if (next == exact) break
            exact = next.trimStart()
        }
        if (finished) unfinished.find(exact)?.let { cut ->
            val inCode = exact.lastIndexOf("```", cut.range.first).let { it >= 0 && exact.substring(0, cut.range.first).split("```").size % 2 == 0 }
            if (!inCode && (known || cut.groupValues[1].isEmpty())) exact = exact.substring(0, cut.range.first)
        }
        if (!lone.containsMatchIn(exact)) return exact
        val codes = code.findAll(exact).map { it.range }.toList()
        val out = lone.replace(exact) { mark -> if (!known && mark.groupValues[2].isEmpty() || codes.any { mark.range.first in it }) mark.value else "" }
        return if (out == exact) exact else out.trimStart()
    }

    /** The same for a text that is still being written: what may become a mark is not shown yet. */
    fun cleanTail(text: String): String = clean(text, used, finished = false).replace(begun) { if (it.value.length < 2 || it.groupValues[1].isEmpty() || startsFeeling(it.groupValues[1])) "" else it.value }

    private fun startsFeeling(word: String) = Feeling.names.any { it.startsWith(word, ignoreCase = true) }
    private val begun = Regex("""\[{1,3}(?:f(?:a(?:c(?:e(?::[^\]\n]{0,30})?)?)?)?|\s*(\p{L}{1,14}))?$""", RegexOption.IGNORE_CASE)
    private val runs = mutableStateMapOf<String, List<Mark>>()
    private val order = ArrayDeque<String>()
    private var file: File? = null
    var latest: String? by mutableStateOf(null)
        private set

    /** How the AI felt last in this run. */
    fun of(runId: String?): String? = runId?.let(runs::get)?.lastOrNull()?.feeling

    /** Where in [text] the feelings of this run begin. */
    fun places(runId: String?, text: String): List<Pair<Int, String>> {
        var from = 0
        return runId?.let(runs::get).orEmpty().mapNotNull { mark ->
            val at = if (mark.length == 0) text.length else (from..text.length - mark.length).firstOrNull { text.substring(it, it + mark.length).hashCode() == mark.sum }
            at?.let { from = it; it to mark.feeling }
        }
    }

    private fun set(runId: String, marks: List<Mark>) = synchronized(order) {
        Snapshot.withMutableSnapshot {
            if (marks.isEmpty()) runs.remove(runId) else { runs[runId] = marks; used = true }
            order.remove(runId)
            if (marks.isNotEmpty()) order.addLast(runId)
            while (order.size > REMEMBERED) runs.remove(order.removeFirst())
        }
    }

    /** Reads what was kept, and keeps new ones in [file] from now on. */
    fun open(file: File) {
        val kept = runCatching { Json.decodeFromString<List<Pair<String, List<Mark>>>>(file.readText()) }.getOrDefault(emptyList())
        synchronized(order) { kept.filter { it.first !in runs }.forEach { set(it.first, it.second) } }
        this.file = file
    }

    private fun save() {
        val file = file ?: return
        val kept = synchronized(order) { order.mapNotNull { id -> runs[id]?.let { id to it } } }
        runCatching {
            val next = File(file.path + ".new")
            next.writeText(Json.encodeToString(kept))
            next.renameTo(file)
        }
    }

    /** The AI sees the marks in its earlier answers, just where it wrote them. Without them it would soon stop. */
    fun restore(sent: List<ChatMessage>, knows: Boolean = true): List<ChatMessage> = sent.map { stored ->
        if (stored.participant != Participant.MODEL || stored.text.isBlank()) return@map stored
        val message = clean(stored.text).let { if (it == stored.text) stored else stored.copy(text = it) }
        if (!knows) return@map message
        val places = places(message.runId, message.text).ifEmpty { return@map message }
        message.copy(text = places.foldRight(message.text) { (at, feeling), text -> text.substring(0, at) + "$OPEN $feeling] " + text.substring(at) })
    }

    /**
     * For the answer to one request, which comes in pieces of any size. Without a [runId] the marks only go.
     * An AI that [knows] about its face may also write nothing but the name of a feeling in brackets.
     */
    class Filter(private val runId: String?, private val knows: Boolean = true) {
        private val held = StringBuilder()
        private val end = EndTokens.Tail()
        private val before = runId?.let(runs::get).orEmpty()
        private var marks = before
        /** The letters after the last mark, until there are enough to find it again. */
        private var following: StringBuilder? = null
        private var given = 0
        private var endsInSpace = true
        private var afterMark = false
        /** Stars in front of the last mark. They go if the same ones follow. */
        private var stars = ""
        private var closed = 0
        /** Brackets that were open in front of the last mark, and those of the text itself. */
        private var doubled = 0
        private var depth = 0
        /** Inside of ```, where nothing is a mark. */
        private var inFence = false
        private var ticks = 0
        /** Where marks were, counted in what is given on, and how long they were. */
        private val taken = mutableListOf<Pair<Int, Int>>()

        fun reset() {
            end.reset()
            held.clear(); taken.clear()
            following = null
            marks = before
            runId?.let { set(it, marks) }
            given = 0; endsInSpace = true; afterMark = false
            stars = ""; closed = 0; doubled = 0; depth = 0; inFence = false; ticks = 0
        }

        suspend fun accept(event: StreamEvent, give: suspend (StreamEvent) -> Unit) {
            when (event) {
                is StreamEvent.TextChunk -> end.feed(feed(event.text)).let { if (it.isNotEmpty() || event.text.isEmpty()) give(event.copy(text = it)) }
                is StreamEvent.CitationUpdate -> give(if (taken.isEmpty()) event else event.copy(citation = event.citation.copy(
                    anchors = event.citation.anchors.map { it.copy(startIndex = moved(it.startIndex), endIndex = moved(it.endIndex)) })))
                is StreamEvent.ToolCallUpdate, is StreamEvent.ToolCallRequest, is StreamEvent.ToolCallsRequest, is StreamEvent.ThoughtChunk, is StreamEvent.Error -> {
                    // Thoughts stay as they are: some providers sign them. Their marks are only hidden on the screen.
                    finish(give)
                    give(event)
                }
                is StreamEvent.Retrying -> {
                    if (event.resetCurrentAttempt) reset()
                    give(event)
                }
                else -> give(event)
            }
        }

        /** What looked like the start of a mark and was none. */
        suspend fun finish(give: suspend (StreamEvent) -> Unit) {
            val rest = end.feed(rest()) + end.finish()
            if (rest.isNotEmpty()) give(StreamEvent.TextChunk(rest))
            settle()
        }

        fun whole(text: String): String = feed(text) + rest()

        private fun rest(): String {
            val out = StringBuilder()
            openStars(out)
            if (knows) readAlone(held)?.let(::take)
            openStars(out)
            // The answer ended in the middle of a mark.
            val half = unfinished.matchEntire(held)
            if (half == null || half.groupValues[1].isNotEmpty() && !knows) put(out, held.toString())
            held.clear()
            return out.toString()
        }

        private fun feed(text: String): String {
            val out = StringBuilder()
            for (char in text) {
                if (inFence && held.isEmpty() && stars.isEmpty()) {
                    put(out, char.toString())
                    continue
                }
                if (held.isEmpty() && afterMark && char in CLOSERS && (doubled > 0 || char == ']' && depth <= 0)) {
                    if (doubled > 0) doubled--
                    taken += given to 1
                    continue
                }
                if (stars.isNotEmpty()) {
                    if (char == stars[closed]) {
                        if (++closed == stars.length) { taken += given to 2 * closed; stars = ""; closed = 0 }
                        continue
                    }
                    openStars(out)
                }
                if (held.isNotEmpty() && knows && char != '(') readAlone(held)?.let(::take)
                if (stars.isNotEmpty()) {
                    if (char == stars[0]) {
                        closed = 1
                        if (stars.length == 1) { taken += given to 2; stars = ""; closed = 0 }
                        continue
                    }
                    openStars(out)
                }
                held.append(char)
                val mark = if (char in CLOSERS) read(held) else null
                if (mark != null) take(mark)
                else if (!couldBeMark()) {
                    held.setLength(held.length - 1)
                    put(out, held.toString())
                    held.clear()
                    if (char in OPENERS) held.append(char) else put(out, char.toString())
                }
            }
            return out.toString()
        }

        private fun take(mark: Pair<String, String>) {
            settle()
            if (runId != null) {
                marks = marks + Mark(mark.first)
                set(runId, marks)
                latest = mark.first
                following = StringBuilder()
            }
            taken += given to held.length - mark.second.length
            doubled = held.dropWhile { it in "*_`" }.takeWhile { it in "[(<{【［" }.length - 1
            stars = mark.second
            closed = 0
            held.clear()
            afterMark = true
        }

        /** They did not belong to the mark alone: "**[face: happy] Done!**" */
        private fun openStars(out: StringBuilder) {
            if (stars.isEmpty()) return
            val back = stars + stars.take(closed)
            stars = ""
            closed = 0
            val atSpace = endsInSpace
            put(out, back)
            // The space after the mark still goes.
            endsInSpace = atSpace
            afterMark = true
        }

        private fun settle() {
            val letters = EndTokens.strip(following?.toString() ?: return)
            following = null
            marks = marks.dropLast(1) + marks.last().copy(length = letters.length, sum = letters.hashCode())
            set(runId ?: return, marks)
            save()
        }

        private fun couldBeMark(): Boolean {
            if (held.length > LONGEST || '\n' in held) return false
            val inside = held.dropWhile { it in "*_`" }
            if (held.length - inside.length > 3) return false
            if (inside.isEmpty()) return true
            if (inside.first() !in OPENERS) return false
            if (inside.startsWith("<face>", ignoreCase = true)) return true
            val opened = inside.takeWhile { it in "[(<{【［" }.length
            if (opened > 3) return false
            if (inside.drop(1).any { it in CLOSERS }) return knows && readAlone(held) != null
            val said = inside.drop(opened).trimStart(' ', '*', '_', '`').toString().lowercase()
            if (WORDS.any { word -> word.startsWith(said) || said.startsWith(word) && AFTER_WORD.matches(said.substring(word.length)) }) return true
            return knows && inside.first() in "[【［" && said.takeWhile(Char::isLetter).let { name ->
                opened == 1 && Feeling.names.any { if (name.length == said.length) it.startsWith(name) else it == name }
            }
        }

        /** The mark leaves no gap: a space after it goes if there is one before it, or nothing at all. */
        private fun put(out: StringBuilder, text: String) {
            for (char in text) {
                if (afterMark && endsInSpace && char.isWhitespace()) {
                    taken += given to 1
                    continue
                }
                afterMark = false
                ticks = if (char == '`') ticks + 1 else 0
                if (ticks == 3) inFence = !inFence
                if (char == '[') depth++ else if (char == ']') depth--
                out.append(char)
                given++
                endsInSpace = char.isWhitespace()
                following?.let { if (it.append(char).length == LETTERS) settle() }
            }
        }

        private fun moved(index: Int): Int {
            var at = index
            for ((where, length) in taken) if (at > where) at = maxOf(where, at - length)
            return at
        }
    }

    private val AFTER_WORD = Regex("""[\s*_`]*(?:[:=：-].*)?""")
}
