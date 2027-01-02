package com.newoether.agora.automation

import java.time.LocalDateTime
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The server reads the same file in its own tests. */
class ScheduleWordsTest {
    private val told = Json.parseToJsonElement(javaClass.getResource("/schedule_words.json")!!.readText()).jsonObject
    private val now = LocalDateTime.parse(told.getValue("now").jsonPrimitive.content)
    private fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.content

    @Test fun readsWhatTheServerReads() = told.getValue("read").jsonObject.forEach { (words, value) ->
        val want = value.jsonObject
        when (val read = ScheduleWords.read(words, now)) {
            is ScheduleWords.Read.Once -> assertEquals(words, want.text("once"), read.at.toString())
            is ScheduleWords.Read.In -> assertEquals(words, want.text("in"), read.minutes.toString())
            is ScheduleWords.Read.Cron -> {
                assertEquals(words, want.text("cron"), read.fields)
                val said = ScheduleWords.say(read.fields)
                want.text("say")?.let { assertEquals(words, it, said) }
                assertTrue("$said can be read again", ScheduleWords.read(said, now) is ScheduleWords.Read.Cron)
            }
        }
    }

    @Test fun refusesWhatIsNotClear() = told.getValue("unclear").jsonArray.forEach { words ->
        val read = runCatching { ScheduleWords.read(words.jsonPrimitive.content, now) }
        assertTrue("$words was read as ${read.getOrNull()}", read.exceptionOrNull() is IllegalArgumentException)
    }
}
