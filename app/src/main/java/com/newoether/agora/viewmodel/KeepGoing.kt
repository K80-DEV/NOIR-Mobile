package com.newoether.agora.viewmodel

import com.newoether.agora.api.GenerationError
import com.newoether.agora.api.LlmProvider
import com.newoether.agora.api.ProviderConfig
import com.newoether.agora.api.StreamEvent
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.Participant
import com.newoether.agora.model.TokenUsage
import com.newoether.agora.util.Constants
import com.newoether.agora.viewmodel.work.HarnessPart
import com.newoether.agora.viewmodel.work.WorkRules
import com.newoether.agora.viewmodel.work.WorkWatch
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow

/**
 * Keeps one turn going when the AI stopped too early, without a new message from the user:
 *  - The answer reached the output limit. The AI goes on where it stopped.
 *  - The AI only wrote what it is about to do and called no tool. It is reminded once. If it then only repeats itself, nobody sees that.
 *    "I'll get the blankets" in a friendly chat sounds the same as work. So where nothing is being worked on, it has to be clearly work,
 *    and what the AI answers to the reminder is seen only if it then really calls a tool.
 *  - The AI used tools and then wrote nothing, or only thought.
 *  - The AI says that it stops because its output or its space is used up. There is no such end here, so it is told to go on.
 *  - It changed files and nothing has checked that, or somebody else found a fault in it (see [WorkWatch]). Its answer was complete
 *    then, and it stays the answer: of everything that comes later in this turn, only what is new is shown.
 *
 * There is no limit for how often this happens, as long as something new comes out.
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
    /** The checks on the work of this turn. */
    private val work: WorkWatch? = null,
    /** A request that is not part of the chat. It gets a request of its own, which [models] would not do. */
    private val aside: ((List<ChatMessage>, (ProviderConfig) -> ProviderConfig) -> Flow<StreamEvent>)? = null,
    private val enabled: () -> Boolean = { isOn },
) : LlmProvider by models {
    private enum class Why { LENGTH, THOUGHT, SAID, ROOM, EMPTY, WORK }

    /** Requests in a row that reached the limit without getting any further. */
    private var cuts = 0
    private var reminders = 0
    private var requests = 0
    /** An answer that was complete before the AI was asked for a check. The tools it then uses come in requests of their own. */
    private var answered = ""

    override fun generateResponse(messages: List<ChatMessage>, config: ProviderConfig): Flow<StreamEvent> = flow {
        val mayGoOn = enabled()
        if (!mayGoOn && work == null) {
            emitAll(models.generateResponse(messages, config))
            return@flow
        }
        var path = messages
        val before = StringBuilder()
        var used: TokenUsage? = null
        var cut: GenerationError = GenerationError.OutputTruncated(models.name, "length")
        // What is written after a reminder, until it is clear that it says something new.
        var hold: StringBuilder? = null
        // After this reminder a tool call is what counts. Another answer would only be a second one.
        var onlyCalls = false
        // After the output limit some models begin their whole answer anew.
        var mayStartOver = false
        val working = messages.lastOrNull().belongsToWork()
        val earlier = answered
        if (answered.isNotEmpty()) {
            path = path + note(path, Participant.MODEL, answered)
            path = path + note(path, Participant.USER, ALREADY)
            hold = StringBuilder()
        }
        while (true) {
            val part = StringBuilder()
            var thought = false
            var called = false
            val open = mutableSetOf<String>()
            var usage: TokenUsage? = null
            var error: GenerationError? = null
            val gap = if (hold != null && !mayStartOver && (before.isNotBlank() || answered.isNotEmpty())) "\n\n" else ""
            val offset = before.length + gap.length
            var again = false
            /** Shows what was held back, unless it is only [DONE] or the same answer once more. */
            suspend fun letOut() {
                val held = hold ?: return
                hold = null
                if (answered.isNotEmpty()) {
                    val known = answered + before
                    val rest = if (onlyCalls) "" else WorkRules.onlyNew(withoutThinking(held.toString())) { saysAgain(known, it) }
                    part.clear()
                    part.append(rest)
                    again = rest.isEmpty()
                    if (!again) emit(StreamEvent.TextChunk(gap + rest))
                    return
                }
                if (mayStartOver) {
                    if (!startsOver(before.toString(), held.toString())) return emit(StreamEvent.TextChunk(held.toString()))
                    // Only what comes after the place where the limit was is new.
                    val rest = held.toString().substringAfter(before.takeLast(PIECE).toString(), "")
                    part.clear()
                    part.append(rest)
                    again = rest.isEmpty()
                    if (!again) emit(StreamEvent.TextChunk(rest))
                    return
                }
                again = onlyCalls || saysAgain(before.toString(), withoutThinking(held.toString()))
                if (!again) emit(StreamEvent.TextChunk(gap + held.trimStart()))
            }
            models.generateResponse(path, config.roomier()).collect { event ->
                when (event) {
                    is StreamEvent.TextChunk -> {
                        part.append(event.text)
                        val held = hold
                        if (held == null) emit(event)
                        else {
                            held.append(event.text)
                            if (!onlyCalls && answered.isEmpty() && held.length > HELD_MOST &&
                                !(if (mayStartOver) startsOver(before.toString(), held.toString()) else saysAgain(before.toString(), withoutThinking(held.toString())))
                            ) letOut()
                        }
                    }
                    is StreamEvent.ThoughtChunk -> { thought = thought || event.thought.isNotBlank(); emit(if (hold == null || mayStartOver) event else event.copy(title = LOOSE_ENDS)) }
                    is StreamEvent.CitationUpdate -> emit(
                        when {
                            // Nobody knows where in the text it belongs once a part of the text is left out.
                            answered.isNotEmpty() -> event.copy(citation = event.citation.copy(anchors = emptyList()))
                            offset == 0 -> event
                            else -> event.movedBy(offset)
                        },
                    )
                    is StreamEvent.UsageUpdate -> {
                        usage = event.usage
                        emit(StreamEvent.UsageUpdate(used?.plusRequest(event.usage) ?: event.usage))
                    }
                    is StreamEvent.ToolCallUpdate -> { onlyCalls = false; letOut(); open += event.streamKey; emit(event) }
                    is StreamEvent.ToolCallRequest -> { onlyCalls = false; letOut(); called = true; open -= event.streamKey; emit(event) }
                    is StreamEvent.ToolCallsRequest -> {
                        onlyCalls = false
                        letOut()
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
                            if (gap.isNotEmpty() || mayStartOver) hold = StringBuilder()
                            // The reset took back the whole answer, but only this part is written again.
                            if (before.isNotEmpty()) emit(StreamEvent.TextChunk(before.toString()))
                        }
                    }
                    is StreamEvent.Error -> error = event.error
                }
            }
            letOut()
            val failure = error
            // It thought until its turn was over. Nobody would be there to press Retry in a task.
            val onlyThought = mayGoOn && mayRemind && thought && !called && open.isEmpty() && cuts < MAX_CUTS / 3 &&
                failure is GenerationError.Api && failure.type == "empty_answer"
            // The answer was there before the check, so a check that fails takes nothing away from it.
            if (failure != null && answered.isNotEmpty() && !called && open.isEmpty() && (again || failure !is GenerationError.OutputTruncated)) return@flow
            if (failure != null && failure !is GenerationError.OutputTruncated && !onlyThought) {
                emit(StreamEvent.Error(failure))
                return@flow
            }
            val repeated = again && !called && open.isEmpty()
            if (repeated) {
                if (mayStartOver) emit(StreamEvent.Error(cut))
                if (mayStartOver || failure != null) return@flow
                part.clear()
            }
            val visible = withoutThinking(part.toString())
            var why = when {
                repeated -> null
                failure != null -> {
                    val on = mayGoOn && cuts < MAX_CUTS && (visible.isNotBlank() || thought || part.isNotBlank() || open.isNotEmpty() || called)
                    cuts = when {
                        open.isNotEmpty() || called || visible.length < PROGRESS -> cuts + 1
                        repeats(before.toString(), visible) -> cuts + MAX_CUTS / 3
                        else -> 0
                    }
                    when {
                        !on -> { emit(StreamEvent.Error(failure)); return@flow }
                        // The unfinished call gets an error as its result, and the AI sends it again in smaller parts.
                        open.isNotEmpty() || called -> return@flow
                        onlyThought -> Why.EMPTY
                        visible.isBlank() -> Why.THOUGHT
                        else -> Why.LENGTH
                    }
                }
                called || open.isNotEmpty() -> { reminders = 0; cuts = 0; return@flow }
                !mayGoOn || !mayRemind || !HarnessPart.REMIND.isOn || config.tools.isNullOrEmpty() || reminders >= MAX_REMINDERS -> null
                onlyAnnounced(visible, working) -> Why.SAID
                endsForRoom(visible, working) -> Why.ROOM
                visible.isBlank() && before.isBlank() && messages.lastOrNull()?.id.orEmpty().startsWith(Constants.RESULT_MSG_PREFIX) -> Why.EMPTY
                else -> null
            }
            var asks: String? = null
            if (why == null) {
                // It wants to end. Only now is it clear what was never checked.
                val checks = work ?: return@flow
                asks = checks.finish()
                if (asks == null) {
                    val look = checks.review(messages, earlier + before + visible) ?: return@flow
                    val (said, cost) = secondLook(look, config)
                    used = listOfNotNull(used, usage, cost).reduceOrNull { all, one -> all.plusRequest(one) }
                    usage = null
                    used?.let { emit(StreamEvent.UsageUpdate(it)) }
                    asks = checks.findings(said) ?: return@flow
                }
                why = Why.WORK
            }
            if (why == Why.SAID || why == Why.ROOM || why == Why.EMPTY && failure == null) reminders++
            if (failure != null && part.lastIndexOf("<think>") > part.lastIndexOf("</think>")) {
                emit(StreamEvent.TextChunk("</think>\n"))
            }
            if (visible.isNotBlank()) path = path + note(path, Participant.MODEL, visible)
            path = path + note(path, Participant.USER, asks ?: why.text())
            if (part.isNotEmpty()) before.append(gap).append(part)
            if (why == Why.WORK) {
                answered = (earlier + "\n\n" + before).trim().ifEmpty { NOTHING }
            }
            used = usage?.let { used?.plusRequest(it) ?: it } ?: used
            mayStartOver = why == Why.LENGTH && !working && answered.isEmpty()
            if (failure != null) cut = failure
            hold = StringBuilder().takeIf { why == Why.SAID || why == Why.ROOM || mayStartOver || answered.isNotEmpty() }
            onlyCalls = when (why) {
                Why.SAID -> !working && !promisesText(visible)
                Why.ROOM -> !endsForRoom(visible, working = false)
                else -> false
            }
            beforeRequest()
        }
    }

    /** What somebody says who did not do the work, and what it cost. Whatever goes wrong here ends only the second look. */
    private suspend fun FlowCollector<StreamEvent>.secondLook(messages: List<ChatMessage>, config: ProviderConfig): Pair<String, TokenUsage?> {
        val said = StringBuilder()
        var cost: TokenUsage? = null
        var failed = false
        val request = aside?.invoke(messages, WorkWatch::asReviewer) ?: models.generateResponse(messages, WorkWatch.asReviewer(config))
        request.catch { failed = true }.collect { event ->
            when (event) {
                is StreamEvent.TextChunk -> said.append(event.text)
                is StreamEvent.ThoughtChunk -> emit(StreamEvent.ThoughtChunk(event.thought, LOOSE_ENDS))
                is StreamEvent.UsageUpdate -> cost = event.usage
                is StreamEvent.Retrying -> if (event.resetCurrentAttempt) said.clear()
                is StreamEvent.Error -> failed = true
                else -> Unit
            }
        }
        return (if (failed) "" else withoutThinking(said.toString())) to cost
    }

    /** If the AI gets nowhere within its limit, the user's own limit is left away, and then it thinks less. */
    private fun ProviderConfig.roomier(): ProviderConfig = when {
        cuts < 2 -> this
        cuts < 4 -> copy(maxTokens = null)
        else -> copy(maxTokens = null, thinkingLevel = "low", thinkingBudgetTokens = minOf(thinkingBudgetTokens, 2048))
    }

    /** A task, a loop, or an answer in which tools have run. In any other chat the user is there and simply talks. */
    private fun ChatMessage?.belongsToWork() = this != null &&
        (source != null || id.startsWith(Constants.RESULT_MSG_PREFIX) || id.startsWith(Constants.COMPACT_MSG_PREFIX))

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
        Why.ROOM -> "[NOIR, not the user: You wrote that you stop because of a limit. There is no limit for the whole work: " +
            "when an answer gets too long, NOIR lets you go on by itself, and old parts of the chat are summarized. " +
            "So go on now by calling the next tool, until everything is finished. If nothing is left to do, or you need the user first, answer only $DONE.]"
        Why.EMPTY -> "[NOIR, not the user: You ended your turn without writing an answer. Go on with the work if something is left, " +
            "or write the answer now.]"
        Why.WORK -> "" // has a text of its own
    }

    companion object {
        /** The user's switch, kept up to date by the app. */
        @Volatile var isOn: Boolean = true

        /** In place of a title: what the AI thinks about the reminder. It gets a card with a name of its own. */
        internal const val LOOSE_ENDS = "noir:loose_ends"

        internal const val MAX_CUTS = 12
        /** Characters. Less than this is not worth a request of its own. */
        private const val PROGRESS = 200
        internal const val MAX_REMINDERS = 1
        private const val HELD_MOST = 240
        private const val DONE = "[done]"
        /** Stands for an answer without any text. */
        private const val NOTHING = "(no answer yet)"
        private const val ALREADY = "[NOIR, not the user: The user already sees what you wrote above. Go on with what is open. When you are through with it, " +
            "add only what is new since then, in one or two sentences, or answer only $DONE if nothing is.]"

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

        // What it is about to do has to be work, and the verb has to be right there. "I'll be right here", "Let's do it!" or "I'll keep a
        // seat warm for the build" ends an answer like any other sentence.
        private val GOES_ON = Regex(
            "^\\W*(?:(?:ok(?:ay)?|now|next|first|then|alright|great|perfect|good|right|so|and|also|but)\\b[\\s,:;.!-]*)*(?:" +
                "(?:let me|let['\u2019]s|i['\u2019]ll|i will|time to|(?:i['\u2019]m|i am) (?:now )?going to)(?:\\s+(?:now|just|also|first|then|next|quickly|quick|actually|carefully|go (?:ahead and|and)|start by|try to|(?:take|have|do|run) an?(?:other)?|closer|second|full|fresh))*\\s+" +
                "(?:check|look(?! (?:forward|after))|inspect|examin|investigat|analy[sz]|review|verif|test|run\\b|start|launch|search|find\\b|fetch|download|upload|install|read\\b|open|creat|write|updat|fix|edit|chang|add\\b|remov|delet|move\\b|cop(?:y|ie)|renam|build|compil|deploy|configur|set up|continu|proceed|pull|grab|query|list\\b|scan|sort|convert|generat|calculat|send|save\\b|call the|use the|go (?:through|over)|dig|gather|try|get (?:started|that|the|it|on it)|do (?:that|this|it) (?:now|next|first))" +
                "|(?:i['\u2019]m|i am) (?:now )?(?:checking|running|starting|looking(?! (?:forward|after))|reading|creating|writing|updating|fixing)\\b|moving on\\b|proceeding\\b|continuing\\b)",
            RegexOption.IGNORE_CASE,
        )
        private val GOES_ON_OTHER = Regex(
            "^\\W*(?:(?:ok(?:ay)?|now|next|first|then|alright|great|perfect|good|right|so|and|also|but)\\b[\\s,:;.!-]*)*(?:(?:jetzt |nun |als n\u00e4chstes )?(?:ich werde|werde ich|lass mich|ich (?:pr\u00fcfe|schaue|starte|mache|lese|schreibe))\\b" +
                "|(?:ahora )?(?:voy a|d\u00e9jame|vamos a)\\b|(?:maintenant,? )?(?:je vais|laisse[zs]?-moi)\\b|(?:agora )?(?:vou|deixe?-me|deixa eu)\\b|(?:adesso |ora )?(?:vado a|lasciami|procedo)\\b)",
            RegexOption.IGNORE_CASE,
        )
        // In these languages the verb can come at the end.
        private val WORK_OTHER = Regex(
            "\\b(?:pr\u00fcf|schau|les[et]|lies|schreib|such|\u00f6ffn|\u00e4nder|erstell|behe|install|f\u00fchr|mache? (?:das|es|mich|weiter)|seh" +
                "|revis|busc|le(?:er|o)\\b|escrib|abr|cre[ao]|corr|ejecut|empez|comprob|mir[ao]" +
                "|v\u00e9rif|regard|cherch|lire|\u00e9cri|ouvr|cr\u00e9|lanc|ex\u00e9cut|commenc" +
                "|verific|procur|l(?:er|endo)\\b|escrev|execut|come\u00e7|controll|cerc|legg|scriv|apr[io]|esegu|inizi)",
            RegexOption.IGNORE_CASE,
        )
        // Where nothing is being worked on. "I'll get the blankets" or "I'll check on you later" is no work.
        private val CLEAR_WORK = Regex(
            "\\b(?:check|inspect|examin|investigat|analy[sz]|review|verif|test|run(?:ning)? (?:the|a|an|it|that|this|these|those|some|all)\\b|search|look|fetch|download|upload|install|updat|fix|edit|delet|renam|build|compil|deploy|configur|set up|continu|proceed|query|scan|convert|calculat|moving on|get started|start (?:with|by)|write|writing|draft|creat|generat|call the|use the)",
            RegexOption.IGNORE_CASE,
        )
        private val TO_SOMEBODY = Regex("\\b(?:check|look|test|fix|build|writ|draft|creat|updat|review|search)\\w*(?:\\s+(?:at|on|in on|after|to))?\\s+(?:you|us|me|him|her)\\b(?!r)", RegexOption.IGNORE_CASE)
        private val TO_SOMEBODY_OTHER = Regex("\\b(?:dir|dich|euch|uns|te|ti|vous|toi|voc[\\u00ea]|nos|tu)\\b", RegexOption.IGNORE_CASE)
        /** For these, the text itself can be what is still missing. */
        private val WRITES = Regex("\\b(?:write|writing|draft|creat|generat|continu|proceed|moving on|calculat|convert|schreib|erstell|mache? weiter|escrib|\\u00e9cri|escrev|scriv)", RegexOption.IGNORE_CASE)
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

        private fun lastSentence(text: String) =
            text.trimEnd().split(LAST_BLOCK).last().trim().split(SENTENCES).last().trim(' ', '*', '_', '`')

        private fun hasColon(sentence: String) = sentence.endsWith(":") || sentence.endsWith("\uff1a")

        /**
         * True if [text] ends with something the AI is about to do. Where nothing is being worked on, it has to be clearly work.
         * The same rules as on the NOIR server.
         */
        internal fun onlyAnnounced(text: String, working: Boolean = true): Boolean {
            val said = text.trimEnd()
            if (said.isEmpty() || said.endsWith("```") || CALL_AS_TEXT.containsMatchIn(said)) return false
            val sentence = lastSentence(said)
            if (WAITS.containsMatchIn(sentence)) return false
            return hasColon(sentence) ||
                GOES_ON.containsMatchIn(sentence) && (working || CLEAR_WORK.containsMatchIn(sentence) && !TO_SOMEBODY.containsMatchIn(sentence)) ||
                GOES_ON_OTHER.containsMatchIn(sentence) && WORK_OTHER.containsMatchIn(sentence) && (working || !TO_SOMEBODY_OTHER.containsMatchIn(sentence))
        }

        /** True if what comes after [text] can be meant for the user, and not only a tool call. */
        internal fun promisesText(text: String): Boolean = lastSentence(text).let { hasColon(it) || WRITES.containsMatchIn(it) }

        private const val LIMIT_WORD = "(?:output|token|response|message|context|length|space|turn|step|reply|answer)s?(?:[ -](?:output|token|length|size|context|window|space))?[ -]" +
            "(?:budget|limit|constraint|allowance|capacity|window)s?"
        private val ENDS_FOR_ROOM = Regex(
            "\\b(?:i|i['\u2019]m|i['\u2019]ve|i['\u2019]ll|my|this (?:turn|response|reply|message|step|session))\\b[^.!?\\n]{0,80}(?:" +
                "(?:reach|hit|ran out|run(?:ning)? (?:out|low|short)|exceed|exhaust|us(?:ed|ing) up|close to|near|due to|because of|given|out of|low on)[^.!?\\n]{0,40}\\b$LIMIT_WORD" +
                "|\\b$LIMIT_WORD[^.!?\\n]{0,40}\\b(?:reach|hit|exceed|exhaust|used up|running (?:out|low)|nearly|almost|spent))" +
                "|\\b(?:due to|because of|given) (?:the |my )?$LIMIT_WORD\\b[^.!?\\n]{0,60}\\b(?:i|continue|stop|pause)\\b" +
                "|\\bich\\b[^.!?\\n]{0,80}\\b(?:ausgabe|token|kontext|antwort)[- ]?(?:budget|limit|grenze|l\u00e4nge)",
            RegexOption.IGNORE_CASE,
        )

        private val STOPS = Regex("\\b(?:continue|stop|pause|pick (?:it|this|that) up|(?:next|new) (?:message|turn|response|reply|session)|remaining|weiter|h\\u00f6re|pausier)", RegexOption.IGNORE_CASE)
        private val NOT_FULL = Regex("\\b(?:nowhere|no longer|never|nothing|not|far|\\w+n['\\u2019]t)\\b(?:\\s+\\w+){0,2}?\\s+(?:near|close|from|hit|reach|run|ran|exceed|out)\\b", RegexOption.IGNORE_CASE)

        /**
         * True if [text] ends because the AI thinks that it has no room left. Many chats are about limits, so where nothing is being
         * worked on, it also has to say that it stops. The same rules as on the NOIR server.
         */
        internal fun endsForRoom(text: String, working: Boolean = true): Boolean {
            val said = text.trimEnd()
            if (said.endsWith("```")) return false
            val end = said.takeLast(500)
            val found = ENDS_FOR_ROOM.find(end) ?: return false
            return !NOT_FULL.containsMatchIn(found.value) && (working || STOPS.containsMatchIn(end.substring(found.range.first)))
        }

        /** True if most of [part] was written before, in [before] or in itself. A model that is stuck writes the same without end. */
        internal fun repeats(before: String, part: String): Boolean {
            val all = before + part
            val starts = (before.length..all.length - PIECE step maxOf(PIECE, part.length / 40)).toList()
            return starts.size >= 4 && 10 * starts.count { all.indexOf(all.substring(it, it + PIECE)) < it } >= 7 * starts.size
        }

        /** True if [text] begins like [before] did, instead of going on where that ended. */
        internal fun startsOver(before: String, text: String): Boolean {
            val new = withoutThinking(text).lowercase().replace(NO_WORD, "").take(200)
            val old = withoutThinking(before).lowercase().replace(NO_WORD, "").take(new.length * 3 / 2)
            if (new.length < 60 || old.length < 60) return false
            val pieces = new.windowed(8)
            return 10 * pieces.count { it in old } >= 6 * pieces.size
        }

        private const val PIECE = 40
        private val NO_WORD = Regex("[^\\p{L}\\p{N}_]+")

        /** True if [text] brings nothing new after [before]: only [DONE], or mostly the same once more. As on the NOIR server. */
        internal fun saysAgain(before: String, text: String): Boolean {
            if (text.trim(' ', '\t', '\r', '\n', '*', '_', '`', '.', '!').lowercase() in setOf("", DONE, "done")) return true
            val old = before.lowercase().replace(NO_WORD, "")
            val new = text.lowercase().replace(NO_WORD, "")
            if (new.length < 5) return new in old
            val pieces = new.windowed(5).toSet()
            return 2 * pieces.count { it in old } >= pieces.size
        }
    }
}
