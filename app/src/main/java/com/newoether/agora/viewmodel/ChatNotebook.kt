package com.newoether.agora.viewmodel

import com.newoether.agora.data.NotebookSettings
import com.newoether.agora.data.NotebookStore
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.data.repository.toolRoundReferenceIds
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.MessageStatus
import com.newoether.agora.util.Constants
import java.util.UUID

/** Something that must last while the text around it is summed up. [byUser] lines are never dropped or marked as outdated by a model. */
internal data class NotebookLine(val id: String, val kind: String, val text: String, val byUser: Boolean = false) {
    override fun toString() = "- [$id${if (byUser) " user" else ""}] $kind: $text"
}

/**
 * A summary of a summary slowly forgets. So the model that compacts also writes down, line by line, what must last.
 * The lines live in the compacted message itself: every branch has its own, and backups and sync have them too.
 * The next compaction copies them and only adds lines or removes what is no longer true.
 */
internal object ChatNotebook {
    val KINDS = listOf("fact", "decision", "person", "file", "task")
    const val MARK = "=== NOTEBOOK ==="
    const val HEAD = "--- Notebook of this chat (kept word for word) ---"
    const val CALLS = "--- Tools used in the part that was summed up ---"
    const val RECENT = "--- Recent messages (verbatim) ---"
    const val TEXT_CHARS = 400
    private const val HINT = "(Nothing is lost: the tool look_back opens the notebook, every tool call, earlier thinking and the original messages of this chat.)"

    /** Goes to the model after the ordinary request for the summary. */
    const val ASK = "\n\nAfter the handoff, write a line with exactly\n$MARK\n" +
        "and below it one line for everything that must still be known word for word much later, in the form\n- kind: text\n" +
        "The kinds are fact, decision, person, file and task (a task that is still open). Give exact names, values, paths and dates, at most 300 " +
        "characters a line, and only what is not in the notebook yet. Lines that are already in the notebook stay without you repeating them, there or in the handoff. " +
        "If one of them is no longer true, or a task is done, write\n- gone [id]\nwith the id of that line. Write nothing below these lines. At most 40 lines."

    private val kept = Regex("""^- \[([0-9a-f]{6})( user)?] (fact|decision|person|file|task): (.+)$""")
    private val written = Regex("""^\s*[-*]\s*(fact|decision|person|file|task|gone|done)\b\s*(?:#\d+)?\s*(?:\[([0-9a-f]{6})(?: user)?])?\s*:?\s*(.*)$""", RegexOption.IGNORE_CASE)

    fun newId(): String = UUID.randomUUID().toString().take(6)

    /** The part of a compacted message that its model wrote and the user can see as the summary. */
    fun summary(text: String): String = text.substringBefore("\n\n$RECENT").substringBefore("\n\n$HEAD").substringBefore("\n\n$CALLS").trim()

    fun read(text: String): List<NotebookLine> = text.substringBefore("\n\n$RECENT").substringAfter("$HEAD\n", "").substringBefore("\n\n---").lines()
        .mapNotNull { line -> kept.matchEntire(line.trim())?.destructured?.let { (id, user, kind, what) -> NotebookLine(id, kind, what, user.isNotEmpty()) } }

    /** Puts [lines] in place of those in [text], and leaves everything else as it is. */
    fun write(text: String, lines: List<NotebookLine>): String {
        val end = text.indexOf("\n\n$RECENT").let { if (it < 0) text.length else it }
        val front = text.substring(0, end)
        val at = front.indexOf("\n\n$HEAD")
        val after = front.indexOf("\n\n---", if (at < 0) 0 else at + HEAD.length).let { if (it < 0) front.length else it }
        val before = if (at < 0) front.substring(0, after) else front.substring(0, at)
        return before + section(lines) + front.substring(after) + text.substring(end)
    }

    private fun section(lines: List<NotebookLine>) = if (lines.isEmpty()) "" else "\n\n$HEAD\n" + lines.joinToString("\n")

    fun clean(text: String) = text.split(Regex("\\s+")).joinToString(" ").trim().take(TEXT_CHARS)

    /** Summary and lines of what the model wrote. */
    fun split(answer: String): Pair<String, List<String>> {
        val at = answer.lastIndexOf(MARK)
        return if (at < 0) answer to emptyList() else answer.substring(0, at).trimEnd() to answer.substring(at + MARK.length).lines()
    }

    fun merge(old: List<NotebookLine>, written: List<String>, id: () -> String = ::newId): List<NotebookLine> {
        val lines = old.toMutableList()
        for (raw in written.take(120)) {
            val (kind, known, text) = this.written.matchEntire(raw)?.destructured ?: continue
            if (kind.lowercase() == "gone" || kind.lowercase() == "done") {
                if (known.isNotEmpty()) lines.removeAll { it.id == known && !it.byUser }
                continue
            }
            val what = clean(text)
            if (what.isNotEmpty() && lines.none { it.kind == kind.lowercase() && it.text.equals(what, true) }) lines += NotebookLine(id(), kind.lowercase(), what)
        }
        return lines
    }

    /** The newest lines that fit, and always those of the user. */
    private fun fitting(lines: List<NotebookLine>, chars: Int): List<NotebookLine> {
        var room = chars - lines.filter { it.byUser }.sumOf { it.toString().length + 1 }
        val stays = lines.asReversed().filterTo(mutableSetOf()) { line -> line.byUser || (line.toString().length + 1).let { room -= it; room >= 0 } }
        return lines.filter { it in stays }
    }

    fun short(text: String?, chars: Int): String = text.orEmpty().split(Regex("\\s+")).joinToString(" ").trim().let { if (it.length <= chars) it else it.take(chars - 1).trimEnd() + "…" }

    fun calls(messages: List<ChatMessage>): List<String> = messages.flatMap { it.segments.orEmpty() }.filter { it.type == "tool" }
        .map { "- ${it.toolName ?: "tool"} ${short(it.toolArgs, 120)} → ${short(it.toolResult, 100)}" }

    /**
     * What is stored after a compaction. [windowTokens] keeps it small for models with a small window:
     * notebook and tools together take at most about a sixth of it.
     */
    fun compacted(answer: String, old: List<NotebookLine>, used: List<ChatMessage>, settings: NotebookSettings, windowTokens: Int, id: () -> String = ::newId): String {
        val (summary, written) = split(answer)
        val budget = (windowTokens / 2).coerceIn(1_000, 16_000)
        val lines = fitting(merge(old, written, id), budget)
        var room = budget / 3
        val calls = calls(used).takeLast(settings.tools).asReversed().takeWhile { line -> (line.length + 1).let { room -= it; room >= 0 } }.asReversed()
        return summary + section(lines) + (if (calls.isEmpty()) "" else "\n\n$CALLS\n" + calls.joinToString("\n")) + "\n$HINT"
    }
}

/** The messages of the branch that is open, with everything that was compacted. */
internal class ChatPast(private val conversations: ConversationRepository) {
    /** [upTo] and everything before it, but only back to the compaction before if [sinceCompact]. */
    suspend fun messages(conversationId: String, upTo: String? = null, sinceCompact: Boolean = false): List<ChatMessage> = conversations.withReadSnapshot { reader ->
        val topology = reader.getProviderContextTopologySnapshot(conversationId) ?: return@withReadSnapshot emptyList()
        var order = selectedVisibleContextMessageIds(topology)
        if (upTo != null) order = order.take(order.indexOf(upTo) + 1)
        val first = if (sinceCompact) order.indexOfLast { it.startsWith(Constants.COMPACT_MSG_PREFIX) }.coerceAtLeast(0) else 0
        val rows = order.drop(first).chunked(500).flatMap { reader.getMessagesByIds(it) }.associateBy { it.id }
        // The calls of tools are stored once, in the rows of their round.
        val rounds = rows.values.flatMap { row -> runCatching { row.toolRoundReferenceIds() }.getOrDefault(emptyList()) }.distinct()
            .chunked(500).flatMap { reader.getMessagesByIds(it) }.groupBy { it.runId }
        order.drop(first).mapNotNull { id -> rows[id]?.let { row -> row.toUiChatMessage(rounds[row.runId].orEmpty()) { text -> text } } }
    }

    suspend fun wasCompacted(conversationId: String): Boolean =
        conversations.getMessageTopologySnapshot(conversationId).any { it.id.startsWith(Constants.COMPACT_MSG_PREFIX) && it.status == MessageStatus.SUCCESS }
}

/** The settings for the tool, or null while nothing was compacted: then it has nothing to open. */
internal suspend fun lookBack(store: NotebookStore, conversations: ConversationRepository, conversationId: String?): NotebookSettings? =
    conversationId?.takeIf { it.isNotBlank() }?.let { id -> store.of(id).takeIf { (it.on && ChatPast(conversations).wasCompacted(id)) || it.shortenResults } }
