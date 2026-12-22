package com.newoether.agora.ui.startup

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NoirStartupSplashTest {
    @get:Rule val rule = createComposeRule()

    private fun show(enabled: Boolean): () -> Int {
        var clicks = 0
        rule.mainClock.autoAdvance = false
        rule.setContent {
            NoirStartupSplash(enabled) {
                Box(Modifier.fillMaxSize().testTag("app").clickable { clicks++ })
            }
        }
        rule.mainClock.advanceTimeBy(100)
        return { clicks }
    }

    private fun tap() {
        rule.onNodeWithTag("app").performTouchInput { click() }
        rule.mainClock.advanceTimeBy(400)
    }

    @Test
    fun appLoadsUnderneathAndOneTapSkipsWithoutPressingAnything() {
        val clicks = show(enabled = true)
        rule.onNodeWithTag("app").assertExists()
        tap()
        assertEquals(0, clicks())
        tap()
        assertEquals(1, clicks())
    }

    @Test
    fun goesAwayByItself() {
        val clicks = show(enabled = true)
        rule.mainClock.advanceTimeBy(STARTUP_SPLASH_MILLIS + 100L)
        tap()
        assertEquals(1, clicks())
    }

    @Test
    fun disabledSplashLeavesTheAppUsableImmediately() {
        val clicks = show(enabled = false)
        tap()
        assertEquals(1, clicks())
    }

    @Test
    fun onlyAPlainHomeScreenLaunchPlaysIt() {
        fun launcher() = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        assertTrue(isPlainLauncherStart(launcher()))
        assertFalse(isPlainLauncherStart(null))
        assertFalse(isPlainLauncherStart(Intent(Intent.ACTION_SEND)))
        assertTrue(isPlainLauncherStart(launcher().putExtra("profile", "0")))
        assertFalse(isPlainLauncherStart(launcher().setData(Uri.parse("agora://conversation/1"))))
    }
}
