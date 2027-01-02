package com.newoether.agora.ui.settings

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w400dp-h900dp-mdpi")
class AboutSponsorItemTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun supportOpensThePagesOfTheDeveloperOfNoir() {
        val opened = mutableListOf<String>()
        compose.setContent { MaterialTheme { SupportNoirGroup { opened += it } } }
        compose.onNodeWithText("Support NOIR").assertIsDisplayed()
        compose.onNodeWithText("GitHub Sponsors").performClick()
        compose.onNodeWithText("Buy Me a Coffee").performClick()
        compose.runOnIdle { assertEquals(listOf("https://github.com/sponsors/K80-DEV", "https://buymeacoffee.com/k80.dev"), opened) }
    }

    @Test
    fun theHintInANewChatComesAfterAWhileAndStaysAwayOnceClosed() {
        val store = com.newoether.agora.data.SupportCardStore(
            androidx.datastore.preferences.core.PreferenceDataStoreFactory.create { java.io.File.createTempFile("support", ".preferences_pb").apply { delete() } },
        )
        val chats = androidx.compose.runtime.mutableStateOf(4)
        val hint = "Do you like NOIR? It is free, and you can help to keep it going."
        fun shown() = compose.onAllNodesWithText(hint).fetchSemanticsNodes().isNotEmpty()
        compose.setContent { MaterialTheme { Box(Modifier.fillMaxSize()) { SupportNoirHint(store, chats.value, 80.dp) } } }
        Thread.sleep(300)
        compose.waitForIdle()
        assertEquals(false, shown())
        chats.value = 5
        compose.waitUntil(5_000) { shown() }
        compose.onNodeWithContentDescription("Do not show this again").performClick()
        compose.waitUntil(5_000) { !shown() }
        assertEquals(false, kotlinx.coroutines.runBlocking { store.wanted.first() })
    }

    @Test
    fun pendingListingDoesNotSendUsersToAnUnrelatedProfile() {
        compose.setContent {
            MaterialTheme { AboutSponsorItem(available = false) { error("unexpected navigation") } }
        }
        compose.onNodeWithText("Sponsor").assertIsDisplayed().assertHasNoClickAction()
        compose.onNodeWithText("GitHub Sponsors is not available yet.").assertIsDisplayed()
    }

    @Test
    fun availableListingOpensTheMaintainersSponsorPage() {
        val opened = mutableListOf<String>()
        compose.setContent {
            MaterialTheme { AboutSponsorItem(available = true) { opened += it } }
        }
        compose.onNodeWithText("Sponsor").performClick()
        compose.runOnIdle { assertEquals(listOf("https://github.com/sponsors/newo-ether"), opened) }
    }
}
