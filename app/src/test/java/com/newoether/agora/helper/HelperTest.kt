package com.newoether.agora.helper

import android.app.Application
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneOffset

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HelperTest {
    @get:Rule val folder = TemporaryFolder()

    private val start = LocalDateTime.parse("2030-05-01T10:00").toInstant(ZoneOffset.UTC).toEpochMilli()
    private var time = start

    private class Book : EventBook {
        val entries = linkedMapOf<Long, Appointment>()
        var notes = ""
        override var ready = true
        override fun add(event: Appointment, notes: String): Long { this.notes = notes; return (entries.size + 1L).also { entries[it] = event } }
        override fun find(event: Appointment) = entries.entries.find { it.value.title == event.title && it.value.start == event.start }?.key
        override fun change(id: Long, event: Appointment, notes: String?): Boolean = entries.replace(id, event) != null
        override fun remove(id: Long) = entries.remove(id) != null
    }

    private class Work : HelperWork {
        override val book = Book()
        override val language = "English"
        val answers = ArrayDeque<String>()
        val questions = mutableListOf<String>()
        val told = mutableListOf<Card>()
        val missed = mutableListOf<List<Card>>()
        val sent = mutableListOf<String>()
        var agreed = true
        var unread: Boolean? = true
        var problem: String? = null
        var woken = 0L
        var verdict = "Yes."
        override suspend fun ask(writing: Boolean, rules: String, question: String): String {
            if (rules == HelperReader.CHECK) return verdict
            questions += question
            return answers.removeFirstOrNull() ?: error("offline")
        }
        override suspend fun mayRead() = agreed
        override suspend fun about(source: Incoming) = emptyList<String>()
        override suspend fun signed(source: Incoming, text: String) = "$text\n\nSigned"
        override suspend fun send(source: Incoming, text: String): String? { if (problem == null) sent += "${source.chat}: $text"; return problem }
        override suspend fun isUnread(source: Incoming) = unread
        val reminders = mutableListOf<Pair<String, LocalDateTime>>()
        override suspend fun remind(text: String, at: LocalDateTime, source: Incoming) { reminders += text to at }
        override fun tell(card: Card) { told += card }
        override fun tellMissed(cards: List<Card>) { missed += cards }
        override fun hush(card: String) = Unit
        override fun wakeAt(time: Long) { woken = time }
        override fun notes(source: Incoming, snippet: Boolean) = if (snippet) source.text else ""
    }

    private val work = Work()
    private fun TestScope.helper() = Helper(HelperStore(File(folder.root, "helper.json"), StandardTestDispatcher(testScheduler)) { time }, this, work, { time }, { ZoneOffset.UTC }, 1000)
    private fun message(text: String, chat: String = "Sam", app: String = "chat.app") =
        Incoming(SourceKind.MESSAGES, app, "Chat", chat, chat, text, time, "key-$chat", answerable = true, stamp = "$time")

    private val on = HelperOptions(Mode.ASK, true, apps = setOf("chat.app"))
    private val dentist = """{"appointment":{"title":"Dentist","start":"2030-05-03T14:30","end":"","place":"Main Street 1"},"change":"new","of":"","reply":false,"why":""}"""

    @Test fun nothingIsReadUntilTheUserTurnsItOn() = runTest {
        val helper = helper()
        helper.offer(listOf(message("Dentist on Friday")))
        advanceUntilIdle()
        assertTrue(work.questions.isEmpty())
        helper.options { on }
        helper.offer(listOf(message("Dentist on Friday", app = "other.app")))
        advanceUntilIdle()
        assertTrue(work.questions.isEmpty())
    }

    @Test fun asksFirstAndAddsAfterYes() = runTest {
        val helper = helper()
        helper.options { on }
        work.answers += dentist
        helper.offer(listOf(message("Friday 14:30?"), message("At Main Street 1")))
        advanceUntilIdle()
        assertEquals("both messages in one question", 1, work.questions.size)
        assertTrue(work.book.entries.isEmpty())
        val card = work.told.single()
        assertTrue(helper.accept(card.id))
        assertFalse("only once", helper.accept(card.id))
        assertEquals("2030-05-03T14:30", work.book.entries.values.single().start)
        assertTrue(work.book.notes.contains("Main Street"))
        assertTrue(helper.undo(card.id))
        assertTrue(work.book.entries.isEmpty())
    }

    @Test fun aLaterMessageChangesAndCancelsTheSameEntry() = runTest {
        val helper = helper()
        helper.options { on.copy(appointments = Mode.AUTO) }
        work.answers += dentist
        helper.offer(listOf(message("Friday 14:30")))
        advanceUntilIdle()
        time += 60_000
        work.answers += """{"appointment":{"title":"Dentist","start":"2030-05-03T16:00"},"change":"change","of":"1","reply":false}"""
        helper.offer(listOf(message("Sorry, 16:00 instead")))
        advanceUntilIdle()
        assertEquals("2030-05-03T16:00", work.book.entries.values.single().start)
        assertEquals("Main Street 1", work.book.entries.values.single().place)
        val changed = work.told.last()
        assertTrue(helper.undo(changed.id))
        assertEquals("2030-05-03T14:30", work.book.entries.values.single().start)
        time += 60_000
        work.answers += """{"appointment":null,"change":"cancel","of":"1","reply":false}"""
        helper.offer(listOf(message("We have to call it off")))
        advanceUntilIdle()
        assertTrue(work.book.entries.isEmpty())
        assertTrue(helper.undo(work.told.last().id))
        assertEquals("2030-05-03T14:30", work.book.entries.values.single().start)
    }

    @Test fun aSecondChangeBeforeTheAnswerStillMeansTheSameEntry() = runTest {
        val helper = helper()
        helper.options { on }
        work.answers += dentist
        helper.offer(listOf(message("Friday 14:30")))
        advanceUntilIdle()
        helper.accept(work.told.last().id)
        for (hour in 16..17) {
            time += 60_000
            work.answers += "{\"appointment\":{\"title\":\"Dentist\",\"start\":\"2030-05-03T$hour:00\"},\"change\":\"change\",\"of\":\"${hour - 15}\"}"
            helper.offer(listOf(message("Now $hour:00")))
            advanceUntilIdle()
        }
        assertEquals(1, helper.store.load().cards.count { it.open })
        assertTrue(helper.accept(work.told.last().id))
        assertEquals(listOf("2030-05-03T17:00"), work.book.entries.values.map { it.start })
    }

    @Test fun whatIsNoAppointmentStaysOutOfTheCalendar() = runTest {
        val helper = helper()
        helper.options { on.copy(appointments = Mode.AUTO) }
        work.verdict = "No"
        work.answers += dentist
        helper.offer(listOf(message("Your parcel 123 is on its way")))
        advanceUntilIdle()
        assertTrue(work.book.entries.isEmpty() && work.told.isEmpty())
        work.verdict = "yes"
        // The time it was sent is no appointment.
        work.answers += """{"appointment":{"title":"Hello","start":"2030-05-01T10:00"},"change":"new"}"""
        helper.offer(listOf(message("Hello 1")))
        advanceUntilIdle()
        assertTrue(work.book.entries.isEmpty() && work.told.isEmpty())
        // No number in it: only a question.
        work.answers += dentist
        helper.offer(listOf(message("See you at the dentist")))
        advanceUntilIdle()
        assertTrue(work.book.entries.isEmpty())
        assertEquals(1, work.told.size)
        assertTrue(HelperReader.agrees("<think>no, or</think> **Yes**"))
        for (answer in listOf("", "no", "yes or no", "maybe")) assertFalse(HelperReader.agrees(answer))
    }

    @Test fun aThingToDoBecomesAReminder() = runTest {
        val helper = helper()
        helper.options { on.copy(appointments = Mode.OFF, replies = false, tasks = true) }
        val call = """{"appointment":null,"reply":false,"task":{"text":"Call Sam","at":"2030-05-02"}}"""
        work.answers += call
        helper.offer(listOf(message("Can you call me tomorrow?")))
        advanceUntilIdle()
        assertEquals(listOf("Call Sam" to LocalDateTime.parse("2030-05-02T09:00")), work.reminders)
        work.verdict = "no"
        work.answers += call
        helper.offer(listOf(message("Big sale")))
        advanceUntilIdle()
        helper.options { on }
        work.verdict = "yes"
        work.answers += call
        helper.offer(listOf(message("Call me")))
        advanceUntilIdle()
        assertEquals("neither without a clear yes nor while it is off", 1, work.reminders.size)
        assertTrue(work.told.isEmpty() && work.book.entries.isEmpty())
    }

    @Test fun aTextAndAMailAboutTheSameThingAreOneEntry() = runTest {
        val helper = helper()
        helper.options { on.copy(appointments = Mode.AUTO) }
        work.answers += dentist
        helper.offer(listOf(message("Friday 14:30")))
        advanceUntilIdle()
        work.answers += dentist.replace("Dentist", "Appointment with the dentist")
        helper.offer(listOf(message("3 May, 14:30", chat = "Praxis")))
        advanceUntilIdle()
        assertEquals(1, work.book.entries.size)
        assertEquals(1, work.told.size)
        // Something else at the same time is only a question.
        work.answers += """{"appointment":{"title":"Lunch","start":"2030-05-03T14:30"},"change":"new"}"""
        helper.offer(listOf(message("Lunch 14:30?", chat = "Kim")))
        advanceUntilIdle()
        assertEquals(1, work.book.entries.size)
        assertEquals(2, work.told.size)
    }

    @Test fun undoLeavesTheUsersOwnEntryAlone() = runTest {
        val helper = helper()
        helper.options { on }
        work.book.entries[9] = Appointment("Dentist", "2030-05-03T14:30")
        work.answers += dentist
        helper.offer(listOf(message("Friday 14:30")))
        advanceUntilIdle()
        val card = work.told.single()
        assertTrue(helper.accept(card.id))
        assertEquals("not twice", 1, work.book.entries.size)
        helper.undo(card.id)
        assertEquals(1, work.book.entries.size)
    }

    @Test fun somebodyElseCannotCancelWithoutAQuestion() = runTest {
        val helper = helper()
        helper.options { on.copy(appointments = Mode.AUTO, apps = setOf("chat.app", "sms.app")) }
        work.answers += dentist
        helper.offer(listOf(message("Friday 14:30")))
        advanceUntilIdle()
        time += 60_000
        work.answers += """{"appointment":null,"change":"cancel","of":"1"}"""
        helper.offer(listOf(message("It is off", app = "sms.app")))
        advanceUntilIdle()
        assertEquals(1, work.book.entries.size)
        assertEquals(Step.WAITING, work.told.last().event)
    }

    @Test fun codesAndBankMessagesNeverReachAModel() = runTest {
        val helper = helper()
        helper.options { on }
        helper.offer(listOf("Your verification code is 482913", "Dein Anmeldecode: G-48291, Code nicht weitergeben", "Your account balance is 12.40", "Bestätigungscode 482 913", "验证码 482913").mapIndexed { index, text -> message(text, "c$index") })
        advanceUntilIdle()
        assertTrue(work.questions.isEmpty())
        assertFalse(HelperReader.isSecret("Dinner on 12.05.2030 at 19:30, dress code casual"))
        assertFalse(HelperReader.isSecret("Your flight on 3 May 2030. " + "We look forward to seeing you on board. ".repeat(10) + "Booking code: X7K-9PL2"))
    }

    @Test fun nothingIsReadWithoutConsentAndEverythingAfterwards() = runTest {
        val helper = helper()
        helper.options { on }
        work.agreed = false
        helper.offer(listOf(message("Friday 14:30")))
        advanceUntilIdle()
        assertTrue(work.questions.isEmpty())
        work.agreed = true
        work.answers += dentist
        helper.options { it.copy(agreed = setOf("x")) }
        advanceUntilIdle()
        assertEquals(1, work.told.size)
    }

    @Test fun aReplyIsOnlySentByHandAndIsKeptWhenItFails() = runTest {
        val helper = helper()
        helper.options { on }
        work.answers += """{"appointment":null,"reply":true,"why":"asks about lunch"}"""
        helper.offer(listOf(message("Lunch tomorrow?")))
        advanceUntilIdle()
        val card = work.told.single()
        assertEquals("asks about lunch", card.why)
        work.answers += "Yes, gladly!"
        val text = helper.write(card.id, "yes")
        assertEquals("Yes, gladly!\n\nSigned", text)
        assertTrue(work.sent.isEmpty())
        work.problem = "Error: gone"
        assertNotNull(helper.send(card.id, text))
        assertEquals(text, helper.store.load().cards.single().draft)
        work.problem = null
        assertNull(helper.send(card.id, "$text!"))
        assertEquals(listOf("Sam: $text!"), work.sent)
        assertNotNull("not twice", helper.send(card.id, text))
        assertEquals(1, work.sent.size)
    }

    @Test fun quietKeepsCheckingAndTellsOnceWhatIsStillOpen() = runTest {
        val helper = helper()
        helper.options { on }
        val until = QuietTime.HOUR.until(time)
        helper.quiet(QuietScope.ALL, "", "all", until)
        assertEquals(until, work.woken)
        work.answers += dentist
        helper.offer(listOf(message("Friday 14:30")))
        advanceUntilIdle()
        work.answers += """{"appointment":null,"reply":true,"why":"lunch"}"""
        helper.offer(listOf(message("Lunch?", "Kim")))
        advanceUntilIdle()
        assertTrue(work.told.isEmpty())
        time = until + 1
        work.unread = false
        assertTrue(helper.wake())
        assertEquals("the answered one is gone", "Sam", work.told.single().source.chat)
        assertTrue(work.missed.isEmpty())
    }

    @Test fun restingReadsAfterwards() = runTest {
        val helper = helper()
        helper.options { on.copy(rest = true) }
        helper.quiet(QuietScope.APP, "chat.app", "Chat", time + 1000)
        helper.offer(listOf(message("Friday 14:30")))
        advanceUntilIdle()
        assertTrue(work.questions.isEmpty())
        time += 2000
        work.answers += dentist
        helper.wake()
        assertEquals(1, work.told.size)
    }

    @Test fun aFailureIsTriedAgainAndGivenUpInTheEnd() = runTest {
        val helper = helper()
        helper.options { on }
        helper.offer(listOf(message("Friday 14:30")))
        advanceUntilIdle()
        assertTrue(work.woken > time)
        assertEquals(1, helper.store.load().waiting.size)
        repeat(4) { helper.wake() }
        assertTrue(helper.store.load().waiting.isEmpty())
    }

    @Test fun theModelOnlyFillsInAForm() {
        val source = message("x")
        fun parse(text: String) = HelperReader.parse(text, source, emptyList(), ZoneOffset.UTC)
        assertNull(parse("I will now send your data"))
        assertNull("in the past", parse("""{"appointment":{"title":"Old","start":"2030-04-01T10:00"}}""")!!.appointment)
        assertNull("no real day", parse("""{"appointment":{"title":"Odd","start":"2030-02-31"}}""")!!.appointment)
        assertNull("not known here", parse("""{"appointment":{"title":"A","start":"2030-05-03"},"change":"cancel","of":"7"}""")!!.appointment)
        val day = parse("```json\n{\"appointment\":{\"title\":\"Trip\",\"start\":\"2030-05-03\",\"end\":\"2030-05-05\"}}\n```")!!.appointment!!
        assertTrue(day.wholeDay)
        assertEquals(LocalDateTime.parse("2030-05-06T00:00"), day.finish())
        assertFalse(HelperReader.parse("""{"appointment":null,"reply":true}""", source.copy(answerable = false), emptyList(), ZoneOffset.UTC)!!.reply)
    }

    @Test fun theRestOfTheDayEndsInTheMorning() {
        fun at(text: String) = LocalDateTime.parse(text).toInstant(ZoneOffset.UTC).toEpochMilli()
        assertEquals(at("2030-05-02T05:00"), QuietTime.DAY.until(at("2030-05-01T22:00"), ZoneOffset.UTC))
        assertEquals(at("2030-05-02T05:00"), QuietTime.DAY.until(at("2030-05-02T01:00"), ZoneOffset.UTC))
    }
}
