package com.newoether.agora.ui.chat

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w411dp-h900dp-mdpi")
class VideoSliceDialogTest {
    @get:Rule val compose = createComposeRule()
    private val results = mutableListOf<VideoSliceResult>()

    private fun show(choice: VideoChoice?) {
        // The number field takes the focus, and its blinking cursor never lets the clock rest.
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme { VideoSliceContent("file:///none.mp4", 12_000L, { results += it }, {}, video = choice) }
        }
        settle()
    }

    private fun settle() {
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
    }

    @Test fun snapshotsUntilTheUserPicksFullVideo() {
        show(VideoChoice(supported = true, preferFull = false))
        compose.onNodeWithText("Pictures only, no sound.").assertIsDisplayed()
        compose.onNodeWithText("Extract 5 frames").performClick()
        settle()
        compose.onNodeWithText("Full video").performClick()
        settle()
        compose.onNodeWithText("it will tell you", substring = true).assertIsDisplayed()
        compose.onAllNodesWithText("Full video").onLast().performClick()
        settle()
        assertEquals(listOf(false, true), results.map { it.fullVideo })
        assertEquals(VideoSliceResult("file:///none.mp4", 5, 2_400L, true), results.last())
    }

    @Test fun lastChoiceIsPreselected() {
        show(VideoChoice(supported = true, preferFull = true))
        compose.onAllNodesWithText("Full video").assertCountEquals(2).onFirst().assertIsDisplayed()
    }

    @Test fun phoneModelOnlyGetsSnapshots() {
        show(VideoChoice(supported = false, preferFull = true))
        compose.onNodeWithText("Models on this device", substring = true).assertIsDisplayed()
        compose.onAllNodesWithText("Full video").assertCountEquals(0)
        compose.onNodeWithText("Extract 5 frames").assertIsDisplayed()
    }
}
