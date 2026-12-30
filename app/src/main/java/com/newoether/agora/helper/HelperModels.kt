package com.newoether.agora.helper

import kotlinx.serialization.Serializable
import java.security.MessageDigest
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

internal enum class SourceKind { MESSAGES, MAIL, OTHER }

/** A new message, mail or notification, before anything was read from it. */
@Serializable
internal data class Incoming(
    val kind: SourceKind,
    /** The package of the app, or the connection of the mailbox. */
    val app: String,
    val appName: String,
    /** The chat, or who wrote the mail. */
    val chat: String,
    val sender: String,
    val text: String,
    val at: Long,
    /** The key of its notification, or the id of the mail. */
    val ref: String,
    val subject: String = "",
    /** The address that a mail came from. */
    val address: String = "",
    val group: Boolean = false,
    val answerable: Boolean = false,
    /** Tells apart two messages with the same words. */
    val stamp: String = "",
    /** The thread that a mail belongs to, if the service has one. */
    val thread: String = "",
    /** The Message-ID of a mail, for the reply to it. */
    val answers: String = "",
    val tries: Int = 0,
) {
    val id: String get() = hash(listOf(app, chat, text, stamp).joinToString("\u0000"))
    val subjectKey: String get() = subjectKey(app, chat, subject)
}

internal fun subjectKey(app: String, chat: String, subject: String) =
    if (subject.isEmpty()) "$app/$chat" else "$app/" + subject.replace(Regex("^((re|aw|fwd?|wg|antw|sv|tr|rv)\\s*:\\s*)+", RegexOption.IGNORE_CASE), "").trim().lowercase()

internal fun hash(text: String) = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(12).joinToString("") { "%02x".format(it) }

/** Local times of the phone, such as 2026-05-01T14:30. A whole day has no time. */
@Serializable
internal data class Appointment(val title: String, val start: String, val end: String = "", val place: String = "") {
    val wholeDay get() = 'T' !in start
    fun begin(): LocalDateTime = if (wholeDay) java.time.LocalDate.parse(start).atStartOfDay() else LocalDateTime.parse(start)
    fun finish(): LocalDateTime = when {
        end.isEmpty() -> if (wholeDay) begin().plusDays(1) else begin().plusHours(1)
        wholeDay -> java.time.LocalDate.parse(end).plusDays(1).atStartOfDay()
        else -> LocalDateTime.parse(end)
    }
}

internal enum class Change { NEW, CHANGE, CANCEL }

/** WAITING: the user has to decide. DONE: it is in the calendar, or was sent. NO: the user did not want it, or it has settled itself. */
internal enum class Step { NONE, WAITING, DONE, NO }

/** What was found in one message. It is what the user sees, on the page and in the notification. */
@Serializable
internal data class Card(
    val id: String, val source: Incoming, val found: Long,
    val appointment: Appointment? = null, val change: Change = Change.NEW, val event: Step = Step.NONE,
    /** The entry in the phone's calendar. */
    val eventId: Long? = null,
    /** The card whose appointment is changed or cancelled, and what stood there, for undo. */
    val target: String? = null, val before: Appointment? = null,
    /** Added without a question. */
    val automatic: Boolean = false,
    val reply: Step = Step.NONE, val why: String = "", val draft: String = "",
    /** The entry was in the calendar already. Undo leaves it alone. */
    val there: Boolean = false,
    /** The last draft without its sign-off. */
    val written: String = "",
    /** The user has not been told yet, because it was quiet. */
    val held: Boolean = false,
) {
    val open get() = event == Step.WAITING || reply == Step.WAITING
}

internal enum class Mode { OFF, ASK, AUTO }

internal enum class QuietScope { ALL, KIND, APP, SUBJECT }

@Serializable
internal data class Quiet(val scope: QuietScope, val what: String, val name: String, val until: Long) {
    fun covers(source: Incoming) = when (scope) {
        QuietScope.ALL -> true
        QuietScope.KIND -> source.kind.name == what
        QuietScope.APP -> source.app == what
        QuietScope.SUBJECT -> source.subjectKey == what
    }
}

/** Everything is off until the user turns it on. */
@Serializable
internal data class HelperOptions(
    val appointments: Mode = Mode.OFF,
    val replies: Boolean = false,
    /** Things to do in messages become reminders of NOIR. */
    val tasks: Boolean = false,
    val apps: Set<String> = emptySet(),
    val mails: Set<String> = emptySet(),
    val minutes: Int = 30,
    /** The sentence that an appointment came from goes into its notes. */
    val snippet: Boolean = true,
    /** Null: the model of the app. */
    val reads: String? = null,
    val writes: String? = null,
    /** Models on the internet that the user agreed to. */
    val agreed: Set<String> = emptySet(),
    /** While it is quiet: nothing is read, and what was missed is read afterwards. Otherwise it goes on reading without a word. */
    val rest: Boolean = false,
    val quiet: List<Quiet> = emptyList(),
) {
    val on get() = (appointments != Mode.OFF || replies || tasks) && (apps.isNotEmpty() || mails.isNotEmpty())
    fun quietFor(source: Incoming, now: Long) = quiet.any { it.until > now && it.covers(source) }
}

/** The times to choose from. The rest of the day ends at five in the morning, because an evening can be long. */
internal enum class QuietTime(val minutes: Long) {
    QUARTER(15), HOUR(60), FOUR(240), EIGHT(480), DAY(0);

    fun until(now: Long, zone: ZoneId = ZoneId.systemDefault()): Long {
        if (this != DAY) return now + minutes * 60_000
        val here = Instant.ofEpochMilli(now).atZone(zone)
        val morning = here.with(LocalTime.of(5, 0))
        return (if (morning.isAfter(here)) morning else morning.plusDays(1)).toInstant().toEpochMilli()
    }

    companion object {
        fun left(until: Long, now: Long): Duration = Duration.ofMillis((until - now).coerceAtLeast(0))
    }
}
