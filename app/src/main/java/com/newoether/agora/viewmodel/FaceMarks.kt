package com.newoether.agora.viewmodel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import com.newoether.agora.api.StreamEvent
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.Participant
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * The AI writes how it feels into its answer as a mark, `[face: happy]`. This takes the marks out before anything stores,
 * shows or speaks the text, and remembers for the face where they were. No text is kept for that, only how the letters
 * after a mark add up.
 */
internal object FaceMarks {
    @Serializable
    data class Mark(val feeling: String, val length: Int = 0, val sum: Int = 0)

    const val OPEN = "[face:"
    private const val LONGEST = 40
    private const val REMEMBERED = 1_000
    private const val LETTERS = 12
    private val whole = Regex("""\[face:\s*([\p{L}_ -]{1,30})]\s?""", RegexOption.IGNORE_CASE)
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
            if (marks.isEmpty()) runs.remove(runId) else runs[runId] = marks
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
    fun restore(messages: List<ChatMessage>): List<ChatMessage> = messages.map { message ->
        if (message.participant != Participant.MODEL || message.text.isBlank()) return@map message
        val places = places(message.runId, message.text).ifEmpty { return@map message }
        message.copy(text = places.foldRight(message.text) { (at, feeling), text -> text.substring(0, at) + "$OPEN $feeling] " + text.substring(at) })
    }

    /** For the answer to one request, which comes in pieces of any size. */
    class Filter(private val runId: String) {
        private val held = StringBuilder()
        private val before = runs[runId].orEmpty()
        private var marks = before
        /** The letters after the last mark, until there are enough to find it again. */
        private var following: StringBuilder? = null
        private var given = 0
        private var endsInSpace = true
        private var afterMark = false
        /** Where marks were, counted in what is given on, and how long they were. */
        private val taken = mutableListOf<Pair<Int, Int>>()

        fun reset() {
            held.clear(); taken.clear()
            following = null
            marks = before
            set(runId, marks)
            given = 0; endsInSpace = true; afterMark = false
        }

        suspend fun accept(event: StreamEvent, give: suspend (StreamEvent) -> Unit) {
            when (event) {
                is StreamEvent.TextChunk -> feed(event.text).let { if (it.isNotEmpty() || event.text.isEmpty()) give(event.copy(text = it)) }
                is StreamEvent.CitationUpdate -> give(if (taken.isEmpty()) event else event.copy(citation = event.citation.copy(
                    anchors = event.citation.anchors.map { it.copy(startIndex = moved(it.startIndex), endIndex = moved(it.endIndex)) })))
                is StreamEvent.ToolCallUpdate, is StreamEvent.ToolCallRequest, is StreamEvent.ToolCallsRequest, is StreamEvent.ThoughtChunk, is StreamEvent.Error -> {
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
            if (held.isEmpty()) return settle()
            val rest = StringBuilder().also { put(it, held.toString()) }
            held.clear()
            if (rest.isNotEmpty()) give(StreamEvent.TextChunk(rest.toString()))
            settle()
        }

        private fun feed(text: String): String {
            val out = StringBuilder()
            for (char in text) {
                if (held.isEmpty() && char != '[') {
                    put(out, char.toString())
                    continue
                }
                if (char == '[' && held.isNotEmpty()) {
                    put(out, held.toString())
                    held.clear()
                }
                held.append(char)
                val mark = if (char == ']') whole.matchEntire(held) else null
                if (mark != null) {
                    settle()
                    val feeling = mark.groupValues[1].trim().lowercase()
                    marks = marks + Mark(feeling)
                    set(runId, marks)
                    latest = feeling
                    following = StringBuilder()
                    taken += given to held.length
                    held.clear()
                    afterMark = true
                } else if (!couldBeMark()) {
                    put(out, held.toString())
                    held.clear()
                }
            }
            return out.toString()
        }

        private fun settle() {
            val letters = following?.toString() ?: return
            following = null
            marks = marks.dropLast(1) + marks.last().copy(length = letters.length, sum = letters.hashCode())
            set(runId, marks)
            save()
        }

        private fun couldBeMark(): Boolean = held.length <= LONGEST && !held.endsWith("]") && !held.contains('\n') &&
            (OPEN.startsWith(held, ignoreCase = true) || held.startsWith(OPEN, ignoreCase = true))

        /** The mark leaves no gap: a space after it goes if there is one before it, or nothing at all. */
        private fun put(out: StringBuilder, text: String) {
            for (char in text) {
                if (afterMark && endsInSpace && char.isWhitespace()) {
                    taken += given to 1
                    continue
                }
                afterMark = false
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
}
