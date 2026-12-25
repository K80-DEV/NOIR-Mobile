package com.newoether.agora.group

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.put

/** Writes the answers of one's own AI. */
internal interface GroupBrain {
    /** Null or empty: nothing to say. */
    suspend fun answer(turn: GroupTurn): String?
}

/** What an answer may see and do. */
internal interface GroupTurn {
    val seat: SavedSeat
    val people: List<GroupPerson>
    val messages: List<GroupMessage>

    /** Whether the user has allowed [kind] right now. */
    fun allowed(kind: GroupKind): Boolean

    /** Null if the tool may run now, otherwise the answer for the model. Only a button of the user opens it. */
    suspend fun gate(kind: GroupKind, tool: String, shown: String, once: Boolean = false): String?
}

/**
 * One's own place in a group: asks the host for news, lets the AI answer, and keeps what the user has
 * allowed. The rules are those of the server (`_GrSeat`), except that the app knows when its user leaves.
 */
internal class GroupSeat(
    saved: SavedSeat,
    private val host: GroupHost,
    private val store: GroupStore,
    private val brain: GroupBrain,
    private val scope: CoroutineScope,
    private val now: () -> Long,
) {
    private val lock = Any()
    private var seat = saved
    private var people = emptyList<GroupPerson>()
    private var stamp = ""
    private var known: Set<String>? = null
    private var aiLimit = 0
    private var notice: GroupNotice? = null
    private var lost = false
    private var ai = false
    private var awayAt: Long? = null
    private var stage = GroupStage.IDLE
    private var tool = ""
    private var work: Job? = null
    private var running: List<Job> = emptyList()
    private val grants = mutableMapOf<GroupKind, Long>()

    private class Open(val ask: GroupAsk, val answer: CompletableDeferred<Boolean>)

    private val asks = linkedMapOf<String, Open>()
    private val _messages = MutableStateFlow(store.messages(saved.id))
    private var top = _messages.value.lastOrNull()?.seq ?: 0L

    /** What the AI has already reacted to. */
    private var done = top
    private val _view = MutableStateFlow(GroupView(saved))

    val id = saved.id
    val messages: StateFlow<List<GroupMessage>> = _messages.asStateFlow()
    val view: StateFlow<GroupView> = _view.asStateFlow()

    private fun publish() {
        _view.value = GroupView(
            seat, people, if (!ai) AiState.OFF else if (awayAt != null) AiState.WAITS else AiState.ON, stage, tool, aiLimit,
            grants.map { GroupGrant(it.key, it.value) }, asks.values.map { it.ask }, notice, awayAt?.takeIf { ai }?.plus(GONE_MS),
        )
    }

    private inline fun <T> change(block: () -> T): T = synchronized(lock) { block().also { publish() } }

    // The connection

    /** Runs while somebody looks at the group, or the AI is on. */
    fun start() = synchronized(lock) {
        if (running.any { it.isActive }) return@synchronized
        running = listOf(scope.launch { news() }, scope.launch { while (true) { delay(TICK_MS); tick() } })
    }

    fun stop() {
        synchronized(lock) { running.forEach { it.cancel() }; running = emptyList() }
        change { off(); people = emptyList(); stamp = "" }
    }

    private suspend fun news() {
        var pause = 1_000L
        while (currentCoroutineContext().isActive) {
            try {
                val answer = host.ask(
                    groupAsk("poll") {
                        synchronized(lock) {
                            put("wait", POLL_SECONDS); put("after", top); put("people", stamp); put("busy", work != null)
                            put("ai", if (!ai) "off" else if (awayAt != null) "waits" else "on")
                        }
                    },
                    POLL_SECONDS,
                )
                val news = groupJson.decodeFromJsonElement<GroupNews>(answer)
                take(news)
                pause = 1_000L
                if (news.messages.isEmpty() && news.state == "waits") delay(1_000)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (refused: GroupException) {
                // The host closed the group or took this member out. What was written stays readable here.
                change { lostBecause(GroupNotice(GroupNotice.Kind.HOST, refused.message.orEmpty())); off() }
                delay(5_000)
            } catch (problem: Exception) {
                change { lostBecause(GroupNotice(if (problem is IOException) GroupNotice.Kind.NO_CONNECTION else GroupNotice.Kind.UNEXPECTED)) }
                delay(pause)
                pause = minOf(pause * 2, 30_000)
            }
        }
    }

    private fun lostBecause(why: GroupNotice) { notice = why; people = emptyList(); stamp = ""; lost = true }

    private fun take(news: GroupNews) {
        val shown = news.people.map { it.copy(name = GroupText.shownName(it.name), ai = GroupText.shownName(it.ai)) }
        val fresh = news.messages.filter { it.seq > synchronized(lock) { top } && it.kind in KINDS }.distinctBy { it.seq }.sortedBy { it.seq }
            .map { it.copy(name = GroupText.shownName(it.name), aiOf = GroupText.shownName(it.aiOf), text = it.text.take(GroupText.MOST + 100)) }
        if (fresh.isNotEmpty()) store.append(id, fresh)
        change {
            val title = news.title.take(80)
            if (title != seat.title || news.state != seat.state) { seat = seat.copy(title = title, state = news.state); store.save(seat) }
            if (lost) { notice = null; lost = false }
            val here = shown.filter { it.state == "in" }.map { it.id }.toSet()
            // Somebody new reads along: nothing that was allowed counts for them.
            if (known?.let { (here - it).isNotEmpty() } == true) {
                if (grants.isNotEmpty() || asks.isNotEmpty()) notice = GroupNotice(GroupNotice.Kind.JOINED)
                takeBack()
            }
            if (news.state == "in") known = here
            people = shown
            stamp = news.stamp
            aiLimit = news.aiLimit
            if (fresh.isNotEmpty()) {
                top = fresh.last().seq
                _messages.value = (_messages.value + fresh).takeLast(GroupStore.KEEP)
            }
        }
        think()
    }

    /** Sends what the user wrote. */
    suspend fun say(text: String) = send("person", text)

    private suspend fun send(kind: String, text: String) {
        val ask = groupAsk("say") { put("as", kind); put("text", text.take(GroupText.MOST)); put("nonce", randomBytes(16).toHexText()) }
        // The same number twice is one message, so asking again cannot double it.
        try { host.ask(ask) } catch (_: IOException) { delay(800); host.ask(ask) }
    }

    suspend fun leave() { host.ask(groupAsk("leave")) }

    // The user is there, or not

    /** The app was closed or the phone was locked: the AI waits at once, and after a minute it is off. */
    fun away() = change { if (awayAt == null) awayAt = now() }

    fun back() {
        tick()
        change { awayAt = null }
        think()
    }

    private fun tick() {
        synchronized(lock) {
            val time = now()
            val gone = ai && awayAt?.let { time - it >= GONE_MS } == true
            val ended = grants.filterValues { it <= time }.keys.toList()
            if (!gone && ended.isEmpty()) return
            ended.forEach(grants::remove)
            if (gone) { off(); notice = GroupNotice(GroupNotice.Kind.WENT_AWAY) }
            publish()
        }
    }

    // The AI

    fun turn(on: Boolean) {
        change {
            if (on && seat.ai.isNotEmpty() && seat.state == "in") { ai = true; done = top; notice = null } else off()
        }
    }

    /** AI off, its running work stopped, everything that was allowed taken back. */
    private fun off() { ai = false; takeBack(); work?.cancel() }

    private fun takeBack() {
        grants.clear()
        asks.values.forEach { it.answer.complete(false) }
        asks.clear()
    }

    fun stopWork() = change { takeBack(); work?.cancel() }
    fun revoke() = change { grants.clear() }
    fun settings(settings: GroupSettings) = change {
        seat = seat.copy(settings = settings)
        grants.keys.retainAll { settings.has(it) }
        store.save(seat)
    }
    fun dismiss() = change { if (!lost) notice = null }

    /** For everything that is allowed for some time. */
    fun allow(kind: GroupKind, minutes: Int) = change {
        require(minutes in 1..(if (kind == GroupKind.ALL) ALL_MINUTES else UNTIL_MINUTES))
        if (ai && seat.settings.has(kind)) grants[kind] = now() + minutes * 60_000L
    }

    /** [minutes] null: this one time. */
    fun answer(ask: String, yes: Boolean, minutes: Int? = null) {
        change {
            val open = asks.remove(ask) ?: return@change
            if (yes && now() < open.ask.until) {
                if (minutes != null && !open.ask.once) grants[open.ask.kind] = now() + minutes.coerceIn(1, UNTIL_MINUTES) * 60_000L
                open.answer.complete(true)
            } else open.answer.complete(false)
        }
    }

    private fun called(m: GroupMessage): Boolean {
        if (m.kind == "note" || m.member == seat.member && m.kind == "ai") return false
        return GroupText.names(seat.ai, m.text) || seat.settings.answers == "all" || seat.settings.answers == "people" && m.kind == "person"
    }

    private fun think() {
        val turn = change {
            if (!ai || work != null || awayAt != null || seat.state != "in") return@change null
            val fresh = _messages.value.filter { it.seq > done }
            done = fresh.lastOrNull()?.seq ?: done
            if (fresh.none(::called)) return@change null
            val row = _messages.value.asReversed().filter { it.kind != "note" }.takeWhile { it.kind == "ai" }.size
            if (row >= aiLimit) { notice = GroupNotice(GroupNotice.Kind.LIMIT, row.toString()); return@change null }
            stage = GroupStage.THINKS
            Turn().also { turn -> work = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { work(turn) } }
        }
        if (turn != null) synchronized(lock) { work }?.start()
    }

    private suspend fun work(turn: Turn) {
        val mine = currentCoroutineContext()[Job]
        var problem: String? = null
        try {
            val text = brain.answer(turn)?.let(GroupText::answer).orEmpty()
            if (text.isNotEmpty() && turn.rest()) send("ai", text)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            problem = failed.message?.take(300) ?: failed.javaClass.simpleName
        } finally {
            change {
                if (work === mine) { work = null; stage = GroupStage.IDLE; tool = "" }
                if (problem != null && ai) notice = GroupNotice(GroupNotice.Kind.AI_FAILED, problem)
            }
        }
        // Not from this job, which is about to end.
        scope.launch { think() }
    }

    private inner class Turn : GroupTurn {
        override val seat = this@GroupSeat.seat
        override val people get() = synchronized(lock) { this@GroupSeat.people }
        override val messages get() = _messages.value
        private var refused = false

        override fun allowed(kind: GroupKind) = synchronized(lock) {
            ai && awayAt == null && ((grants[kind] ?: 0) > now() || (grants[GroupKind.ALL] ?: 0) > now())
        }

        /** Waits while the user is away for a moment. False if the work has to end. */
        suspend fun rest(): Boolean {
            while (synchronized(lock) { ai && awayAt != null }) { delay(200); tick() }
            currentCoroutineContext().ensureActive()
            return synchronized(lock) { ai }
        }

        override suspend fun gate(kind: GroupKind, tool: String, shown: String, once: Boolean): String? {
            fun no(why: String) = "Error: not done. $why Do not retry and do not try another way to do the same thing."
            if (!synchronized(lock) { this@GroupSeat.seat.settings.has(kind) } || !rest()) return no("This is not available in the shared chat.")
            if (refused) return no("${seat.name} did not allow an earlier request.")
            if (shown.length > MOST_SHOWN) return "Error: this is too long for the user to review. Split it into smaller steps."
            if (allowed(if (once) GroupKind.ALL else kind) || ask(kind, tool, shown, once)) {
                change { stage = GroupStage.USES; this@GroupSeat.tool = tool }
                return null
            }
            refused = true
            return no("${seat.name} did not allow it.")
        }

        private suspend fun ask(kind: GroupKind, tool: String, shown: String, once: Boolean): Boolean {
            val ask = GroupAsk(randomBytes(8).toHexText(), kind, tool, shown, once, now() + ASK_MS)
            val answer = CompletableDeferred<Boolean>()
            change { asks[ask.id] = Open(ask, answer); stage = GroupStage.WAITS_FOR_USER; this@GroupSeat.tool = tool }
            try {
                return withTimeoutOrNull(ASK_MS) { answer.await() } == true && rest()
            } finally {
                change { asks.remove(ask.id); stage = GroupStage.THINKS }
            }
        }
    }

    internal companion object {
        const val GONE_MS = 60_000L
        const val ASK_MS = 300_000L
        const val ALL_MINUTES = 60
        const val UNTIL_MINUTES = 240
        const val POLL_SECONDS = 10
        private const val TICK_MS = 500L
        private const val MOST_SHOWN = 20_000
        private val KINDS = setOf("person", "ai", "note")
    }
}
