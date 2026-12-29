package com.newoether.agora.profile

import android.app.Application
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import com.newoether.agora.ui.settings.ProfilePages
import io.mockk.mockk
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w400dp-h2400dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ProfilePagesTest {
    @get:Rule val compose = createComposeRule()
    private var fields: ProfileFields by mutableStateOf(mapOf("agent.name" to ProfileEntry(JsonPrimitive("Nova"), 1)))
    private var back: OnBackPressedDispatcherOwner? = null

    private fun save(values: Map<String, JsonElement>) {
        fields = fields + values.mapNotNull { (key, value) -> ProfileKeys.clean(key, value)?.let { key to ProfileEntry(it, 2) } }
    }
    private fun goBack() = compose.runOnUiThread { checkNotNull(back).onBackPressedDispatcher.onBackPressed() }

    @Test
    fun typingChoosingAndPeople() {
        compose.setContent {
            back = LocalOnBackPressedDispatcherOwner.current
            MaterialTheme { ProfilePages(fields, ::save, mockk(relaxed = true), {}) { Text("voices") } }
        }
        compose.onNodeWithText("Nova").assertExists()
        compose.onNodeWithText("You").performClick()
        compose.onNodeWithText("Name").performTextInput("Sam")
        compose.mainClock.advanceTimeBy(1000)
        compose.runOnIdle { assertEquals("Sam", fields.text("user.name")) }
        // Another device changes it.
        compose.runOnIdle { fields = fields + ("user.name" to ProfileEntry(JsonPrimitive("Samuel"), 3)) }
        compose.onNodeWithText("Samuel").assertExists()
        compose.onNodeWithText("Pronouns").performClick()
        compose.onNodeWithText("they/them").performClick()
        compose.runOnIdle { assertEquals("they/them", fields.text("user.pronouns")) }
        // Leaving right after the last key stores it too.
        compose.onNodeWithText("Languages").performTextInput("English")
        goBack()
        compose.onNodeWithText("Samuel").assertExists()
        compose.runOnIdle { assertEquals("English", fields.text("user.languages")) }

        compose.onNodeWithText("Important people").performClick()
        compose.onNodeWithText("Add someone").performClick()
        compose.onNodeWithText("Who they are to you").performTextInput("sister")
        compose.onNodeWithText("Name").performTextInput("Kim")
        compose.mainClock.advanceTimeBy(1000)
        compose.runOnIdle { assertEquals(listOf("Kim" to "sister"), fields.people().map { it.name to it.who }) }
        compose.onNodeWithText("Name").performTextClearance()
        goBack()
        compose.onNodeWithText("Kim").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("Delete Kim?").assertExists()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertEquals(1, fields.people().size) }
    }
}
