package com.newoether.agora.planner

import android.app.Application
import com.newoether.agora.reminders.Reminder
import com.newoether.agora.reminders.Reminders
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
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
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PlannerTest {
    @get:Rule val folder = TemporaryFolder()
    private fun at(text: String) = LocalDateTime.parse(text)
    private var time = at("2030-01-07T08:00")
    private val shown = mutableListOf<Reminder>()
    private val reminders by lazy { Reminders(File(folder.root, "r.json"), { }, { shown += it }, { }, { time.toInstant(ZoneOffset.UTC).toEpochMilli() }, { ZoneOffset.UTC }) }
    private fun make() = Planner(File(folder.root, "p.json"), reminders)
    private fun days(rule: String, start: String, until: String) = PlanRule.of(rule, LocalDate.parse(start))!!.starts(LocalDate.parse(start).atTime(9, 0), at("${start}T00:00"), at("${until}T00:00")).map { it.toLocalDate().toString() }

    @Test fun rulesGiveTheRightDays() {
        assertEquals(listOf("2030-01-07", "2030-01-09", "2030-01-21", "2030-01-23"), days("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO,WE", "2030-01-07", "2030-02-01"))
        assertEquals("the second Tuesday", listOf("2030-01-08", "2030-02-12", "2030-03-12"), days("FREQ=MONTHLY;BYDAY=2TU", "2030-01-08", "2030-04-01"))
        assertEquals("the last day", listOf("2030-01-31", "2030-02-28", "2030-03-31"), days("FREQ=MONTHLY;BYMONTHDAY=-1", "2030-01-31", "2030-04-01"))
        assertEquals("no 31st in February", listOf("2030-01-31", "2030-03-31"), days("FREQ=MONTHLY", "2030-01-31", "2030-04-05"))
        assertEquals(3, days("FREQ=DAILY;COUNT=3", "2030-01-01", "2031-01-01").size)
        assertEquals(2, days("FREQ=DAILY;UNTIL=20300102T235959Z", "2030-01-01", "2031-01-01").size)
        assertEquals(listOf("2028-02-29", "2032-02-29"), days("FREQ=YEARLY", "2028-02-29", "2033-01-01"))
        for (odd in listOf("FREQ=HOURLY", "FREQ=MONTHLY;BYDAY=MO;BYSETPOS=1", "FREQ=WEEKLY;BYDAY=XX", "nonsense", "FREQ=DAILY;INTERVAL=0")) assertNull(odd, PlanRule.of(odd, LocalDate.parse("2030-01-01")))
    }

    @Test fun aRepeatingEventIsThereOnEachDayButNotOnThoseLeftOut() {
        val event = PlanEvent(1, "Class", "2030-01-07T18:00", "2030-01-07T19:30", rule = "FREQ=WEEKLY", skip = setOf("2030-01-14"))
        val found = listOf(event).between(at("2030-01-08T00:00"), at("2030-01-29T00:00"))
        assertEquals(listOf("2030-01-21T18:00" to "2030-01-21T19:30", "2030-01-28T18:00" to "2030-01-28T19:30"), found.map { it.start to it.end })
        val trip = PlanEvent(2, "Trip", "2030-01-05", "2030-01-09")
        assertEquals("one that began before", 1, listOf(trip).between(at("2030-01-08T00:00"), at("2030-01-09T00:00")).size)
        assertTrue(listOf(trip).between(at("2030-01-10T00:00"), at("2030-01-11T00:00")).isEmpty())
    }

    @Test fun remindersFollowTheEventAndTheToDo() = runTest {
        val planner = make()
        val id = planner.put(PlanEvent(0, "Class", "2030-01-07T18:00", rule = "FREQ=WEEKLY", alert = 30))
        val todo = planner.put(Todo(0, "Pay rent", due = "2030-01-07T12:00"))
        planner.plan()
        assertEquals(listOf("2030-01-07T12:00", "2030-01-07T17:30"), reminders.all().map { it.at })
        time = at("2030-01-07T17:30")
        reminders.due(); planner.plan()
        assertEquals(listOf("Pay rent", "Class"), shown.map { it.text })
        assertTrue("the next week", reminders.all().any { it.planned && it.at == "2030-01-14T17:30" })
        val told = reminders.all().single { it.told && it.text == "Pay rent" }
        planner.answered(reminders.done(told.id)); planner.plan()
        assertTrue(planner.load().todos.single { it.id == todo }.done)
        val lesson = reminders.all().single { it.told }
        reminders.later(lesson.id, at("2030-01-07T17:50")); planner.plan()
        assertTrue("a snoozed one stays", reminders.all().any { it.at == "2030-01-07T17:50" })
        planner.remove(id); planner.plan()
        assertTrue(reminders.all().isEmpty())
    }

    @Test fun aFileComesBackAsItWas() {
        val zone = ZoneId.of("Europe/Berlin")
        val events = listOf(
            PlanEvent(1, "Lunch; with, Sam \\ é" + "ü".repeat(60), "2030-07-01T12:00", "2030-07-01T13:00", "Main Street 1", "Bring\ncake", alert = 10, uid = "a"),
            PlanEvent(2, "Trip", "2030-07-05", "2030-07-07", uid = "b"), PlanEvent(3, "Class", "2030-01-07T18:00", "2030-01-07T19:00", rule = "FREQ=WEEKLY;BYDAY=MO", skip = setOf("2030-01-14"), uid = "c"),
        )
        val todos = listOf(Todo(4, "Milk", "shopping", "2030-07-02", uid = "d"), Todo(5, "Call", due = "2030-07-02T10:00", done = true, uid = "e"))
        val text = Ics.write(events, todos, zone)
        assertTrue(text.split("\r\n").all { it.encodeToByteArray().size <= 75 })
        val back = Ics.read(text, zone)!!
        assertEquals(events.map { it.copy(id = 0) }, back.events)
        assertEquals(todos.map { it.copy(id = 0) }, back.todos)
        val planner = make()
        planner.bring(back); planner.bring(back)
        assertEquals("never twice", 3 to 2, planner.load().events.size to planner.load().todos.size)
        assertEquals(planner.load(), make().load())
    }

    @Test fun aFileOfAnotherCalendarIsRead() {
        val text = """
            BEGIN:VCALENDAR
            BEGIN:VEVENT
            UID:1
            DTSTART;TZID="America/New_York":20300107T090000
            DURATION:PT1H30M
            RRULE:FREQ=WEEKLY
            SUMMARY:Stand
             -up
            BEGIN:VALARM
            TRIGGER:-P1D
            DESCRIPTION:other text
            END:VALARM
            END:VEVENT
            BEGIN:VEVENT
            UID:1
            RECURRENCE-ID:20300114T140000Z
            DTSTART:20300115T140000Z
            SUMMARY:Stand-up moved
            END:VEVENT
            BEGIN:VEVENT
            UID:2
            STATUS:CANCELLED
            DTSTART:20300107T090000Z
            SUMMARY:Gone
            END:VEVENT
            BEGIN:VEVENT
            UID:3
            DTSTART:20300107T090000Z
            RRULE:FREQ=MONTHLY;BYDAY=MO;BYSETPOS=2
            SUMMARY:Odd
            END:VEVENT
            BEGIN:VEVENT
            UID:4
            DTSTART:not a time
            END:VEVENT
            END:VCALENDAR
        """.trimIndent()
        val read = Ics.read(text, ZoneOffset.UTC)!!
        assertEquals(listOf("Stand-up", "Stand-up moved", "Odd"), read.events.map { it.title })
        val first = read.events.first()
        assertEquals("2030-01-07T14:00" to "2030-01-07T15:30", first.start to first.end)
        assertEquals(1440, first.alert)
        assertEquals(setOf("2030-01-14"), first.skip)
        assertEquals(1, read.odd)
        assertEquals("", read.events.last().rule)
        assertNull(Ics.read("hello"))
        assertNotNull(Ics.read("BEGIN:VCALENDAR\nBEGIN:VEVENT\nSUMMARY:cut off"))
    }

    @Test fun theAgentKeepsTheListsOfTheUser() = runTest {
        val planner = make()
        suspend fun todo(json: String) = planner.todoTool(JSONObject(json))
        todo("""{"action":"add","text":"Milk\n- Bread","list":"Shopping"}""")
        todo("""{"action":"add","text":"Eggs","list":"shopping"}""")
        assertEquals(setOf("Shopping"), planner.load().todos.map { it.list }.toSet())
        assertTrue(todo("""{"action":"done","text":"milk"}""").contains("[x] Milk"))
        assertFalse(todo("""{"action":"list"}""").contains("Milk"))
        assertTrue(todo("""{"action":"remove","text":"nothing"}""").startsWith("Error"))
        assertTrue(todo("""{"action":"add","text":"x","due":"soon"}""").startsWith("Error"))
        assertTrue(planner.addTool(JSONObject("""{"title":"Dentist","start":"2030-01-08T10:00","end":"2030-01-08T11:00"}""")).contains("saved"))
        val id = planner.load().events.single().id
        assertTrue(planner.agenda(JSONObject("""{"from":"2030-01-08"}"""), LocalDate.parse("2030-01-07")).toString().contains("$id"))
        planner.changeTool(JSONObject("""{"action":"change","id":$id,"start":"2030-01-09T14:00"}"""))
        assertEquals("2030-01-09T14:00" to "2030-01-09T15:00", planner.load().events.single().let { it.start to it.end })
        planner.changeTool(JSONObject("""{"action":"remove","id":$id}"""))
        assertTrue(planner.load().events.isEmpty())
        assertNull(planner.agenda(JSONObject(), LocalDate.parse("2030-01-07")))
    }

    @Test fun theLastMomentOfARuleIsMeantInItsOwnTimeZone() {
        val york = ZoneId.of("America/New_York")
        fun last(rule: String, whole: Boolean = false) = PlanRule.of(rule, LocalDate.parse("2030-01-07"), whole, york)!!
            .starts(at(if (whole) "2030-01-07T00:00" else "2030-01-07T18:00"), at("2030-01-01T00:00"), at("2030-02-01T00:00")).last().toLocalDate().toString()
        assertEquals("the end of the 9th in New York", "2030-01-09", last("FREQ=DAILY;UNTIL=20300110T045959Z"))
        assertEquals("exactly the last one", "2030-01-09", last("FREQ=DAILY;UNTIL=20300109T230000Z"))
        assertEquals("2030-01-10", last("FREQ=DAILY;UNTIL=20300110"))
        assertEquals("2030-01-10", last("FREQ=DAILY;UNTIL=20300110T000000Z", whole = true))
    }

    @Test fun theAgentMovesOneDayOrAllButNeverGuessesWhich() = runTest {
        val planner = make()
        val id = planner.put(PlanEvent(0, "Class", "2030-01-07T18:00", "2030-01-07T19:00", rule = "FREQ=WEEKLY", uid = "x"))
        suspend fun ask(more: String) = planner.changeTool(JSONObject("""{"id":$id,$more}"""))
        fun month() = planner.load().events.between(at("2030-01-01T00:00"), at("2030-02-01T00:00")).map { it.start }
        val before = month()
        for (unclear in listOf(""""action":"change","start":"2030-01-22T18:00"""", """"action":"remove"""", """"action":"change","day":"2030-01-08","start":"2030-01-22T18:00"""")) assertTrue(unclear, ask(unclear).startsWith("Error"))
        assertEquals(before, month())
        ask(""""action":"change","day":"2030-01-21","start":"2030-01-22T17:00"""")
        assertEquals(listOf("2030-01-07T18:00", "2030-01-14T18:00", "2030-01-22T17:00", "2030-01-28T18:00"), month())
        assertEquals("2030-01-22T18:00", planner.load().events.single { it.rule.isEmpty() }.end)
        ask(""""action":"change","day":"all","start":"2030-01-28T20:00","end":"2030-01-28T21:30"""")
        assertEquals(listOf("2030-01-07T20:00", "2030-01-14T20:00", "2030-01-22T17:00", "2030-01-28T20:00"), month())
        assertEquals("2030-01-07T21:30", planner.load().events.single { it.rule.isNotEmpty() }.end)
        ask(""""action":"change","day":"all","start":"2030-01-15T20:00"""")
        assertEquals("all on Tuesday, and the one left out stays left out", listOf("2030-01-08T20:00", "2030-01-15T20:00", "2030-01-22T17:00", "2030-01-29T20:00"), month())
        ask(""""action":"remove","day":"all"""")
        assertEquals(listOf("2030-01-22T17:00"), month())
        val fixed = planner.put(PlanEvent(0, "Gym", "2030-01-07T18:00", rule = "FREQ=WEEKLY;BYDAY=MO,WE"))
        assertTrue(planner.changeTool(JSONObject("""{"action":"change","id":$fixed,"day":"all","start":"2030-01-08T18:00"}""")).startsWith("Error"))
    }

    @Test fun anEventThatWasWrittenDownLateGetsItsOwnReminderBackWhenItMoves() = runTest {
        val planner = make()
        val id = planner.put(PlanEvent(0, "Visit", "2030-01-07T08:20", alert = 30))
        planner.plan()
        assertEquals("2030-01-07T08:20", reminders.all().single().at)
        planner.changeTool(JSONObject("""{"action":"change","id":$id,"start":"2030-01-09T10:00"}"""))
        assertEquals("2030-01-09T09:30", reminders.all().single().at)
    }

    @Test fun aToDoCanBeOpenedAgainByName() = runTest {
        val planner = make()
        planner.put(Todo(0, "Milk", done = true))
        planner.todoTool(JSONObject("""{"action":"open","text":"milk"}"""))
        assertFalse(planner.load().todos.single().done)
    }
}
