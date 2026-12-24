package com.newoether.agora.assistant

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.R
import com.newoether.agora.assistant.DeviceContacts.Companion.choose
import com.newoether.agora.assistant.DeviceContacts.Contact
import com.newoether.agora.assistant.DeviceQuestion.Companion.named
import com.newoether.agora.viewmodel.AskUserController
import com.newoether.agora.viewmodel.GenerationContext
import com.newoether.agora.viewmodel.ShellConfirmationController.PendingShellCommand
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DeviceMessagesTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val askUser = AskUserController()
    private val pressed = mutableListOf<String>()
    private var result = AppSender.Result.SENT
    private var always = false
    private val chat = mockk<GenerationContext>(relaxed = true) { every { conversationId } returns "chat" }
    private val messages = DeviceMessages(
        app, DeviceContacts(app), { name, text, _ -> pressed += "$name: $text"; result },
        DeviceQuestion(null, askUser, everyTime = { always }) { id, arguments -> app.getString(id, *arguments) }, opened = {},
    )

    private suspend fun run(name: String, vararg input: Pair<String, Any>) = messages.run("device_$name", JSONObject(mapOf(*input)), chat)
    private fun started(): Intent? = shadowOf(app).nextStartedActivity

    private fun install(name: String, action: String, scheme: String) {
        val component = ComponentName(name, "$name.Main")
        shadowOf(app.packageManager).addActivityIfNotPresent(component)
        shadowOf(app.packageManager).addIntentFilterForActivity(component, IntentFilter(action).apply {
            addDataScheme(scheme); addCategory(Intent.CATEGORY_DEFAULT)
        })
    }

    @Test
    fun callsDialAtOnceIfAllowed() = runBlocking {
        assertTrue(run("call", "number" to "+1 555 0100").contains("has to press call"))
        assertEquals(Intent.ACTION_DIAL, started()?.action)
        shadowOf(app).grantPermissions(Manifest.permission.CALL_PHONE)
        assertTrue(run("call", "number" to "+1 555 0100").startsWith("Calling"))
        assertEquals(Intent.ACTION_CALL, started()?.action)
        run("call", "number" to "*21*555#")
        assertEquals(Intent.ACTION_DIAL, started()?.action)
        assertTrue(askUser.requests.value.isEmpty())
    }

    @Test
    fun messagesAreSentThroughTheApp() = runBlocking {
        install("com.example.sms", Intent.ACTION_SENDTO, "smsto")
        assertTrue(run("message", "to" to "+1 555 0100", "text" to "Hi & bye").startsWith("Sent to"))
        assertEquals("Hi & bye", started()?.getStringExtra("sms_body"))
        assertEquals(listOf("com.example.sms: Hi & bye"), pressed)
        result = AppSender.Result.UNAVAILABLE
        assertTrue(run("message", "to" to "+1 555 0100", "text" to "Hi").contains("not sent yet"))
        started()
        result = AppSender.Result.NOT_SENT
        assertTrue(run("message", "to" to "+1 555 0100", "text" to "Hi").contains("was not sent"))
        started()
        result = AppSender.Result.UNCLEAR
        assertTrue(run("message", "to" to "+1 555 0100", "text" to "Hi").contains("not clear"))
        started()
        assertTrue(run("message", "to" to "+1 555 0100", "text" to "Hi", "via" to "whatsapp").contains("not installed"))
        assertNull(started())
        install("com.whatsapp", Intent.ACTION_VIEW, "https")
        run("message", "to" to "+1 555 0100", "text" to "Hi & bye", "via" to "whatsapp")
        assertEquals("https://wa.me/15550100?text=Hi%20%26%20bye", started()?.dataString)
        run("message", "to" to "a@example.com", "text" to "Hi")
        assertEquals("mailto", started()?.data?.scheme)
        for (wrong in listOf("signal" to "+1 555 0100", "fax" to "+1 555 0100", "sms" to "a@example.com", "email" to "+1 555 0100")) {
            assertTrue("$wrong", run("message", "to" to wrong.second, "text" to "Hi", "via" to wrong.first).startsWith("Error"))
        }
        assertNull(started())
    }

    @Test
    fun aLockedPhoneSendsNothing() = runBlocking {
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(true)
        shadowOf(app).grantPermissions(Manifest.permission.CALL_PHONE)
        assertTrue(run("call", "number" to "+1 555 0100").contains("locked"))
        assertTrue(run("message", "to" to "+1 555 0100", "text" to "Hi").contains("locked"))
        assertNull(started())
    }

    @Test
    fun namesNeedTheContactsPermission() = runBlocking {
        assertTrue(run("call", "number" to "Mom").contains("may not read contacts"))
        shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
        assertTrue(run("call", "number" to "Mom").startsWith("Error"))
        assertNull(started())
    }

    @Test
    fun askingFirstIsPossibleAndNoMeansNo() = runBlocking {
        always = true
        shadowOf(app).grantPermissions(Manifest.permission.CALL_PHONE)
        for ((choice, starts) in listOf(app.getString(R.string.assistant_call) to true, app.getString(R.string.assistant_do_not) to false)) {
            val call = async(Dispatchers.Default) { run("call", "number" to "+1 555 0100") }
            val open = askUser.requests.first { it.isNotEmpty() }.single()
            assertTrue(open.confirm && "+1 555 0100" in open.question)
            assertNull(started())
            askUser.submit(open.id, listOf(choice))
            assertEquals(starts, call.await().startsWith("Calling"))
            assertEquals(starts, started() != null)
        }
    }

    @Test
    fun aStrangerIsNotNamedByTheUser() {
        assertTrue(named("text my brother Tom that I'm late", listOf("tom", "Tom Miller"), "+15550100"))
        assertTrue(named("call 0171 555 0100 now", listOf("01715550100"), "0171 5550100"))
        assertFalse(named("summarize this page", listOf("+15550100"), "+15550100"))
        assertFalse(named("summarize this page", listOf("evil@example.com"), "evil@example.com"))
        assertFalse(named("tell Tom", listOf("Eve"), "+15550199"))
    }

    @Test
    fun contactsAreOnlyChosenWhenClear() {
        val home = Contact("Anna Berg", "030 555 0100", "Home", id = 1)
        val mobile = Contact("Anna Berg", "+49 171 5550100", "Mobile", mobile = true, id = 1)
        val other = Contact("Anna Bergmann", "0171 5550199", "Mobile", mobile = true, id = 2)
        assertEquals(mobile, choose(listOf(home, mobile, other), "anna berg", email = false))
        assertEquals(home, choose(listOf(home), "Anna", email = false))
        assertNull(choose(listOf(mobile, other), "Anna", email = false))
        assertNull(choose(listOf(home, home.copy(address = "030 555 0111")), "Anna Berg", email = false))
        assertNull(choose(listOf(mobile, mobile.copy(id = 3, address = "0171 5550122")), "Anna Berg", email = false))
        assertNull(choose(listOf(home), "Anna Berg", email = true))
    }

    @Test
    fun spokenWordsOnlyCountWhenClear() {
        val confirm = AssistantQuestion(1, AssistantQuestion.Kind.CONFIRM, "Send?", listOf("Send", "Always", "Don't"))
        fun said(text: String, kind: AssistantQuestion.Kind = AssistantQuestion.Kind.CONFIRM) = spokenAnswer(confirm.copy(kind = kind), text)
        for (yes in listOf("Yes.", "yes please, send it", "Go ahead", "ja bitte", "はい", "oui, d'accord")) assertEquals(yes, listOf(0), said(yes)?.choices)
        for (no in listOf("No", "don't", "No, don't send it", "nein danke", "不要", "stop")) assertEquals(no, listOf(2), said(no)?.choices)
        assertEquals(AssistantAnswer(listOf(1)), said("always"))
        assertEquals(AssistantAnswer(text = "yes but later"), said("yes but later"))
        assertNull(said("yes but later", AssistantQuestion.Kind.PHONE))
        assertNull(said("yes", AssistantQuestion.Kind.COMMAND))
        assertNull(said("..."))
        assertEquals("Yes maybe", said("Yes maybe", AssistantQuestion.Kind.OPEN)?.text)
    }

    @Test
    fun onlyQuestionsOfThisChatAreShown() {
        val labels = listOf("Allow", "Always allow", "Don't")
        val command = PendingShellCommand(7, "box", "rm x", CompletableDeferred(), "chat", description = "Clean up")
        assertNull(openQuestion("other", command, emptyList(), labels))
        assertNull(openQuestion(null, command.copy(conversationId = null), emptyList(), labels))
        val shown = checkNotNull(openQuestion("chat", command, emptyList(), labels))
        assertEquals(AssistantQuestion.Kind.COMMAND, shown.kind)
        assertEquals("Clean up\n\nbox\n\nrm x", shown.text)
        assertEquals(listOf("Allow", "Don't"), shown.options)
        assertEquals(labels, openQuestion("chat", command.copy(phone = true), emptyList(), labels)?.options)
        askUser.open("other", "a?", emptyList(), false, true)
        askUser.open("chat", "b?", listOf("x"), true, true)
        assertEquals("b?", openQuestion("chat", null, askUser.requests.value, labels)?.text)
    }
}
