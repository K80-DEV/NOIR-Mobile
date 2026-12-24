package com.newoether.agora.ui.tasks

import android.app.Application
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.newoether.agora.automation.TaskLink
import com.newoether.agora.automation.TaskPlace
import com.newoether.agora.data.local.TaskEntity
import com.newoether.agora.ui.theme.AgoraTheme
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w400dp-h900dp-mdpi")
class TaskPageLeavingTest {
    @get:Rule val compose = createComposeRule()

    /** Crash in 0.5.1: the page is still on screen for a moment after the session was cleared. */
    @Test fun thePageOutlivesItsSession() {
        val task = TaskEntity(
            id = "a", name = "News", prompt = "p", cronExpr = "0 8 * * *", nextRunAt = 0L,
            runsOn = TaskPlace.SERVER, serverJson = TaskLink(zone = "Asia/Kolkata").encode(),
        )
        val session = TaskEditorSessionViewModel().apply { open(task, isNew = false) }
        compose.setContent {
            AgoraTheme { LazyColumn { item { TaskScheduleSection(task, session) } } }
        }
        compose.onNodeWithText("Asia/Kolkata", substring = true).assertIsDisplayed()
        compose.runOnIdle { session.clear() }
        compose.waitForIdle()
        assertNull(session.current(task))
        compose.onNodeWithText("Asia/Kolkata", substring = true).assertIsDisplayed()
    }
}
