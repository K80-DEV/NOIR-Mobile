package com.newoether.agora.ui.settings

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.data.FaceKind
import com.newoether.agora.data.FoldSettings
import com.newoether.agora.ui.fold.CharacterFile
import com.newoether.agora.ui.motion.AgoraMotionPolicy
import com.newoether.agora.ui.motion.LocalAgoraMotionPolicy
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "en-w400dp-h800dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FacePickerTest {
    @get:Rule val compose = createComposeRule()
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private var settings by mutableStateOf(FoldSettings())

    private fun import(name: String): Long {
        val file = File.createTempFile("character", ".noirface")
        val picture = ByteArrayOutputStream().also { Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("character.json"))
            zip.write("""{"format":1,"name":"$name","body":[0,0,1024,1024]}""".toByteArray())
            zip.putNextEntry(ZipEntry("body.png"))
            zip.write(picture.toByteArray())
        }
        return runBlocking { CharacterFile.save(app, Uri.fromFile(file))!! }
    }

    private fun show() {
        // Otherwise the faces never stand still. Like this, the page has to come to rest by itself.
        compose.setContent {
            CompositionLocalProvider(LocalAgoraMotionPolicy provides AgoraMotionPolicy(reduceMotion = true)) {
                MaterialTheme { FacePicker(settings) { settings = it(settings) } }
            }
        }
    }
    private fun seen(text: String, count: Int) = soon("$count of $text") { compose.onAllNodesWithText(text).fetchSemanticsNodes().size == count }
    private fun soon(what: String, condition: () -> Boolean) {
        try {
            compose.waitUntil(10_000, condition)
        } catch (e: ComposeTimeoutException) {
            throw AssertionError("Not seen: $what", e)
        }
    }

    @Test
    fun `without a character there is only the way to import one`() {
        show()
        seen("Import", 1)
        compose.onNodeWithText("Import").assertIsDisplayed()
        compose.onNodeWithText("Eyes").assertIsSelected()
        compose.onAllNodesWithText("Robin").assertCountEquals(0)
    }

    @Test
    fun `a name can be given and taken back`() {
        val named = FoldSettings().renamed(1, "Nova", "Echo").renamed(2, "x".repeat(99), "Robin")
        assertEquals(mapOf(1L to "Nova", 2L to "x".repeat(24)), named.characterNames)
        assertEquals(setOf(2L), named.renamed(1, " ", "Echo").characterNames.keys)
        assertEquals(setOf(1L), named.renamed(2, "Robin", "Robin").characterNames.keys)
    }

    @Test
    fun `characters can be chosen, renamed and deleted`() {
        val robin = import("Robin")
        val echo = import("Echo")
        show()
        seen("Robin", 1)
        seen("Echo", 1)
        seen("Import", 1)

        compose.onNodeWithText("Echo").performClick()
        // Now also beside the buttons to rename and to delete.
        seen("Echo", 2)
        assertEquals(FaceKind.CHARACTER to echo, settings.face to settings.faceCharacter)

        // The window to rename cannot be opened here: a text field in a dialog never comes to rest in Robolectric.
        compose.onNodeWithContentDescription("Rename").assertIsDisplayed()
        compose.runOnIdle { settings = settings.renamed(echo, "  Nova\n ", "Echo") }
        seen("Nova", 2)

        compose.onNodeWithContentDescription("Delete").performClick()
        seen("Delete", 1)
        compose.onNodeWithText("Delete").performClick()
        seen("Nova", 0)
        seen("Robin", 1)
        soon("the file to go") { runBlocking { CharacterFile.all(app) }.map { it.first } == listOf(robin) }
        assertEquals(FoldSettings(), settings)
    }
}
