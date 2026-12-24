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
    fun toolsAreOnlyOfferedToTheChosenAssistant() = runBlocking {
        var chosen = true
        var enabled = true
        var canReply = false
        val replies = mockk<DeviceReplies> { every { ready } answers { canReply } }
        val messages = mockk<DeviceMessages> { every { this@mockk.replies } returns replies }
        val provider = DeviceToolProvider(app, actions, messages, { chosen }, { enabled })
        val chat = mockk<GenerationContext>(relaxed = true) { every { automationCaller } returns false }
        val task = mockk<GenerationContext>(relaxed = true) { every { automationCaller } returns true }
        assertEquals(14, provider.definitions(chat).size)
        canReply = true
        assertEquals(16, provider.definitions(chat).size)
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
