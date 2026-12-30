package com.newoether.agora.assistant

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.provider.AlarmClock
import android.provider.CalendarContract
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.viewmodel.GenerationContext
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.test.resetMain
import io.mockk.verify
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
class DeviceActionsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var opened = 0
    private val actions = DeviceActions(app) { opened++ }

    private fun run(name: String, vararg input: Pair<String, Any>) =
        actions.run("device_$name", JSONObject(mapOf(*input)))

    private fun started(): Intent? = shadowOf(app).nextStartedActivity

    @Test
    fun alarmsGoToTheClockAndKeepThePanelOpen() {
        run("alarm", "hour" to 6, "minute" to 30, "label" to "Up", "days" to "mon, Friday")
        val intent = checkNotNull(started())
        assertEquals(AlarmClock.ACTION_SET_ALARM, intent.action)
        assertEquals(6, intent.getIntExtra(AlarmClock.EXTRA_HOUR, -1))
        assertEquals(listOf(2, 6), intent.getIntegerArrayListExtra(AlarmClock.EXTRA_DAYS))
        assertEquals(0, opened)
        assertTrue(run("alarm", "hour" to 24, "minute" to 0).startsWith("Error"))
        assertTrue(run("timer", "seconds" to 0).startsWith("Error"))
        assertNull(started())
    }

    private fun intentFor(name: String, vararg input: Pair<String, Any>): Intent {
        run(name, *input)
        return checkNotNull(started())
    }

    @Test
    fun navigationStartsAndPlacesOnlyShow() {
        val drive = intentFor("navigate", "destination" to "Main St 1", "mode" to "walking")
        assertEquals("google.navigation:q=Main%20St%201&mode=w", drive.dataString)
        assertEquals("com.google.android.apps.maps", drive.`package`)
        assertTrue(checkNotNull(intentFor("navigate", "destination" to "Work", "mode" to "transit").dataString).contains("travelmode=transit"))
        assertEquals("geo:0,0?q=Cafe", intentFor("navigate", "destination" to "Cafe", "show" to "place").dataString)
        assertTrue(run("navigate", "destination" to "Cafe", "app" to "Nothing").startsWith("Error"))
    }

    @Test
    fun alarmsCanBeTurnedOff() {
        val intent = intentFor("dismiss_alarm", "which" to "19:05")
        assertEquals(AlarmClock.ACTION_DISMISS_ALARM, intent.action)
        assertEquals(7, intent.getIntExtra(AlarmClock.EXTRA_HOUR, -1))
        assertTrue(intent.getBooleanExtra(AlarmClock.EXTRA_IS_PM, false))
        assertEquals(12, intentFor("dismiss_alarm", "which" to "0:10").getIntExtra(AlarmClock.EXTRA_HOUR, -1))
        assertEquals(AlarmClock.ALARM_SEARCH_MODE_NEXT, intentFor("dismiss_alarm").getStringExtra(AlarmClock.EXTRA_ALARM_SEARCH_MODE))
    }

    @Test
    fun appsAreFoundByName() {
        val packages = shadowOf(app.packageManager)
        val launcher = IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LAUNCHER) }
        val notes = ComponentName("com.example.notes", "com.example.notes.Main")
        packages.addActivityIfNotPresent(notes).nonLocalizedLabel = "My Notes"
        packages.addIntentFilterForActivity(notes, launcher)
        run("open_app", "name" to "notes")
        assertEquals(notes, started()?.component)
        assertTrue(run("open_app", "name" to "Chess").startsWith("Error"))
        assertEquals(DeviceActions.EXACT, DeviceActions.appMatch("youtube music", "YouTube Music", "x"))
        assertTrue(DeviceActions.appMatch("youtube", "YouTube", "x") > DeviceActions.appMatch("youtube", "YouTube Music", "x"))
        assertEquals(0, DeviceActions.appMatch("maps", "Clock", "x"))
    }

    @Test
    fun linksStayOnTheWeb() {
        run("open_link", "target" to "example.com/a")
        assertEquals("https://example.com/a", started()?.dataString)
        for (words in listOf("intent://evil#Intent;end", "file:///sdcard/a", "javascript:alert(1)", "best pizza")) {
            run("open_link", "target" to words)
            assertEquals(words, Intent.ACTION_WEB_SEARCH, started()?.action)
        }
    }

    @Test
    fun eventsAreFilledInAndChecked() {
        run("calendar_event", "title" to "Lunch", "start" to "2026-03-01T12:00")
        val event = checkNotNull(started())
        assertEquals(Intent.ACTION_INSERT, event.action)
        val begin = event.getLongExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, 0)
        assertEquals(3_600_000L, event.getLongExtra(CalendarContract.EXTRA_EVENT_END_TIME, 0) - begin)
        assertTrue(run("calendar_event", "title" to "x", "start" to "tomorrow").startsWith("Error"))
        assertTrue(
            run("calendar_event", "title" to "x", "start" to "2026-03-01T12:00", "end" to "2026-03-01T11:00")
                .startsWith("Error"),
        )
        assertNull(started())
    }

    @Test
    fun controlsRejectWhatTheyDoNotKnow() {
        assertTrue(run("control", "what" to "volume", "value" to "50%").startsWith("Media volume"))
        for ((what, value) in listOf("volume" to "NaN", "media" to "louder", "flashlight" to "dim", "door" to "open")) {
            assertTrue("$what $value", run("control", "what" to what, "value" to value).startsWith("Error"))
        }
    }

    @Test
    fun theAssistantCanStartAndEndListeningForItsName() = runBlocking {
        val ears = mockk<com.newoether.agora.ears.Ears>(relaxed = true) { every { name } returns "Juno"; every { state } returns kotlinx.coroutines.flow.MutableStateFlow(com.newoether.agora.ears.EarsState()); every { start(any(), any(), any(), any(), any()) } returns null }
        kotlinx.coroutines.Dispatchers.setMain(kotlinx.coroutines.Dispatchers.Unconfined)
        try {
            val provider = DeviceToolProvider(app, actions, mockk(relaxed = true), { true }, { true }, { ears })
            val chat = mockk<GenerationContext>(relaxed = true) { every { automationCaller } returns false }
            assertTrue(provider.execute("device_listen", """{"what":"ears","minutes":45}""", chat).contains("Juno"))
            verify { ears.start(45, true, false, true) }
            provider.execute("device_listen", """{"what":"eyes_and_ears","minutes":-3}""", chat)
            verify { ears.start(null, true, true, true) }
            provider.execute("device_listen", """{"what":"eyes"}""", chat)
            verify { ears.start(null, false, true, false) }
            provider.execute("device_listen", """{"what":"standby"}""", chat)
            verify { ears.start(null, true, false, false) }
            assertTrue(provider.executeOneShotResult("device_listen", """{"what":"everything"}""", chat).isError)
            io.mockk.coEvery { ears.heard(any()) } returnsMany listOf(null, "Ann [00:01]\nFriday at nine")
            assertTrue(provider.execute("device_heard", "{}", chat).startsWith("Nothing"))
            assertTrue(provider.execute("device_heard", "{}", chat).endsWith("Friday at nine"))
            provider.execute("device_listen", """{"what":"stop"}""", chat)
            verify(exactly = 1) { ears.lockUp() }
            assertTrue("closed eyes see nothing", provider.executeOneShotResult("device_look", "{}", chat).isError)
            io.mockk.coEvery { ears.order(any()) } returns null
            provider.execute("device_record", """{"what":"delete"}""", chat)
            io.mockk.coVerify(exactly = 1) { ears.order(com.newoether.agora.ears.Order.DELETE) }
            assertTrue(provider.executeOneShotResult("device_record", """{"what":"erase"}""", chat).isError)
            every { ears.start(any(), any(), any(), any(), any()) } returns com.newoether.agora.R.string.ears_need_teaching
            val refused = provider.executeOneShotResult("device_listen", """{"what":"ears"}""", chat)
            assertTrue(refused.isError && "Juno" in refused.text)
        } finally {
            kotlinx.coroutines.Dispatchers.resetMain()
        }
    }

    @Test
    fun toolsAreOnlyOfferedToTheChosenAssistant() = runBlocking {
        var chosen = true
        var enabled = true
        var canReply = false
        val replies = mockk<DeviceReplies> { every { ready } answers { canReply } }
        val messages = mockk<DeviceMessages> { every { this@mockk.replies } returns replies }
        val provider = DeviceToolProvider(app, actions, messages, { chosen }, { enabled })
        val chat = mockk<GenerationContext>(relaxed = true) { every { automationCaller } returns false }
        val task = mockk<GenerationContext>(relaxed = true) { every { automationCaller } returns true }
        assertEquals(19, provider.definitions(chat).size)
        val executor = com.newoether.agora.viewmodel.GenerationToolExecutor.forTest(listOf(provider))
        assertTrue(executor.minimalDefinitions(GenerationContext()).isEmpty())
        BasicPhoneTools.turn(app, true)
        val basics = executor.minimalDefinitions(GenerationContext()).map { it.function.name.removePrefix("device_") }
        assertEquals(13, basics.size)
        assertTrue(basics.containsAll(listOf("alarm", "timer", "call", "message", "calendar_event")))
        assertTrue(provider.minimalDefinitions(task).isEmpty())
        BasicPhoneTools.turn(app, false)
        canReply = true
        assertEquals(21, provider.definitions(chat).size)
        assertTrue(provider.definitions(chat).all { provider.handles(it.function.name) })
        assertTrue(provider.definitions(task).isEmpty())
        val timer = """{"seconds":60}"""
        assertFalse(provider.executeOneShotResult("device_timer", timer, chat).isError)
        assertTrue(provider.executeOneShotResult("device_timer", "{", chat).isError)
        assertTrue(provider.executeOneShotResult("device_timer", "{}", chat).isError)
        started()
        chosen = false
        assertTrue(provider.definitions(chat).isEmpty())
        assertTrue(provider.executeOneShotResult("device_timer", timer, chat).isError)
        chosen = true
        enabled = false
        assertTrue(provider.executeOneShotResult("device_timer", timer, chat).isError)
        enabled = true
        assertTrue(provider.executeOneShotResult("device_timer", timer, task).isError)
        assertNull(started())
        assertEquals("Phone action", provider.presentationMetadata("device_timer", null)?.displayName)
    }
}
