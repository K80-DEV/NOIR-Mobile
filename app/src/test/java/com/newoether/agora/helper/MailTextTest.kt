package com.newoether.agora.helper

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The answers as the connectors give them. */
class MailTextTest {
    private val none = JsonObject(emptyMap())
    private fun MailText.Message.all() = listOf(sender, address, subject, text)

    @Test fun everyServiceIsUnderstood() {
        val wanted = listOf("Sam Doe", "sam@example.org", "Lunch", "Friday at 1?")
        val answers = mapOf(
            "gmail" to """{"id":"1","thread_id":"t9","from":"Sam Doe <sam@example.org>","to":"me@example.org","subject":"Lunch","message-id":"<a@b>","text":"Friday at 1?"}""",
            "outlook" to """{"subject":"Lunch","from.emailAddress":{"name":"Sam Doe","address":"sam@example.org"},"toRecipients":[{"emailAddress":{"address":"me@example.org"}}],"body.content":"Friday at 1?"}""",
            "imap" to """{"id":7,"from":"\"Sam Doe\" <sam@example.org>","to":"me@example.org","subject":"Lunch","text":"Friday at 1?\n> older","attachments":[]}""",
            "jmap" to """{"id":"M1","subject":"Lunch","from":[{"name":"Sam Doe","email":"sam@example.org"}],"to":[{"email":"me@example.org"}],"messageId":["a@b"],"bodyValues":{"1":{"value":"Friday at 1?"}}}""",
        )
        for ((name, answer) in answers) assertEquals(name, wanted, MailText.message(answer, none)!!.all())
        assertEquals("t9", MailText.message(answers.getValue("gmail"), none)!!.thread)
        assertEquals("a@b", MailText.message(answers.getValue("jmap"), none)!!.messageId)
    }

    @Test fun aMailThatWasCutOffIsStillRead() {
        val row = Json.parseToJsonElement("""{"id":"M1","subject":"Lunch","from":[{"email":"sam@example.org"}]}""").jsonObject
        for (end in listOf("Friday", "Friday\\", "Friday\\u00")) {
            val message = MailText.message("{\"bodyValues\":{\"1\":{\"value\":\"$end\n[Cut after 30000 of 60000 characters. Name fields, filter or ask for a smaller page.]", row)!!
            assertEquals(listOf("sam@example.org", "sam@example.org", "Lunch", "Friday"), message.all())
        }
        assertNull(MailText.message("(HTTP 200) nothing", none))
    }

    @Test fun listsAreFoundWhereverTheyAre() {
        fun ids(text: String) = MailText.rows(MailText.whole(text)!!).orEmpty().map { it["id"].toString() }
        assertEquals(listOf("5", "4"), ids("""{"found":2,"mails":[{"id":5},{"id":4}]}"""))
        assertEquals(listOf("\"a\""), ids("""{"@odata.context":"x","value":[{"id":"a"}]}"""))
        assertTrue(ids("""{"found":0,"mails":[]}""").isEmpty())
    }
}
