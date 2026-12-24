package com.newoether.agora.ui.settings

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.newoether.agora.data.AttachmentModes
import com.newoether.agora.data.VideoDefault
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w360dp-h800dp-mdpi")
class AttachmentDefaultsGroupTest {
    @get:Rule val compose = createComposeRule()

    @Test fun changeOnlyVideoAndHideLinkOptionsWhenOff() {
        var enabled by mutableStateOf(true)
        var modes by mutableStateOf(AttachmentModes())
        compose.setContent {
            MaterialTheme {
                AttachmentDefaultsGroup(modes, enabled, enabled) { type, link, video ->
                    assertEquals("video", type)
                    modes = modes.copy(video = link, videoDefault = video ?: modes.videoDefault)
                }
            }
        }
        compose.onNodeWithText("Only new attachments", substring = true).assertDoesNotExist()
        for (label in listOf("Photos", "Videos", "PDF", "Other Files")) {
            compose.onNodeWithText(label).assertWidthIsEqualTo(360.dp).assertHeightIsAtLeast(64.dp)
        }
        compose.onNodeWithText("Videos").performClick()
        compose.onNodeWithText("Ask each time").performClick()
        compose.runOnIdle {
            assertEquals(AttachmentModes(video = false), modes)
            enabled = false
        }
        compose.onNodeWithText("Sandbox is off", substring = true).assertDoesNotExist()
        compose.onAllNodesWithText("Sandbox Link").assertCountEquals(0)
        compose.onNodeWithText("PDF").assertHasNoClickAction()
        compose.onNodeWithText("Embed Pages").assertIsDisplayed()
        compose.runOnIdle { enabled = true }
        compose.onAllNodesWithText("Sandbox Link").assertCountEquals(2)
        compose.onNodeWithText("Ask each time").assertIsDisplayed()
        // Without the sandbox, a video still has its three choices.
        compose.runOnIdle { enabled = false }
        compose.onNodeWithText("Videos").performClick()
        compose.onAllNodesWithText("Sandbox Link").assertCountEquals(0)
        compose.onNodeWithText("Always snapshots").assertIsDisplayed()
        compose.onNodeWithText("Always full video").performClick()
        compose.runOnIdle { assertEquals(AttachmentModes(video = false, videoDefault = VideoDefault.FULL), modes) }
        compose.onNodeWithText("Always full video").assertIsDisplayed()
    }
}
