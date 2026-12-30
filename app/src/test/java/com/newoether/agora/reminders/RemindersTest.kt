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
        assertTrue(ask("""{"action":"list"}""").contains("2. Contact Sam"))
        assertTrue(ask("""{"action":"snooze","number":1,"in_minutes":60}""").contains("2030-01-31T11:00"))
        assertEquals("Removed: Contact Sam.", ask("""{"action":"remove","text":"sam"}"""))
        assertEquals("Done: Drink water.", ask("""{"action":"done","number":1}"""))
        assertEquals("There are no reminders.", ask("""{"action":"list"}"""))
    }
}
