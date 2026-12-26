package com.newoether.agora.ui.fold

import android.app.Application
import androidx.compose.material3.Text
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The chat has to open on every width, also where nothing can be beside it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ChatPanesWidthTest {
    @get:Rule val compose = createComposeRule()

    private fun opens() {
        compose.setContent {
            ChatPanes(SidePanes(), null, {}, second = {}, panel = { _, _ -> }, phone = {}) { Text("Chat") }
        }
        compose.onNodeWithText("Chat").assertIsDisplayed()
    }

    @Test @Config(qualifiers = "w280dp-h653dp") fun narrow() = opens()
    @Test @Config(qualifiers = "w412dp-h915dp") fun phone() = opens()
    @Test @Config(qualifiers = "w599dp-h900dp") fun almostWideEnough() = opens()
    @Test @Config(qualifiers = "w850dp-h900dp") fun unfolded() = opens()

    @Test
    fun `the parts always have a place inside the window`() {
        for (width in 100..1400 step 7) for (share in listOf(0f, 0.3f, 0.6f, 1f)) for (swapped in listOf(true, false)) {
            val split = paneSplit(width.dp, share, swapped, fold = null)
            assertTrue("$width", split.start >= 0.dp && split.end <= width.dp)
            assertEquals(split.start, split.end)
        }
    }
}
