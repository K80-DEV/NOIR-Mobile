package com.newoether.agora.ui.settings

import android.app.Application
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.ui.theme.AgoraTheme
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w400dp-h900dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ManualTest {
    @get:Rule val compose = createComposeRule()
    private val assets = ApplicationProvider.getApplicationContext<Application>().assets

    @Test fun everyPageIsCleanAndEveryLinkOpensAPage() {
        val docs = checkNotNull(java.io.File("../docs").listFiles()).filter { it.resolve("index.md").exists() }
            .associate { folder -> folder.name to folder.list().orEmpty().filter { it.endsWith(".md") } }
        assertEquals(12, docs.size)
        for ((folder, pages) in docs) for (page in pages) {
            val text = readManualPage(assets, folder, page)
            val where = "$folder/$page"
            assertTrue(where, text.startsWith("# "))
            for (leftover in listOf("<div", "</div", "{ #", "{ .", ":agora-", ":material-", "!!! ", ".md#")) {
                assertFalse("$where $leftover", leftover in text)
            }
            Regex("""https://manual\.invalid/([^)]*)""").findAll(text).forEach {
                assertTrue("$where ${it.value}", it.groupValues[1] in docs.getValue("en"))
            }
        }
    }

    @Test fun notesAndLanguagesAreRecognized() {
        assertEquals("a\n\n> **Careful**\n> \n> one\n\nb", manualMarkdown("a\n\n!!! warning \"Careful\"\n    one\n\nb"))
        assertEquals("zh-Hant", manualFolder(Locale.forLanguageTag("zh-TW")))
        assertEquals("zh", manualFolder(Locale.forLanguageTag("zh-CN")))
        assertEquals("pt-BR", manualFolder(Locale.forLanguageTag("pt-PT")))
        assertEquals("vi", manualFolder(Locale.forLanguageTag("vi")))
        assertEquals("en", manualFolder(Locale.forLanguageTag("it")))
    }

    @Test fun helpButtonOpensThePageInsideTheApp() {
        compose.setContent { AgoraTheme { DocumentationFab("proxy.md") } }
        compose.onNodeWithText("Documentation").performClick()
        compose.waitUntil(20_000) {
            compose.onAllNodes(hasText("Network Proxy")).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
