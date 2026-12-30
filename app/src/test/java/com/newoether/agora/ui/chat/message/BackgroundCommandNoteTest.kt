package com.newoether.agora.ui.chat.message

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import com.newoether.agora.viewmodel.GenerationContext
import com.newoether.agora.viewmodel.RunningJobs
import kotlinx.coroutines.awaitCancellation
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "en", application = android.app.Application::class)
class BackgroundCommandNoteTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun itShowsOnlyWhileACommandOfThisAnswerGoesOn() {
        val jobs = RunningJobs()
        compose.mainClock.autoAdvance = false
        compose.setContent { MaterialTheme { BackgroundCommandNote("run-1") } }
        compose.onNodeWithText(TEXT).assertDoesNotExist()
        jobs.note("chat", """{"job_id":"j","command":"build","state":"running"}""", GenerationContext(conversationId = "chat"))
        jobs.ends("chat", "run-1", {}) { awaitCancellation() }
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
        compose.onNodeWithText(TEXT).assertIsDisplayed()
        jobs.begins("chat")
        compose.waitUntil(5_000) { compose.mainClock.advanceTimeByFrame(); RunningJobs.runs.value.isEmpty() }
        compose.mainClock.advanceTimeBy(100)
        compose.waitForIdle()
        compose.onNodeWithText(TEXT).assertDoesNotExist()
    }

    private companion object { const val TEXT = "Running in background" }
}
