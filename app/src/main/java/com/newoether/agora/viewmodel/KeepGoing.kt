package com.newoether.agora.viewmodel

import com.newoether.agora.api.GenerationError
import com.newoether.agora.api.LlmProvider
import com.newoether.agora.api.ProviderConfig
import com.newoether.agora.api.StreamEvent
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.Participant
import com.newoether.agora.model.TokenUsage
import com.newoether.agora.util.Constants
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/**
 * Keeps one turn going when the AI stopped too early, without a new message from the user:
 *  - The answer reached the output limit. The AI goes on where it stopped.
 *  - The AI only wrote what it is about to do and called no tool. It is reminded once or twice.
 *  - The AI used tools and then wrote nothing.
 *
 * The extra requests belong to the same answer, so everything after this class sees one stream.
 * One object serves all requests of one turn.
 */
internal class KeepGoing(
    private val models: LlmProvider,
    /** Chooses the model for an extra request. */
    private val beforeRequest: () -> Unit,
    /** False when tool calls are refused, as while a chat is summarized. */
    private val mayRemind: Boolean,
    private val enabled: () -> Boolean = { isOn },
) : LlmProvider by models {
    private enum class Why { LENGTH, THOUGHT, SAID, EMPTY }

    private var cuts = 0
    private var reminders = 0
    private var requests = 0

    override fun generateResponse(messages: List<ChatMessage>, config: ProviderConfig): Flow<StreamEvent> = flow {
        if (!enabled()) {
            emitAll(models.generateResponse(messages, config))
            return@flow
        }
        var path = messages
        val before = StringBuilder()
        var used: TokenUsage? = null
        // After a reminder the answer may be only DONE, which nobody has to see.
        var hold: StringBuilder? = null
        while (true) {
            val part = StringBuilder()
            var thought = false
            var called = false
            val open = mutableSetOf<String>()
            var usage: TokenUsage? = null
            var error: GenerationError? = null
            val gap = if (hold != null && before.isNotBlank()) "\n\n" else ""
            val offset = before.length + gap.length
            models.generateResponse(path, config).collect { event ->
                when (event) {
                    is StreamEvent.TextChunk -> {
                        part.append(event.text)
                        val held = hold
                        if (held == null) emit(event)
                        else {
                            held.append(event.text)
                            if (!DONE.startsWith(held.trim().toString(), ignoreCase = true)) {
                                hold = null
                                emit(StreamEvent.TextChunk(gap + held.trimStart()))
                            }
                        }
                    }
                    is StreamEvent.ThoughtChunk -> { thought = thought || event.thought.isNotBlank(); emit(event) }
                    is StreamEvent.CitationUpdate -> emit(if (offset == 0) event else event.movedBy(offset))
                    is StreamEvent.UsageUpdate -> {
                        usage = event.usage
                        emit(StreamEvent.UsageUpdate(used?.plusRequest(event.usage) ?: event.usage))
                    }
                    is StreamEvent.ToolCallUpdate -> { open += event.streamKey; emit(event) }
                    is StreamEvent.ToolCallRequest -> { called = true; open -= event.streamKey; emit(event) }
                    is StreamEvent.ToolCallsRequest -> {
                        called = true
                        event.calls.forEach { open -= it.streamKey }
                        emit(event)
                    }
                    is StreamEvent.HostedToolCallUpdate -> emit(event)
                    is StreamEvent.Retrying -> {
                        emit(event)
                        if (event.resetCurrentAttempt) {
                            part.clear()
                            open.clear()
                            thought = false
                            called = false
                            if (gap.isNotEmpty()) hold = StringBuilder()
                            // The reset took back the whole answer, but only this part is written again.
                            if (before.isNotEmpty()) emit(StreamEvent.TextChunk(before.toString()))
                        }
                    }
                    is StreamEvent.Error -> error = event.error
                }
            }
            hold?.let { held ->
                if (held.isNotBlank() && !held.trim().toString().equals(DONE, ignoreCase = true)) {
                    emit(StreamEvent.TextChunk(gap + held.trimStart()))
                }
            }
            val wasHeld = hold != null
            hold = null
            val failure = error
            if (failure != null && failure !is GenerationError.OutputTruncated) {
                emit(StreamEvent.Error(failure))
                return@flow
            }
            val visible = withoutThinking(part.toString())
            val why = when {
                failure != null -> {
                    val on = cuts < MAX_CUTS && (visible.isNotBlank() || thought || part.isNotBlank() || open.isNotEmpty() || called)
                    cuts++
                    when {
                        !on -> { emit(StreamEvent.Error(failure)); return@flow }
                        // The unfinished call gets an error as its result, and the AI sends it again in smaller parts.
                        open.isNotEmpty() || called -> return@flow
                        visible.isBlank() -> Why.THOUGHT
                        else -> Why.LENGTH
                    }
                }
                called || open.isNotEmpty() -> { reminders = 0; return@flow }
                !mayRemind || config.tools.isNullOrEmpty() || reminders >= MAX_REMINDERS || wasHeld -> return@flow
                onlyAnnounced(visible) -> Why.SAID
                visible.isBlank() && before.isBlank() && messages.lastOrNull()?.id.orEmpty().startsWith(Constants.RESULT_MSG_PREFIX) -> Why.EMPTY
                else -> return@flow
            }
            if (why == Why.SAID || why == Why.EMPTY) reminders++
            if (failure != null && part.lastIndexOf("<think>") > part.lastIndexOf("</think>")) {
                emit(StreamEvent.TextChunk("</think>\n"))
            }
            if (visible.isNotBlank()) path = path + note(path, Participant.MODEL, visible)
            path = path + note(path, Participant.USER, why.text())
            before.append(gap).append(part)
            used = usage?.let { used?.plusRequest(it) ?: it } ?: used
            hold = StringBuilder().takeIf { why == Why.SAID }
            beforeRequest()
        }
    }

    /** Only for this request. The prefix keeps the user's templates away from it. */
    private fun note(path: List<ChatMessage>, from: Participant, text: String): ChatMessage {
        val last = path.lastOrNull()
        return ChatMessage(
            id = "api_initial_user_going_on_${requests++}",
            parentId = last?.id,
            text = text,
            participant = from,
            timestamp = last?.timestamp?.let { if (it == Long.MAX_VALUE) it else it + 1L } ?: 0L,
        )
    }

    private fun Why.text(): String = when (this) {
        Why.LENGTH -> "[NOIR, not the user: You reached the output limit. Go on exactly where you stopped, in the middle of the word if needed. " +
            "Repeat nothing, and do not mention this.]"
        Why.THOUGHT -> "[NOIR, not the user: You reached the output limit while you were still thinking. " +
            "Think only briefly now, and write the answer or call the tool.]"
        Why.SAID -> "[NOIR, not the user: Your turn is about to end because you called no tool, but you wrote that you would go on. " +
            "Do it now by calling the tool. If nothing is left to do, or you need the user first, answer only $DONE.]"
        Why.EMPTY -> "[NOIR, not the user: You ended your turn without writing an answer. Go on with the work if something is left, " +
            "or write the answer now.]"
    }

    companion object {
        /** The user's switch, kept up to date by the app. */
        @Volatile var isOn: Boolean = true

        internal const val MAX_CUTS = 12
        internal const val MAX_REMINDERS = 2
        private const val DONE = "[done]"

        private fun StreamEvent.CitationUpdate.movedBy(offset: Int) = copy(
            citation = citation.copy(
                anchors = citation.anchors.map { it.copy(startIndex = it.startIndex + offset, endIndex = it.endIndex + offset) },
            ),
        )

        private fun withoutThinking(text: String): String = when {
            text.lastIndexOf("<think>") > text.lastIndexOf("</think>") -> text.substring(0, text.lastIndexOf("<think>"))
            "</think>" in text -> text.substringAfterLast("</think>")
            else -> text
        }

        private val GOES_ON = Regex(
            "^\\W*(?:(?:ok(?:ay)?|now|next|first|then|alright|great|perfect|good|right|so|and|also|but)\\b[\\s,:;.!-]*)*" +
                "(?:let me\\b(?! know)|let['\u2019]s\\b|i['\u2019]ll\\b|i will\\b|i['\u2019]m (?:now )?going to\\b|i am (?:now )?going to\\b" +
                "|i(?:['\u2019]m| am) (?:now )?(?:checking|running|starting|looking|reading|creating|writing|updating|fixing)\\b" +
                "|time to\\b|moving on\\b|proceeding\\b|continuing\\b" +
                "|(?:jetzt |nun |als n\u00e4chstes )?(?:ich werde|werde ich|lass mich|ich (?:pr\u00fcfe|schaue|starte|mache|lese|schreibe))\\b" +
                "|(?:ahora )?(?:voy a|d\u00e9jame|vamos a)\\b|(?:maintenant,? )?(?:je vais|laisse[zs]?-moi)\\b" +
                "|(?:agora )?(?:vou|deixe?-me|deixa eu)\\b|(?:adesso |ora )?(?:vado a|lasciami|procedo)\\b)",
            RegexOption.IGNORE_CASE,
        )
        private val WAITS = Regex(
            "\\?|\\b(?:if you|when you|once you|whenever|as soon as you|after you|unless|let me know|tell me" +
                "|your (?:reply|answer|go|ok|approval|call)|wait(?:ing)? (?:for|until)|be here|remember" +
                "|keep (?:that|this|it) in mind|wenn du|sobald du|falls|sag (?:mir )?bescheid" +
                "|si (?:quieres|me|tu|vous)|cuando|quand|quando|se (?:quiser|vuoi))\\b",
            RegexOption.IGNORE_CASE,
        )
        private val LAST_BLOCK = Regex("\\n\\s*\\n|\\n(?=\\s*(?:[-*\u2022#]|\\d+[.)]))")
        private val SENTENCES = Regex("(?<=[.!?\u3002\uff01\uff1f])\\s+")
        private val CALL_AS_TEXT = Regex("<\\W{0,3}(?:tool_call|function|invoke|DSML)|\\{\\s*\"name\"\\s*:", RegexOption.IGNORE_CASE)

        /** True if [text] ends with something the AI is about to do. The same rules as on the NOIR server. */
        internal fun onlyAnnounced(text: String): Boolean {
            val said = text.trimEnd()
            if (said.isEmpty() || said.endsWith("```") || CALL_AS_TEXT.containsMatchIn(said)) return false
            val last = said.split(LAST_BLOCK).last().trim()
            val sentence = last.split(SENTENCES).last().trim(' ', '*', '_', '`')
            if (WAITS.containsMatchIn(sentence)) return false
            return listOf(":", "\uff1a", "\u2026", "...").any(sentence::endsWith) || GOES_ON.containsMatchIn(sentence)
        }
    }
}
