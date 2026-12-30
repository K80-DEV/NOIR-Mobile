package com.newoether.agora.planner

import android.content.Context
import android.util.AtomicFile
import com.newoether.agora.reminders.Reminder
import com.newoether.agora.reminders.Reminders
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDate
import kotlin.random.Random

/** The user's own calendar and to-do list. Everything stays on the phone. Call from the background, because it reads and writes a file. */
internal class Planner(private val file: File, private val reminders: Reminders) {
    private val lock = Any()
    private var loaded = false
    private val _state = MutableStateFlow(PlannerState())
    val state: StateFlow<PlannerState> = _state.asStateFlow()

    fun load(): PlannerState = synchronized(lock) {
        if (!loaded) {
            _state.value = try {
                if (file.exists()) json.decodeFromString<PlannerState>(AtomicFile(file).readFully().decodeToString()).let { it.copy(events = it.events.filter(PlanEvent::valid), todos = it.todos.filter(Todo::valid)) } else PlannerState()
            } catch (damaged: Exception) {
                DebugLog.w("Planner", "The planner could not be read", damaged)
                // Kept, so that nothing is lost for good.
                file.copyTo(File(file.path + ".damaged"), overwrite = true)
                PlannerState()
            }
            loaded = true
        }
        _state.value
    }

    fun update(change: (PlannerState) -> PlannerState): PlannerState = synchronized(lock) {
        val old = load()
        val new = change(old)
        require(new.events.size <= MOST && new.todos.size <= MOST) { "The planner is full." }
        if (new != old) {
            file.parentFile?.mkdirs()
            val target = AtomicFile(file)
            val out = target.startWrite()
            try {
                out.write(json.encodeToString(new).encodeToByteArray())
                target.finishWrite(out)
            } catch (failure: Exception) {
                target.failWrite(out)
                throw failure
            }
            _state.value = new
        }
        new
    }

    /** New, or in place of the one with the same id. Returns the id. */
    fun put(event: PlanEvent): Long {
        require(event.valid()) { "The event has no title, or ends before it starts." }
        val id = if (event.id == 0L) newId() else event.id
        // Too late for the reminder, but not for the event.
        val soon = event.rule.isEmpty() && event.alertAt()?.isBefore(reminders.here()) == true && event.time.begin().isAfter(reminders.here())
        val kept = event.copy(id = id, title = event.title.trim().take(300), place = event.place.trim().take(300), notes = event.notes.take(4000), alert = if (soon && !event.wholeDay) 0 else event.alert)
        update { old -> old.copy(events = old.events.filter { it.id != id } + kept) }
        return id
    }

    fun put(todo: Todo): Long {
        require(todo.valid()) { "There is no text." }
        val id = if (todo.id == 0L) newId() else todo.id
        update { old -> old.copy(todos = if (old.todos.any { it.id == id }) old.todos.map { if (it.id == id) todo else it } else old.todos + todo.copy(id = id, text = todo.text.trim().take(500), list = todo.list.trim().take(60))) }
        return id
    }

    fun remove(event: Long): Boolean = update { old -> old.copy(events = old.events.filter { it.id != event }) }.let { true }

    /** Only this one day of an event that comes again. */
    fun skip(event: Long, day: LocalDate) = update { old -> old.copy(events = old.events.map { if (it.id == event) it.copy(skip = it.skip + day.toString()) else it }) }

    fun tick(todo: Long, done: Boolean) = update { old -> old.copy(todos = old.todos.map { if (it.id == todo) it.copy(done = done) else it }) }
    fun drop(which: (Todo) -> Boolean) = update { old -> old.copy(todos = old.todos.filterNot(which)) }

    /** Sets the next reminder of each event and to-do, and takes away those that are not needed any more. */
    suspend fun plan() {
        val state = load()
        val now = reminders.here()
        val wanted = state.events.mapNotNull { event ->
            if (event.alert == null) return@mapNotNull null
            val early = event.alert.toLong()
            listOf(event).between(now, now.plusMinutes(early).plusYears(if (event.rule.isEmpty()) 100 else 2)).firstOrNull { it.alertAt()!!.isAfter(now) }?.let { next ->
                val link = "$EVENT${event.id}"
                val at = next.alertAt()!!.format(FORM)
                Reminder("$link@$at", event.title, at, from = listOf(if (next.wholeDay) next.start else next.start.replace('T', ' '), event.place).filter { it.isNotEmpty() }.joinToString(", "), link = link)
            }
        } + state.todos.filter { !it.done && 'T' in it.due }.mapNotNull { todo ->
            val at = todo.dueAt()?.takeIf { it.isAfter(now) } ?: return@mapNotNull null
            Reminder("$TODO${todo.id}@${todo.due}", todo.text, at.format(FORM), from = todo.list, link = "$TODO${todo.id}")
        }
        val alive = state.events.map { "$EVENT${it.id}" } + state.todos.filter { !it.done }.map { "$TODO${it.id}" }
        reminders.link(wanted, alive.toSet())
    }

    /** Done in the notification also ticks it off in the list. */
    fun answered(link: String) { if (link.startsWith(TODO)) link.removePrefix(TODO).toLongOrNull()?.let { tick(it, true) } }

    /** What is new in [read]. The same event is never there twice. */
    fun fresh(read: IcsFile): IcsFile = load().let { old ->
        fun key(it: PlanEvent) = it.title.lowercase() + it.start + it.rule
        val uids = (old.events.map { it.uid } + old.todos.map { it.uid }).filter { it.isNotEmpty() }.toSet()
        val keys = old.events.map(::key).toSet()
        val texts = old.todos.map { it.text.lowercase() + it.due }.toSet()
        read.copy(events = read.events.filter { it.uid !in uids && key(it) !in keys }.distinctBy(::key), todos = read.todos.filter { it.uid !in uids && it.text.lowercase() + it.due !in texts })
    }

    fun bring(read: IcsFile) = fresh(read).let { new -> update { old -> old.copy(events = old.events + new.events.map { it.copy(id = newId()) }, todos = old.todos + new.todos.map { it.copy(id = newId()) }) } }

    /** From a backup. What is there already stays. */
    fun restore(saved: PlannerState) = update { old ->
        old.copy(
            events = old.events + saved.events.filter { new -> new.valid() && old.events.none { it.id == new.id } }, todos = old.todos + saved.todos.filter { new -> new.valid() && old.todos.none { it.id == new.id } },
            own = saved.own, phone = old.phone,
        )
    }

    internal companion object {
        const val EVENT = "event:"
        const val TODO = "todo:"
        private const val MOST = 20_000
        private val json = Json { ignoreUnknownKeys = true }
        @Volatile private var made: Planner? = null
        fun of(context: Context): Planner = made ?: synchronized(this) { made ?: Planner(File(context.noBackupFilesDir, "planner.json"), Reminders.of(context)).also { made = it } }

        /** Fits into the numbers of a tool call. */
        fun newId() = Random.nextLong(1, 9_000_000_000_000)
    }
}
