package com.newoether.agora.reminders

import android.app.Application
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RemindersTest {
    @get:Rule val folder = TemporaryFolder()
    private fun at(text: String) = LocalDateTime.parse(text)
    private fun millis(text: String) = at(text).toInstant(ZoneOffset.UTC).toEpochMilli()
    private var time = millis("2030-01-31T10:00")
    private var armed: Long? = null
    private val shown = mutableListOf<Reminder>()
    private val hidden = mutableListOf<String>()
    private fun make() = Reminders(File(folder.root, "r.json"), { armed = it }, { shown += it }, { hidden += it }, { time }, { ZoneOffset.UTC })

    @Test fun tellsOnceAndIsGoneWhenDone() = runTest {
        val it = make()
        it.add("Call Sam", at("2030-01-31T11:00"))
        assertEquals(millis("2030-01-31T11:00"), armed)
        it.due()
        assertTrue(shown.isEmpty())
        // The phone was off, and NOIR starts anew.
        time = millis("2030-01-31T15:00")
        val again = make()
        again.due()
        again.due()
        assertEquals("Call Sam", shown.single().text)
        assertNull(armed)
        again.later(shown.single().id, at("2030-02-01T09:00"))
        assertEquals(millis("2030-02-01T09:00"), armed)
        again.done(again.all().single().id)
        assertTrue(make().all().isEmpty())
    }

    @Test fun whatComesAgainKeepsItsDay() = runTest {
        val it = make()
        val rent = it.add("Rent", at("2030-01-31T11:00"), Repeat.MONTHLY)
        time = millis("2030-01-31T11:00"); it.due()
        assertEquals("2030-02-28T11:00", it.all().single().at)
        time = millis("2030-02-28T11:00"); it.due()
        assertEquals("2030-03-31T11:00", it.all().single().at)
        it.done(rent.id)
        assertEquals("only this time is done", 1, it.all().size)
        assertEquals(2, shown.size)
    }

    @Test fun aBackupDoesNotRingForWhatIsOver() = runTest {
        val it = make()
        it.restore(listOf(
            Reminder("a", "Long ago", "2030-01-02T09:00"), Reminder("b", "Rent", "2030-01-01T11:00", Repeat.MONTHLY, day = 1), Reminder("c", "Soon", "2030-01-31T12:00"),
        ))
        it.due()
        assertTrue(shown.isEmpty())
        assertEquals(listOf("2030-01-02T09:00", "2030-01-31T12:00", "2030-02-01T11:00"), it.all().map { one -> one.at })
        assertEquals(millis("2030-01-31T12:00"), armed)
    }

    @Test fun theSameFromTwoMessagesIsThereOnce() = runTest {
        val it = make()
        it.add("Call Sam", at("2030-02-01T09:00"), from = "Chat")
        it.add("Call Sam back", at("2030-02-01T10:00"), from = "Mail")
        it.add("Call Kim", at("2030-02-01T09:00"), from = "Mail")
        assertEquals(listOf("Call Kim", "Call Sam"), it.all().map { one -> one.text }.sorted())
    }

    @Test fun theAgentSetsListsAndRemoves() = runTest {
        val it = make()
        suspend fun ask(json: String) = it.tool(JSONObject(json), exact = true)
        assertTrue(ask("""{"action":"set","text":"Drink water","in_minutes":5}""").contains("2030-01-31T10:05"))
        assertTrue(ask("""{"text":"Contact Sam","at":"2030-02-02"}""").contains("2030-02-02T09:00"))
        for (wrong in listOf("""{"text":"x"}""", """{"text":"x","at":"2020-01-01T10:00"}""", """{"at":"2030-02-02"}""", """{"action":"done"}""", """{"text":"x","in_minutes":5,"repeat":"often"}"""))
            assertTrue(wrong, ask(wrong).startsWith("Error"))
        val water = it.all().single { one -> one.text == "Drink water" }.number
        assertTrue(ask("""{"action":"list"}""").contains("$water. Drink water"))
        assertTrue(ask("""{"action":"snooze","number":$water,"in_minutes":60}""").contains("2030-01-31T11:00"))
        assertEquals("Removed: Contact Sam.", ask("""{"action":"remove","text":"sam"}"""))
        assertEquals("Done: Drink water.", ask("""{"action":"done","number":$water}"""))
        assertEquals("There are no reminders.", ask("""{"action":"list"}"""))
    }

    @Test fun aNumberMeansTheSameOneWhateverIsRemovedBefore() = runTest {
        val it = make()
        val all = (1..4).map { n -> it.add("Thing $n", at("2030-02-0${n}T09:00")) }
        assertEquals("the same after it was read again", all.map { one -> one.number }, make().all().map { one -> one.number })
        for (n in listOf(0, 2)) assertTrue(it.tool(JSONObject().put("action", "remove").put("number", all[n].number).put("text", all[n].text), true).startsWith("Removed"))
        assertEquals(listOf("Thing 2", "Thing 4"), it.all().map { one -> one.text })
        assertTrue("a place in the list is no number", it.tool(JSONObject("""{"action":"remove","number":1}"""), true).startsWith("Error"))
        assertEquals(2, it.all().size)
    }

    @Test fun whatIsNotDoneIsShownAgainAfterThePhoneRestarted() = runTest {
        val it = make()
        val once = it.add("Call Sam", at("2030-01-31T11:00"))
        val daily = it.add("Pills", at("2030-01-31T11:00"), Repeat.DAILY)
        it.add("Later", at("2030-02-05T11:00"))
        time = millis("2030-01-31T12:00")
        it.due()
        shown.clear()
        make().again()
        assertEquals(setOf(once.id, daily.id), shown.map { one -> one.id }.toSet())
        shown.clear()
        it.done(once.id)
        it.done(daily.id)
        make().again()
        assertTrue(shown.isEmpty())
        assertEquals("the daily one goes on", "2030-02-01T11:00", it.all().first { one -> one.id == daily.id }.at)
    }
}
