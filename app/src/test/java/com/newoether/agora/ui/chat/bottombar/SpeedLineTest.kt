package com.newoether.agora.ui.chat.bottombar

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.data.Speeds
import com.newoether.agora.model.RequestPace
import com.newoether.agora.model.TokenUsage
import com.newoether.agora.ui.settings.SpeedGroup
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class SpeedLineTest {
    @get:Rule val compose = createComposeRule()
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()

    @After fun tearDown() { Speeds.choose(context, Speeds.Choice(false, Speeds.FIRST_WINDOW)) }

    private fun answer() = Speeds.add(
        "Provider: model", "chat", TokenUsage(10_500, inputTokenCount = 10_000, cachedInputTokenCount = 7_500, outputTokenCount = 500, generationDurationMs = 10_000),
        RequestPace(1_000, false), System.currentTimeMillis(),
    )

    @Test fun itIsOffUntilTurnedOnAndThenShowsAllThreeNumbers() {
        compose.setContent { MaterialTheme { androidx.compose.foundation.layout.Column { SpeedGroup(); SpeedLine("chat") } } }
        answer()
        compose.onNodeWithText("Average over").assertDoesNotExist()
        compose.onNodeWithTag("speed-line").assertDoesNotExist()
        compose.onNodeWithText("Speed counter").performClick()
        compose.onNodeWithTag("speed-line").assertDoesNotExist()
        answer()
        compose.waitForIdle()
        compose.onNodeWithTag("speed-line").assertTextEquals("Reads 2,500 t/s · writes 50 t/s · 75% cached · TTFT 1.0 s")
        compose.onNodeWithTag("speed-line").performClick()
        compose.onNodeWithText("Average over 15 min, requests: 1").assertExists()
        compose.onNodeWithText("Time to first token (TTFT): 1.0 s on average").assertExists()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("Average over").performClick()
        compose.onNodeWithText("1 hr").performClick()
        compose.waitForIdle()
        org.junit.Assert.assertEquals(Speeds.Choice(true, 60), Speeds.choice(context).value)
    }
}
