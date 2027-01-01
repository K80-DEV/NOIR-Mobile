package com.newoether.agora.ui.settings

import android.app.Application
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.percentOffset
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.newoether.agora.data.FoldSettings
import com.newoether.agora.ui.fold.ChatFace
import com.newoether.agora.ui.fold.ChatMood
import com.newoether.agora.ui.fold.Feeling
import com.newoether.agora.ui.fold.LocalFoldSettings
import com.newoether.agora.ui.fold.chatFaceHeight
import com.newoether.agora.ui.motion.LocalNoirMotionPolicy
import com.newoether.agora.ui.motion.NoirMotionPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w400dp-h800dp")
class FaceSizeTest {
    @get:Rule val compose = createComposeRule()
    private var settings by mutableStateOf(FoldSettings())

    @Test
    fun `the slider changes the small face and saves it`() {
        compose.setContent {
            CompositionLocalProvider(LocalNoirMotionPolicy provides NoirMotionPolicy(reduceMotion = true), LocalFoldSettings provides settings) {
                MaterialTheme {
                    androidx.compose.foundation.layout.Column {
                        ChatFace(ChatMood.WRITES, Feeling.CALM, chatFaceHeight(), Modifier.testTag("chat"))
                        FaceSizeRow(settings) { settings = settings.copy(textFaceSize = it) }
                    }
                }
            }
        }
        fun height() = compose.onNodeWithTag("chat").getUnclippedBoundsInRoot().let { it.bottom - it.top }
        assertEquals(32.dp.value, height().value, 0.5f)
        compose.onNodeWithContentDescription("Size of the small face").performSemanticsAction(SemanticsActions.SetProgress) { it(80f) }
        compose.waitForIdle()
        assertEquals(80, settings.textFaceSize)
        assertEquals(80.dp.value, height().value, 0.5f)
    }

    /** A tap ends before anything is drawn again, so a slider must not save what was on the screen before it. */
    @Test
    fun `a tap on a slider saves the place that was tapped`() {
        var minutes by mutableStateOf(0)
        compose.setContent {
            CompositionLocalProvider(LocalNoirMotionPolicy provides NoirMotionPolicy(reduceMotion = true), LocalFoldSettings provides settings) {
                MaterialTheme {
                    androidx.compose.foundation.layout.Column {
                        FaceSizeRow(settings) { settings = settings.copy(textFaceSize = it) }
                        LocalModelIdleRetentionSlider(minutes) { minutes = it }
                    }
                }
            }
        }
        val sliders = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        sliders[0].performTouchInput { click(percentOffset(.97f, .5f)) }
        sliders[1].performTouchInput { click(percentOffset(.97f, .5f)) }
        compose.waitForIdle()
        assertEquals(96, settings.textFaceSize)
        assertTrue("$minutes", minutes > 0)
        sliders[0].performTouchInput { click(percentOffset(.03f, .5f)) }
        sliders[1].performTouchInput { click(percentOffset(.03f, .5f)) }
        compose.waitForIdle()
        assertEquals(listOf(24, 0), listOf(settings.textFaceSize, minutes))
    }

    @Test
    fun `a size from a file stays within what fits`() {
        assertEquals(96, FoldSettings(textFaceSize = 5000).checked().textFaceSize)
        assertEquals(24, FoldSettings(textFaceSize = -1).checked().textFaceSize)
    }
}
