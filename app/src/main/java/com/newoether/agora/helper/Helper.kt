package com.newoether.agora.helper

import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.ZoneId

/** What the helper needs from the phone and from the rest of NOIR. */
internal interface HelperWork {
    val book: EventBook
    val language: String
    /** Asks a model without any tools. Throws if there is no answer. */
    suspend fun ask(writing: Boolean, rules: String, question: String): String
    /** False while the model is one on the internet that the user has not agreed to. */
    suspend fun mayRead(): Boolean
    /** How the user writes to this person, and who they are. */
    suspend fun about(source: Incoming): List<String>
    suspend fun signed(source: Incoming, text: String): String
    /** Null once it was sent, else what went wrong. */
    suspend fun send(source: Incoming, text: String): String?
    /** Whether the message still waits. Null if that cannot be told. */
    suspend fun isUnread(source: Incoming): Boolean?
    /** One of NOIR's own reminders. */
    suspend fun remind(text: String, at: java.time.LocalDateTime, source: Incoming)
    fun tell(card: Card)
    fun tellMissed(cards: List<Card>)
    fun hush(card: String)
    fun wakeAt(time: Long)
    fun notes(source: Incoming, snippet: Boolean): String
}

/**
 * Looks at new messages for appointments and for questions to the user. It never sends anything by itself: a reply is written when
 * the user asks for it and goes out when they press Send under the exact text.
 */
internal class Helper(
    val store: HelperStore,
    private val scope: CoroutineScope,
    private val work: HelperWork,
    private val now: () -> Long = System::currentTimeMillis,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val pause: Long = PAUSE_MS,
) {
    val state: StateFlow<HelperState> = store.state
    private val reading = Mutex()
    private val deciding = Mutex()
    @Volatile private var next: Job? = null
    @Volatile private var since = 0L

    /** Takes in what is new. Texts that nobody should see never get further than this. */
    suspend fun offer(all: List<Incoming>) {
        var added = false
        store.update { old ->
            val wanted = all.filter { source ->
                old.options.on && source.text.isNotBlank() && source.id !in old.seen && old.waiting.none { it.id == source.id } &&
                    source.app in (if (source.kind == SourceKind.MAIL && source.app in old.options.mails) old.options.mails else old.options.apps) &&
                    !HelperReader.isSecret(source.subject + "\n" + source.text)
            }.distinctBy { it.id }
            added = wanted.isNotEmpty()
            if (added) old.copy(waiting = old.waiting + wanted) else old
        }
        if (added) soon()
    }

    /** People write in several short messages, so they are read together a moment later. */
    private fun soon() {
        // A busy group never pauses. It is read all the same.
        val time = now()
        if (next?.isActive != true) since = time else if (time - since > LONGEST_PAUSE_MS) return
        next?.cancel()
        next = scope.launch { delay(pause); next = null; read() }
    }

    /** The user answered or opened the chat, so there is nothing left to ask. */
    suspend fun handled(app: String, chat: String) = settle { it.source.app == app && it.source.chat == chat }

    private suspend fun settle(which: (Card) -> Boolean) {
        val gone = mutableListOf<Card>()
        store.update { old ->
            old.copy(cards = old.cards.map { card ->
                if (card.reply == Step.WAITING && which(card)) card.copy(reply = Step.NO).also { if (!it.open) gone += it } else card
            })
        }
        gone.forEach { work.hush(it.id) }
    }

    /** Reads what waits. Returns false if some of it has to be tried again later. */
    suspend fun read(): Boolean = reading.withLock {
        if (store.load().waiting.isNotEmpty() && !work.mayRead()) return@withLock true
        var outcome: Boolean? = null
        while (outcome == null) outcome = readNext()
        outcome
    }

    /** True: all is read. False: try again later. Null: there is more. */
    private suspend fun readNext(): Boolean? {
        val state = store.load()
        val options = state.options
        if (!options.on) { store.update { it.copy(waiting = emptyList()) }; return true }
        val first = state.waiting.firstOrNull { !(options.rest && options.quietFor(it, now())) } ?: return true
        val batch = if (first.kind == SourceKind.MAIL) listOf(first) else state.waiting.filter { it.app == first.app && it.chat == first.chat }.takeLast(MOST_TOGETHER)
        val source = batch.last().copy(text = batch.map { it.text }.distinct().joinToString("\n").takeLast(HelperReader.MOST_TEXT), at = batch.last().at)
        val done = batch.mapTo(mutableSetOf()) { it.id }
        val known = state.cards.filter { card ->
            card.appointment != null && (card.event == Step.DONE || card.event == Step.WAITING) && card.change != Change.CANCEL &&
                (card.source.app == source.app && card.source.chat == source.chat || card.source.subjectKey == source.subjectKey || card.source.sender.equals(source.sender, true)) &&
                runCatching { card.appointment.finish().atZone(zone()).toInstant().toEpochMilli() > now() }.getOrDefault(false)
        }.takeLast(MOST_KNOWN)
        val found = try {
            HelperReader.parse(work.ask(false, HelperReader.RULES + if (options.tasks) "\n" + HelperReader.TASKS else "", HelperReader.question(source, known, work.language, zone())), source, known, zone())?.let { form ->
                val event = form.appointment
                if (event == null || options.appointments == Mode.OFF || HelperReader.agrees(work.ask(false, HelperReader.CHECK, HelperReader.check(source, event, form.change, zone())))) form
                else form.copy(appointment = null, change = Change.NEW, target = null)
            }?.let { form ->
                val task = form.task ?: return@let form
                val real = options.tasks && form.appointment == null && HelperReader.agrees(work.ask(false, HelperReader.CHECK, HelperReader.checkTask(source, task.first, zone())))
                if (real) form else form.copy(task = null)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            DebugLog.w("Helper", "A message could not be read", failure)
            store.update { old ->
                val again = old.waiting.map { if (it.id in done) it.copy(tries = it.tries + 1) else it }
                val given = again.filter { it.tries >= MOST_TRIES }
                old.copy(waiting = again - given.toSet(), seen = old.seen + given.associate { it.id to now() })
            }
            work.wakeAt(listOfNotNull(now() + AGAIN_MS, nextEnd()).min())
            return false
        }
        store.update { old -> old.copy(waiting = old.waiting.filter { it.id !in done }, seen = old.seen + done.associateWith { now() }) }
        if (found != null) take(source, found, options)
        found?.task?.let { (text, at) -> work.remind(text, at, source) }
        return null
    }

    private suspend fun nextEnd() = store.load().options.quiet.filter { it.until > now() }.minOfOrNull { it.until }

    private suspend fun take(source: Incoming, found: Found, options: HelperOptions) {
        var appointment = found.appointment.takeIf { options.appointments != Mode.OFF }
        var change = found.change
        var target = found.target
        if (appointment != null && target != null && target.event == Step.WAITING) {
            val asked = target.id
            // It was never in the calendar. The question about it is replaced.
            store.update { old -> old.copy(cards = old.cards.map { if (it.id == asked) it.copy(event = Step.NO) else it }) }
            work.hush(target.id)
            // If it was about an entry in the calendar, this message is now about that one.
            val entry = target.target?.let { card(it) }?.takeIf { it.event == Step.DONE }
            if (entry == null) {
                if (change == Change.CANCEL) appointment = null
                change = Change.NEW
            }
            target = entry
        }
        // Told somewhere else already, for example in a text and in a mail.
        val others = if (appointment != null && change == Change.NEW) store.load().cards.filter {
            it.appointment?.start == appointment?.start && it.change != Change.CANCEL && (it.event == Step.DONE || it.event == Step.WAITING)
        } else emptyList()
        if (others.any { HelperReader.same(it.appointment!!, appointment!!) }) appointment = null
        val reply = found.reply && options.replies && work.isUnread(source) != false
        if (appointment == null && !reply) return
        // A newer message of the same chat replaces the question about the older one.
        if (reply) settle { it.source.app == source.app && it.source.chat == source.chat && (source.kind != SourceKind.MAIL || it.source.subjectKey == source.subjectKey) }
        val quiet = options.quietFor(source, now())
        var card = Card(
            source.id, source, now(), appointment, change, if (appointment == null) Step.NONE else Step.WAITING,
            target = target?.id?.takeIf { appointment != null && change != Change.NEW }, before = target?.appointment?.takeIf { change != Change.NEW },
            reply = if (reply) Step.WAITING else Step.NONE, why = found.why, held = quiet,
        )
        store.update { old -> old.copy(cards = old.cards.filter { it.id != card.id } + card) }
        // Names are easy to fake: only the same chat or address changes something without a question.
        val sure = change == Change.NEW || target != null && target.source.app == source.app && target.source.chat == source.chat && target.source.address == source.address
        // Without any number in the text the day was guessed, and two things at the same time may be one. Then the user is asked.
        val clear = change != Change.NEW || others.isEmpty() && (source.subject + source.text).any(Char::isDigit)
        if (appointment != null && sure && clear && options.appointments == Mode.AUTO && accept(card.id, automatic = true)) card = store.load().cards.find { it.id == card.id } ?: card
        if (!quiet) work.tell(card)
    }

    private suspend fun card(id: String) = store.load().cards.find { it.id == id }
    private suspend fun put(card: Card) = store.update { old -> old.copy(cards = old.cards.map { if (it.id == card.id) card else it }) }

    /** Puts it into the calendar. False if that was not possible, for example because NOIR may not write there. */
    suspend fun accept(id: String, automatic: Boolean = false): Boolean = deciding.withLock {
        val card = card(id)?.takeIf { it.event == Step.WAITING } ?: return@withLock false
        val event = card.appointment ?: return@withLock false
        if (!work.book.ready) return@withLock false
        val target = card.target?.let { card(it) }
        val old = target?.eventId
        val notes = work.notes(card.source, store.load().options.snippet)
        // The user or another app was faster.
        val there = if (card.change == Change.NEW) work.book.find(event) else null
        val entry = when (card.change) {
            Change.CANCEL -> { if (old != null) work.book.remove(old); old }
            // Removed by hand in the meantime: then it is a new one.
            Change.CHANGE -> if (old != null && work.book.change(old, event, notes)) old else work.book.add(event, notes) ?: return@withLock false
            Change.NEW -> there ?: work.book.add(event, notes) ?: return@withLock false
        }
        put(card.copy(appointment = event, event = Step.DONE, eventId = entry, automatic = automatic, there = there != null))
        // From now on, the newest message stands for this entry.
        if (target != null) put(target.copy(event = Step.NO))
        if (!automatic && card.reply != Step.WAITING) work.hush(id)
        true
    }

    suspend fun decline(id: String) = deciding.withLock {
        val card = card(id)?.takeIf { it.event == Step.WAITING } ?: return@withLock
        put(card.copy(event = Step.NO))
        if (card.reply != Step.WAITING) work.hush(id)
    }

    /** Takes an entry back: away, or as it was before the message. */
    suspend fun undo(id: String): Boolean = deciding.withLock {
        val card = card(id)?.takeIf { it.event == Step.DONE } ?: return@withLock false
        val target = card.target?.let { card(it) }
        val before = card.before
        val notes = work.notes(target?.source ?: card.source, store.load().options.snippet)
        when (card.change) {
            Change.NEW -> if (!card.there) card.eventId?.let(work.book::remove)
            Change.CHANGE -> if (before != null && card.eventId != null) work.book.change(card.eventId, before, notes)
            Change.CANCEL -> if (before != null) {
                val again = work.book.add(before, notes) ?: return@withLock false
                target?.let { put(it.copy(event = Step.DONE, eventId = again)) }
            }
        }
        if (card.change == Change.CHANGE) target?.let { put(it.copy(event = Step.DONE, eventId = card.eventId)) }
        put(card.copy(event = Step.NO))
        if (card.reply != Step.WAITING) work.hush(id)
        true
    }

    /** Writes a reply for the user to read, with the sign-off that goes under it. [wish] is what they want to say, if they said anything. */
    suspend fun write(id: String, wish: String = ""): String {
        val card = card(id) ?: return ""
        val text = work.ask(true, HelperReader.WRITING, HelperReader.writing(card.source, work.about(card.source), wish, card.written)).trim()
        val whole = if (text.isEmpty()) "" else work.signed(card.source, text)
        card(id)?.let { put(it.copy(draft = whole, written = text)) }
        return whole
    }

    /** Only from the page that shows [text] and who gets it. Null once it was sent. */
    suspend fun send(id: String, text: String): String? {
        val card = card(id)?.takeIf { it.reply == Step.WAITING } ?: return "Error: this was answered already."
        // Kept, in case it does not go out.
        put(card.copy(draft = text))
        return work.send(card.source, text) ?: run {
            card(id)?.let { put(it.copy(reply = Step.DONE)) }
            if (card(id)?.open != true) work.hush(id)
            null
        }
    }

    suspend fun noReply(id: String) = settle { it.id == id }

    suspend fun options(change: (HelperOptions) -> HelperOptions) {
        val new = store.update { it.copy(options = change(it.options)) }
        // For example after the user agreed to the model.
        if (new.waiting.isNotEmpty()) soon()
    }

    /** Nothing is said about [scope] until then. An earlier time for the same thing is replaced. */
    suspend fun quiet(scope: QuietScope, what: String, name: String, until: Long) {
        options { old -> old.copy(quiet = old.quiet.filter { it.scope != scope || it.what != what } + Quiet(scope, what, name, until)) }
        val told = store.load().cards.filter { it.open && !it.held && Quiet(scope, what, name, until).covers(it.source) }
        store.update { old -> old.copy(cards = old.cards.map { card -> if (told.any { it.id == card.id }) card.copy(held = true) else card }) }
        told.forEach { work.hush(it.id) }
        work.wakeAt(until)
    }

    suspend fun loud(quiet: Quiet?) {
        options { old -> old.copy(quiet = if (quiet == null) emptyList() else old.quiet - quiet) }
        wake()
    }

    /** When a quiet time ends: reads what was missed, and tells what the user has not settled by themselves. False: try again later. */
    suspend fun wake(): Boolean {
        val whole = read()
        val held = store.load().let { state -> state.cards.filter { it.held && !state.options.quietFor(it.source, now()) } }
        for (card in held) if (card.reply == Step.WAITING && work.isUnread(card.source) == false) settle { it.id == card.id }
        val ids = held.mapTo(mutableSetOf()) { it.id }
        val left = store.update { old -> old.copy(cards = old.cards.map { if (it.id in ids) it.copy(held = false) else it }) }
            .cards.filter { it.id in ids && (it.open || it.automatic && it.event == Step.DONE) }
        if (left.size == 1) work.tell(left.single()) else if (left.isNotEmpty()) work.tellMissed(left)
        if (whole) nextEnd()?.let(work::wakeAt)
        return whole
    }

    private companion object {
        const val PAUSE_MS = 12_000L
        const val LONGEST_PAUSE_MS = 60_000L
        const val AGAIN_MS = 5 * 60_000L
        const val MOST_TOGETHER = 12
        const val MOST_KNOWN = 10
        const val MOST_TRIES = 4
    }
}
