package com.newoether.agora.ui.settings

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.Lifecycle
import com.newoether.agora.update.UpdateMethod
import com.newoether.agora.update.UpdateSettings
import com.newoether.agora.update.UpdateStep
import com.newoether.agora.util.UpdateInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, qualifiers = "w411dp-h2000dp")
class SettingsUpdateSectionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private var settings by mutableStateOf(UpdateSettings())

    private fun show() = compose.setContent {
        MaterialTheme { SettingsUpdateContent(settings, mayInstall = true, shizukuReady = false, { settings = it(settings) }, { }, { }) }
    }

    private fun minutes(count: Double) = compose.mainClock.advanceTimeBy((count * 60_000).toLong())
    private val off get() = compose.onNodeWithText("Turn off anyway")
    private val understood get() = compose.onNodeWithText("I understand that a known hole can be used against me")

    @Test
    fun turningOffSecurityUpdatesTakesTwoMinutesAndClosingStartsAgain() {
        show()
        compose.onNodeWithText("Security updates").performClick()
        compose.onNodeWithText("The button works after 2 minutes.", substring = true).assertExists()
        off.assertIsNotEnabled()
        minutes(1.9)
        understood.assertIsNotEnabled()
        compose.onNodeWithText("Keep them on").performClick()
        assertTrue(settings.security)

        compose.onNodeWithText("Security updates").performClick()
        minutes(1.9)
        // Leaving the app counts as closing it.
        compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        minutes(1.9)
        understood.assertIsNotEnabled()
        minutes(0.2)
        off.assertIsNotEnabled()
        understood.performScrollTo().performClick()
        off.assertIsEnabled().performClick()
        compose.waitForIdle()
        assertFalse(settings.security)
        compose.onNodeWithText("Off. Known security holes", substring = true).assertExists()

        compose.onNodeWithText("Security updates").performClick()
        compose.waitForIdle()
        assertTrue(settings.security)
    }

    @Test
    fun onlyFittingChoicesAreShown() {
        show()
        compose.onNodeWithText("Wait before installing").assertDoesNotExist()
        compose.onNodeWithText("Install updates automatically").performClick()
        compose.onNodeWithText("Wait before installing").performClick()
        compose.onNodeWithText("2 weeks").performClick()
        compose.waitForIdle()
        assertEquals(14, settings.waitDays)
        settings = settings.copy(method = UpdateMethod.SHIZUKU)
        compose.onNodeWithText("Shizuku/Shevery is not ready").assertExists()
        settings = settings.copy(method = UpdateMethod.BROWSER)
        compose.onNodeWithText("Install updates automatically").assertDoesNotExist()
        compose.onNodeWithText("Security updates").assertExists()
    }

    @Test
    fun theDialogInstallsWithABackupAndShowsWhatHappens() {
        var step by mutableStateOf<UpdateStep?>(null)
        val asked = mutableListOf<Boolean>()
        compose.setContent {
            MaterialTheme { UpdateDialogContent(UpdateInfo("0.9", "", "## New\n- One"), true, step, { asked += it }, { }, { }) }
        }
        compose.onNodeWithText("•  One").assertExists()
        compose.onNodeWithText("Install").performClick()
        compose.onNodeWithText("Make a backup first").performClick()
        compose.onNodeWithText("Install").performClick()
        assertEquals(listOf(true, false), asked)
        step = UpdateStep.Download(0.42f)
        compose.onNodeWithText("Downloading… 42 %").assertExists()
        compose.onNodeWithText("Install").assertIsNotEnabled()
        step = UpdateStep.Failed("No space")
        compose.onNodeWithText("No space").assertExists()
        compose.onNodeWithText("Install").assertIsEnabled()
    }
}
