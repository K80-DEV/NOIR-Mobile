package com.newoether.agora.ui.components

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuAnchorType
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import com.newoether.agora.ui.motion.NoirMotionPolicy
import com.newoether.agora.ui.motion.LocalNoirMotionPolicy
import com.newoether.agora.ui.motion.MotionAwareModalBottomSheet
import com.newoether.agora.ui.theme.NoirTheme
import com.newoether.agora.ui.theme.WithChatFontSize
import org.junit.Assert.assertEquals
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
class NoirDropdownMenuFontSizeTest {
    @get:Rule val compose = createComposeRule()

    @Test
    @Config(qualifiers = "en-w360dp-h900dp-mdpi")
    fun compactWindowScalesUiAndChatIndependentlyAndKeepsPopupInUiScope() {
        compose.setContent {
            val systemDensity = LocalDensity.current
            Column(Modifier.fillMaxWidth().testTag("window")) {
                NoirTheme(fontPreference = "system") {
                    CompositionLocalProvider(LocalDensity provides systemDensity) { SampleText("system") }
                    SampleText("default-ui")
                    WithChatFontSize { SampleText("default-chat") }
                }
                NoirTheme(fontPreference = "system", uiFontScalePercent = 150) {
                    SampleText("ui-setting-ui")
                    WithChatFontSize { SampleText("ui-setting-chat") }
                }
                NoirTheme(fontPreference = "system", chatFontScalePercent = 80) {
                    SampleText("chat-setting-ui")
                    WithChatFontSize {
                        Box {
                            SampleText("chat-setting-chat")
                            NoirDropdownMenu(expanded = true, onDismissRequest = {}) {
                                NoirDropdownMenuItem(text = { SampleText("compact-menu") }, onClick = {})
                            }
                        }
                    }
                }
            }
        }

        compose.onNodeWithTag("window").assertWidthIsEqualTo(360.dp)
        val compact = 15f / 16f
        val system = assertTextScale("system", 1f)
        val ui = assertTextScale("default-ui", compact)
        val chat = assertTextScale("default-chat", compact)
        assertTrue(ui.size.width < system.size.width)
        assertEquals(ui.size, chat.size)

        assertTrue(assertTextScale("ui-setting-ui", compact * 1.5f).size.height > ui.size.height)
        assertEquals(chat.size, assertTextScale("ui-setting-chat", compact).size)
        assertEquals(ui.size, assertTextScale("chat-setting-ui", compact).size)
        assertTrue(assertTextScale("chat-setting-chat", compact * 0.8f).size.height < chat.size.height)
        assertEquals(ui.size.height, assertTextScale("compact-menu", compact).size.height)
    }

    @Test
    fun dropdownUsesUiFontWhenOpenedFromChatContent() = assertMenuUsesUiFont { content ->
        Box {
            Text("Anchor")
            NoirDropdownMenu(expanded = true, onDismissRequest = {}, content = content)
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Test
    fun exposedDropdownUsesUiFontWhenOpenedFromChatContent() = assertMenuUsesUiFont { content ->
        ExposedDropdownMenuBox(expanded = true, onExpandedChange = {}) {
            Text(
                text = "Anchor",
                modifier = Modifier.width(160.dp).menuAnchor(ExposedDropdownMenuAnchorType.PrimaryNotEditable),
            )
            NoirExposedDropdownMenu(expanded = true, onDismissRequest = {}, content = content)
        }
    }

    @Test fun regularSheetUsesUiFont() = assertSheetFont(false)

    @Test fun reducedMotionSheetUsesUiFont() = assertSheetFont(true)

    @OptIn(ExperimentalMaterial3Api::class)
    private fun assertSheetFont(reduced: Boolean) = assertMenuUsesUiFont { content ->
        CompositionLocalProvider(LocalNoirMotionPolicy provides NoirMotionPolicy(reduced)) {
            MotionAwareModalBottomSheet(onDismissRequest = {}, content = content)
        }
    }

    @Test
    fun smoothSheetUsesUiFontForHeaderAndBody() {
        assertMenuUsesUiFont {
            SmoothBottomSheet(
                onDismissRequest = {}, contentAtTop = { true }, header = { SampleText("header") },
            ) { SampleText("menu") }
        }
        assertEquals(textHeight("ui"), textHeight("header"))
    }

    private fun assertMenuUsesUiFont(menu: @Composable (@Composable ColumnScope.() -> Unit) -> Unit) {
        compose.setContent {
            NoirTheme(fontPreference = "system", uiFontScalePercent = 150, chatFontScalePercent = 80) {
                Column {
                    SampleText("ui")
                    WithChatFontSize {
                        SampleText("chat")
                        menu { NoirDropdownMenuItem(text = { SampleText("menu") }, onClick = {}) }
                    }
                }
            }
        }

        val uiHeight = textHeight("ui")
        assertTrue(uiHeight > textHeight("chat"))
        assertEquals(uiHeight, textHeight("menu"))
    }

    @Composable
    private fun SampleText(tag: String) {
        Text("Font sample", modifier = Modifier.testTag(tag), style = MaterialTheme.typography.bodyMedium)
    }

    private fun assertTextScale(tag: String, expected: Float): TextLayoutResult = textLayout(tag).also {
        assertEquals(tag, expected, it.layoutInput.density.fontScale, 0.0001f)
    }

    private fun textHeight(tag: String): Int = textLayout(tag).size.height

    private fun textLayout(tag: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithTag(tag, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        return layouts.single()
    }
}
