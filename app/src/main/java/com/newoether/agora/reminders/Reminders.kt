package com.newoether.agora.reminders

import android.content.Context
import android.util.AtomicFile
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

internal enum class Repeat { NONE, DAILY, WEEKLY, MONTHLY, YEARLY }

/** [at] is a time on the clock of wherever the phone is, such as 2026-05-01T14:30, so it stays right in another time zone. */
@Serializable
internal data class Reminder(
    val id: String, val text: String, val at: String, val repeat: Repeat = Repeat.NONE,
    /** The message that it came from, or empty if the user wanted it. */
    val from: String = "",
    /** The user was told, and has not said that it is done. */
    val told: Boolean = false,
    /** The day of the month that was meant, because not every month has it. */
    val day: Int = 0,
    /** The event or to-do of the planner that it belongs to. */
    val link: String = "",
    /** One that comes again was told, and that time is not done. */
    val open: Boolean = false,
) {
    /** What the agent calls it. It stays the same whatever happens to the others. */
    val number get() = 10_000 + Math.floorMod(id.hashCode(), 90_000)

    /** Follows from the planner, where it can be seen and changed. */
    val planned get() = link.isNotEmpty() && '@' in id && !told
    fun time(): LocalDateTime = LocalDateTime.parse(at)
}

/** NOIR's own reminders. They stay on the phone and are in no calendar. */
internal class Reminders(
    private val file: File, private val arm: (Long?) -> Unit, private val show: (Reminder) -> Unit, private val hide: (String) -> Unit,
    private val now: () -> Long = System::currentTimeMillis, private val zone: () -> ZoneId = ZoneId::systemDefault,
    private val showAgain: (Reminder) -> Unit = show,
) {
    private val one = Mutex()
    private var loaded = false
    private val list = MutableStateFlow(emptyList<Reminder>())
    val state: StateFlow<List<Reminder>> = list.asStateFlow()

    fun here(): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(now()), zone())

    suspend fun all(): List<Reminder> = one.withLock { read() }

    /** The same thing on the same day is there only once. */
    suspend fun add(text: String, at: LocalDateTime, repeat: Repeat = Repeat.NONE, from: String = ""): Reminder {
        val plain = text.replace(Regex("\\s+"), " ").trim().take(300)
        val new = Reminder(UUID.randomUUID().toString(), plain, at.format(FORM), repeat, from.take(120), day = at.dayOfMonth)
        var there: Reminder? = null
        change { old ->
            there = old.find { !it.told && it.repeat == repeat && it.time().toLocalDate() == at.toLocalDate() && (it.text.equals(plain, true) && it.at == new.at || from.isNotEmpty() && alike(it.text, plain)) }
            if (there != null) old else (old + new).also { require(it.size <= MOST) { "There are too many reminders." } }
        }
        return there ?: new
    }

    private fun alike(one: String, two: String): Boolean {
        fun words(text: String) = Regex("[\\p{L}\\p{N}]+").findAll(text.lowercase()).map { it.value }.toSet()
        val (short, long) = listOf(words(one), words(two)).sortedBy { it.size }
        return short.isNotEmpty() && long.containsAll(short)
    }

    suspend fun remove(id: String) { change { old -> old.filter { it.id != id } }; hide(id) }

    /** One that comes again goes on with its next time. */
    suspend fun done(id: String): String {
        val link = all().find { it.id == id }?.link.orEmpty()
        change { old -> old.filter { it.id != id || it.repeat != Repeat.NONE }.map { if (it.id == id) it.copy(open = false) else it } }
        hide(id)
        return link
    }

    /** Takes over what the planner wants. [alive]: the links that still exist and are not done. */
    suspend fun link(wanted: List<Reminder>, alive: Set<String>) {
        var gone = emptyList<Reminder>()
        change { old ->
            val kept = old.filter { it.link.isEmpty() || it.link in alive && !it.planned }
            gone = old.filter { it.told && it.link.isNotEmpty() && it.link !in alive }
            kept + wanted.filter { new -> kept.none { it.id == new.id } }
        }
        gone.forEach { hide(it.id) }
    }

    suspend fun later(id: String, at: LocalDateTime) {
        change { old ->
            val it = old.find { it.id == id } ?: return@change old
            if (it.repeat == Repeat.NONE) old - it + it.copy(id = if (it.link.isEmpty()) it.id else UUID.randomUUID().toString(), at = at.format(FORM), told = false)
            else old - it + it.copy(open = false) + it.copy(id = UUID.randomUUID().toString(), at = at.format(FORM), repeat = Repeat.NONE, told = false, open = false)
        }
        hide(id)
    }

    /** Tells what is due, also what was missed while the phone was off, and sets the next alarm. */
    suspend fun due() {
        val time = here()
        val told = mutableListOf<Reminder>()
        change { old ->
            told.clear()
            old.map { if (it.told || it.time().isAfter(time)) it else { told += it; if (it.repeat == Repeat.NONE) it.copy(told = true) else it.copy(at = next(it, time).format(FORM), open = true) } }
        }
        told.forEach(show)
    }

    /** Android forgets every notification when the phone restarts or the app is updated. What is not done comes back, without a sound. */
    suspend fun again() = all().filter { it.told || it.open }.takeLast(MOST_AGAIN).forEach(showAgain)

    private fun next(it: Reminder, after: LocalDateTime): LocalDateTime {
        val first = it.time()
        var step = 0L
        while (true) {
            step++
            val at = when (it.repeat) {
                Repeat.WEEKLY -> first.plusWeeks(step)
                Repeat.MONTHLY -> first.plusMonths(step).let { month -> month.withDayOfMonth(it.day.coerceIn(1, month.toLocalDate().lengthOfMonth())) }
                Repeat.YEARLY -> first.plusYears(step).let { year -> year.withDayOfMonth(it.day.coerceIn(1, year.toLocalDate().lengthOfMonth())) }
                else -> first.plusDays(step)
            }
            if (at.isAfter(after)) return at
        }
    }

    /** From a backup. What is there already stays. What was due before that is in the list again, but does not ring. */
    suspend fun restore(saved: List<Reminder>) = change { old ->
        val time = here()
        old + saved.filter { new -> runCatching { new.time() }.isSuccess && old.none { it.id == new.id } }.take((MOST - old.size).coerceAtLeast(0)).map {
            if (it.told || it.time().isAfter(time)) it else if (it.repeat == Repeat.NONE) it.copy(told = true) else it.copy(at = next(it, time).format(FORM))
        }
    }

    private suspend fun read(): List<Reminder> {
        if (!loaded) {
            list.value = withContext(Dispatchers.IO) {
                try {
                    if (file.exists()) json.decodeFromString<List<Reminder>>(AtomicFile(file).readFully().decodeToString()).filter { runCatching { it.time() }.isSuccess } else emptyList()
                } catch (damaged: Exception) {
                    DebugLog.w("Reminders", "The list could not be read", damaged)
                    // Kept, so that nothing is lost for good.
                    file.copyTo(File(file.path + ".damaged"), overwrite = true)
                    emptyList()
                }
            }
            loaded = true
        }
        return list.value
    }

    private suspend fun change(edit: (List<Reminder>) -> List<Reminder>) = one.withLock {
        val old = read()
        val new = edit(old).sortedBy { it.at }
        if (new != old) {
            withContext(Dispatchers.IO) {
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
            }
            list.value = new
        }
        arm(new.filter { !it.told }.minOfOrNull { it.time().atZone(zone()).toInstant().toEpochMilli() })
    }

    internal companion object {
        val FORM: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm")
        private const val MOST = 5000
        private const val MOST_AGAIN = 20
        private val json = Json { ignoreUnknownKeys = true }
        @Volatile private var made: Reminders? = null

        /** Needs nothing else of NOIR, so that a reminder also comes when the rest cannot start. */
        fun of(context: Context): Reminders = made ?: synchronized(this) {
            made ?: ReminderNotifier(context.applicationContext).let { phone -> Reminders(File(context.noBackupFilesDir, "reminders.json"), phone::arm, phone::show, phone::hide, showAgain = { phone.show(it, quiet = true) }) }.also { made = it }
        }

        /** Without a time of day: nine in the morning. */
        fun morning(day: java.time.LocalDate): LocalDateTime = day.atTime(9, 0)
    }
}
