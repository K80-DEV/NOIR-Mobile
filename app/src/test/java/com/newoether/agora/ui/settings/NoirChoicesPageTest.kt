package com.newoether.agora.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.newoether.agora.R
import com.newoether.agora.ui.settings.datacontrol.NoirChatOptions
import com.newoether.agora.ui.settings.datacontrol.NoirChoicesRow
import com.newoether.agora.ui.settings.datacontrol.noirChoicesList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class NoirChoicesPageTest {
    @get:Rule val compose = createComposeRule()

    @Test fun eachItemCanBeOpenedAndAnEmptyListSaysSo() {
        val account = NoirChatOptions("", "Account data", onPhone = true, accountData = true)
        val chat = NoirChatOptions("a", "Chat A", onPhone = true)
        var choices by mutableStateOf(listOf(account, chat))
        val opened = mutableListOf<NoirChatOptions>()
        var row = false
        lateinit var options: String
        lateinit var done: String
        compose.setContent {
            options = stringResource(R.string.noir_sync_options)
            done = stringResource(R.string.noir_sync_choose_done)
            MaterialTheme {
                Column {
                    NoirChoicesRow(choices.size) { row = true }
                    LazyColumn { noirChoicesList(choices, listOf("Agent", "notes.md"), false, null) { opened += it } }
                }
            }
        }
        compose.onNodeWithText("2").performClick()
        compose.onNodeWithText("Agent, notes.md").assertExists()
        compose.onNodeWithText("Chat A").assertExists()
        compose.onAllNodesWithText(options).assertCountEquals(2)
        compose.onAllNodesWithText(options)[0].performClick()
        compose.onAllNodesWithText(options)[1].performClick()
        compose.onNodeWithText(done).assertDoesNotExist()
        compose.runOnIdle {
            assertTrue(row)
            assertEquals(listOf(account, chat), opened)
            choices = emptyList()
        }
        compose.onNodeWithText(done).assertExists()
    }
}
