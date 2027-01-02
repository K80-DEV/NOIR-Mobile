package com.newoether.agora.ui.chat.message

import android.app.Application
import android.content.ClipboardManager
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.mikepenz.markdown.compose.LocalMarkdownColors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w400dp-h860dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class LinkPressTest {
    @get:Rule val compose = createComposeRule()
    private val url = "https://example.test/a?b=c"
    private val opened = mutableListOf<String>()
    private var menus = 0

    @Test fun holdingAFileOffersAPreviewThatShowsIt() {
        val file = java.io.File(ApplicationProvider.getApplicationContext<Application>().filesDir, "sandbox-home/notes.md").apply { parentFile!!.mkdirs(); writeText("# A heading\n\nand **words**") }
        show("[the notes](/home/noir/notes.md)")
        compose.waitUntil(5_000) { compose.onAllNodesWithText("the notes").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("the notes").performTouchInput { longClick(Offset(24f, centerY)) }
        compose.onNodeWithText("notes.md").assertExists()
        listOf("Save", "Open in another app", "Copy link").forEach { compose.onNodeWithText(it).assertExists() }
        compose.onNodeWithText("Preview").performClick()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("A heading").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("and words").assertExists()
        compose.onNodeWithText("Close").performClick()
        compose.onNodeWithText("and words").assertDoesNotExist()
        file.delete()
    }

    private fun show(text: String = "[a link in the chat]($url)") = compose.setContent {
        CompositionLocalProvider(LocalUriHandler provides object : UriHandler { override fun openUri(uri: String) { opened += uri } }) {
            MaterialTheme {
                val assets = rememberChatMarkdownAssets(MaterialTheme.colorScheme.onSurface)
                Box(Modifier.combinedClickable(onLongClick = { menus++ }) {}) {
                    CompositionLocalProvider(LocalMarkdownColors provides assets.renderContext.colors) {
                        IncrementalStreamingMarkdownContent(content = text, isStreaming = false, renderContext = assets.renderContext)
                    }
                }
            }
        }
    }

    @Test fun aTapOpensAndALongPressAsks() {
        show()
        compose.waitUntil(5_000) { compose.onAllNodesWithText("a link in the chat").fetchSemanticsNodes().isNotEmpty() }
        val link = compose.onNodeWithText("a link in the chat")
        link.performTouchInput { longClick(Offset(24f, centerY)) }
        compose.onNodeWithText(url).assertExists()
        assertTrue("nothing opens by itself", opened.isEmpty())
        assertEquals("the menu of the message stays closed", 0, menus)
        compose.onNodeWithText("Copy link").performClick()
        val clipboard = ApplicationProvider.getApplicationContext<Application>().getSystemService(ClipboardManager::class.java)
        assertEquals(url, clipboard.primaryClip!!.getItemAt(0).text.toString())
        compose.onNodeWithText(url).assertDoesNotExist()
        link.performTouchInput { click(Offset(24f, centerY)) }
        assertEquals(listOf(url), opened)
        link.performTouchInput { longClick(Offset(24f, centerY)) }
        compose.onNodeWithText("Open").performClick()
        assertEquals(listOf(url, url), opened)
    }
}
