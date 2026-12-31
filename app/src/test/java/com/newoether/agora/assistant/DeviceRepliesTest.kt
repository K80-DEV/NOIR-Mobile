package com.newoether.agora.assistant

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.viewmodel.AskUserController
import com.newoether.agora.viewmodel.GenerationContext
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DeviceRepliesTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val askUser = AskUserController()
    private val chat = mockk<GenerationContext>(relaxed = true) { every { conversationId } returns "chat" }
    private var open: List<StatusBarNotification>? = emptyList()
    private var locked = false
    private var chosen = setOf(TALK, OTHER)
    private val replies = DeviceReplies(
        app, DeviceContacts(app), DeviceQuestion(null, askUser, { false }) { id, arguments -> app.getString(id, *arguments) },
        { chosen }, { locked }, { true }, { open },
    )

    private fun shown(
        name: String, from: String, text: String, mutable: Boolean = true, canReply: Boolean = true, more: List<String> = emptyList(),
    ): StatusBarNotification {
        app.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel("c", "c", NotificationManager.IMPORTANCE_DEFAULT))
        val answer = PendingIntent.getBroadcast(
            app, from.hashCode(), Intent("reply.$from").setPackage(app.packageName),
            if (mutable) PendingIntent.FLAG_MUTABLE else PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(app, "c").setSmallIcon(android.R.drawable.ic_dialog_email)
            .setStyle(
                NotificationCompat.MessagingStyle(Person.Builder().setName("Me").build())
                    .addMessage(text, 1_000L, Person.Builder().setName(from).build())
                    .also { style -> more.forEachIndexed { index, next -> style.addMessage(next, 2_000L + index, null as Person?) } },
            )
            .setContentTitle(from)
            .apply {
                if (canReply) addAction(
                    NotificationCompat.Action.Builder(0, "Reply", answer).addRemoteInput(RemoteInput.Builder("text").build()).build(),
                )
            }.build()
        return mockk {
            every { key } returns "$name|$from"
            every { packageName } returns name
            every { this@mockk.notification } returns notification
        }
    }

    private suspend fun reply(to: String, text: String, app: String = "") =
        replies.reply(JSONObject().put("to", to).put("text", text).put("app", app), chat)

    private fun sent() = shadowOf(app).broadcastIntents.filter { it.action.orEmpty().startsWith("reply.") }
        .map { it.action!!.removePrefix("reply.") to RemoteInput.getResultsFromIntent(it)?.getCharSequence("text").toString() }

    @Test
    fun readsOnlyChosenAppsThatCanBeAnswered() = runBlocking {
        open = listOf(shown(TALK, "Anna Lee", "Where are you?"), shown("com.example.bank", "Bank", "Code 1234"), shown(TALK, "News", "Hi", canReply = false))
        val read = JSONArray(replies.read(JSONObject()))
        assertEquals(1, read.length())
        assertEquals("Anna Lee", read.getJSONObject(0).getString("chat"))
        val message = read.getJSONObject(0).getJSONArray("messages").getJSONObject(0)
        assertEquals("Anna Lee" to "Where are you?", message.getString("from") to message.getString("text"))
        chosen = emptySet()
        assertFalse(replies.ready)
        assertTrue(replies.read(JSONObject()).startsWith("No open message"))
    }

    @Test
    fun repliesThroughTheNotification() = runBlocking {
        open = listOf(shown(TALK, "Anna Lee", "Where are you?"), shown(TALK, "Tom", "Yo"))
        val result = reply("anna", "On my way")
        assertEquals(listOf("Anna Lee" to "On my way"), sent())
        // Nothing changed in the notification, so it does not claim more than it knows.
        assertTrue(result, result.contains("has not confirmed"))
    }

    @Test
    fun aNotificationThatLeavesMeansSent() = runBlocking {
        val anna = shown(TALK, "Anna Lee", "Where are you?")
        var asked = 0
        val leaving = DeviceReplies(
            app, DeviceContacts(app), DeviceQuestion(null, askUser, { false }) { id, arguments -> app.getString(id, *arguments) },
            { chosen }, { false }, { true }, { if (asked++ < 2) listOf(anna) else emptyList() },
        )
        assertTrue(leaving.reply(JSONObject().put("to", "Anna Lee").put("text", "Hi"), chat).startsWith("Sent to Anna Lee"))
    }

    @Test
    fun aLongChatConfirmsTheReplyToo() = runBlocking {
        val many = List(12) { "Message $it" }
        val before = shown(TALK, "Anna Lee", "Where are you?", more = many)
        val after = shown(TALK, "Anna Lee", "Where are you?", more = many + "Hi")
        val chatty = DeviceReplies(
            app, DeviceContacts(app), DeviceQuestion(null, askUser, { false }) { id, arguments -> app.getString(id, *arguments) },
            { chosen }, { false }, { true }, { listOf(if (sent().isEmpty()) before else after) },
        )
        assertEquals("Sent to Anna Lee in $TALK.", chatty.reply(JSONObject().put("to", "Anna Lee").put("text", "Hi"), chat))
        // The same words were there before, so they prove nothing.
        assertTrue(chatty.reply(JSONObject().put("to", "Anna Lee").put("text", "Message 11"), chat).contains("has not confirmed"))
    }

    @Test
    fun unclearOrMissingPeopleGetNothing() = runBlocking {
        open = listOf(shown(TALK, "Anna Lee", "Hi"), shown(OTHER, "Anna Lee", "Hi"), shown(TALK, "Annabel", "Hi"))
        assertTrue(reply("Anna Lee", "Hi").contains("not clear"))
        assertTrue(reply("Ann", "Hi").contains("no open message"))
        assertTrue(reply("?!", "Hi").contains("no open message"))
        assertTrue(reply(" ", "Hi").startsWith("Error"))
        assertEquals(emptyList<Any>(), sent())
        reply("Anna Lee", "Hi", app = OTHER)
        assertEquals(1, sent().size)
    }

    @Test
    fun nothingWhileLockedOrWithoutAWayToAnswer() = runBlocking {
        open = listOf(shown(TALK, "Anna Lee", "Hi", mutable = false))
        assertTrue(reply("Anna Lee", "Hi").contains("does not take replies"))
        locked = true
        assertTrue(reply("Anna Lee", "Hi").contains("locked"))
        assertTrue(replies.read(JSONObject()).contains("locked"))
        locked = false
        open = null
        assertTrue(reply("Anna Lee", "Hi").contains("not given access"))
        assertEquals(emptyList<Any>(), sent())
    }

    private companion object {
        const val TALK = "com.example.talk"
        const val OTHER = "com.example.other"
    }
}
