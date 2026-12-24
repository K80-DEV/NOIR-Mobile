package com.newoether.agora.ui.noir

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.newoether.agora.sync.noir.NoirAnswer
import com.newoether.agora.sync.noir.NoirApproval
import com.newoether.agora.ui.theme.AgoraTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w400dp-h900dp-mdpi")
class NoirApprovalDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test fun answersOnlyAfterAMomentAndShowsWhenTheAnswerDidNotArrive() {
        val answers = mutableListOf<Boolean>()
        var later by mutableStateOf(0)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            AgoraTheme {
                NoirApprovalDialog(NoirApproval("a", "run_shell", "owner", "command: uptime"), { later++ }) { approve, _ ->
                    answers += approve
                    NoirAnswer.FAILED
                }
            }
        }
        compose.mainClock.advanceTimeBy(300)
        compose.onNodeWithText("command: uptime").assertIsDisplayed()
        compose.onNodeWithText("Approve").assertIsNotEnabled()
        compose.onNodeWithText("Deny").assertIsNotEnabled()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Approve").assertIsEnabled()
        compose.onNodeWithText("Deny").performClick()
        compose.mainClock.advanceTimeBy(500)
        assertEquals(listOf(false), answers)
        compose.onNodeWithText("Your answer did not reach NOIR", substring = true).assertExists()
        compose.onNodeWithText("Later").performClick()
        compose.mainClock.advanceTimeBy(100)
        assertEquals(1, later)
    }

    @Test fun anAddressCanBeAllowedForItsSite() {
        val answers = mutableListOf<Pair<Boolean, Boolean>>()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            AgoraTheme {
                NoirApprovalDialog(NoirApproval("a", "web_fetch", "owner", "https://shop.example/?q=1", site = "shop.example"), {}) { approve, always ->
                    answers += approve to always
                    NoirAnswer.SENT
                }
            }
        }
        compose.mainClock.advanceTimeBy(1_500)
        compose.onNodeWithText("Open this address?").assertIsDisplayed()
        compose.onNodeWithText("Always open shop.example").performClick()
        compose.mainClock.advanceTimeBy(500)
        compose.onNodeWithText("Open once").performClick()
        compose.mainClock.advanceTimeBy(500)
        assertEquals(listOf(true to true, true to false), answers)
    }
}
