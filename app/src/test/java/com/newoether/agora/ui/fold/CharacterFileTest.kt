package com.newoether.agora.ui.fold

import android.app.Application
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import com.newoether.agora.viewmodel.VoiceChatPhase
import com.newoether.agora.viewmodel.VoiceChatUiState
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CharacterFileTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun picture(width: Int = 64, height: Int = width): ByteArray = ByteArrayOutputStream().also {
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF3080C0.toInt()) }.compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    private fun file(rig: String, vararg parts: Pair<String, ByteArray>): File = File.createTempFile("character", ".noirface").also { file ->
        ZipOutputStream(file.outputStream()).use { zip ->
            (listOf("character.json" to rig.toByteArray()) + parts).forEach { (name, bytes) -> zip.putNextEntry(ZipEntry(name)); zip.write(bytes) }
        }
    }

    private val plain = """{"format":1,"name":"Robin","body":[0,0,1024,1024]}"""
    private val full = """{"format":1,"name":"Robin","body":[0,0,1024,1024],"later":true,
        "neck":{"pivot":[512,700],"rows":[600,740]},"ears":[[200,400,60]],
        "eyes":[{"lens":[[400,400],[500,400],[450,480]],"start":[400,440],"end":[500,440],"top":400,"bottom":480,"right":true,
            "lid":["#102030","#203040","#304050"],"line":"#000000","lash":"#000000"}],
        "brows":{"inner":[[480,380,20]],"outer":[[420,380,20]],"rows":[390,410]},
        "mouth":{"at":[512,600],"half":50,"lips":[[460,600],[512,606],[562,600]],"chin":[512,640,30]},
        "cheeks":[[430,550,40]],"tear":[450,500],"chest":[700,780,810,855],
        "friend":{"body":[600,500,200,300],"hip":[700,780],"neck":[700,650],"hipRows":[720,780],"neckRows":[630,660],"feetRows":[760,800],
            "eyes":[[[680,600],[690,590],[700,600]]],"mouth":[700,630],"page":[650,700,11,40]}}"""

    @Test
    fun `a character without any moving part is fine`() {
        val read = CharacterFile.read(file(plain, "My figure/body.png" to picture()))
        assertEquals("Robin", read?.name)
        assertNull(read?.friend)
    }

    @Test
    fun `every part can be drawn with every feeling`() {
        val puppet = CharacterPuppet(CharacterFile.read(file(full, "body.png" to picture(), "back.png" to picture(), "friend.png" to picture(40, 60)))!!)
        for (feeling in Feeling.entries) for (close in listOf(true, false)) {
            val image = ImageBitmap(120, 120)
            val look = faceLook(VoiceChatUiState(VoiceChatPhase.AI_SPEAKING, spectrumBars = List(5) { 0.8f }), 0.4f, FacePhase(0f, 0f, 1f, 0f)).copy(expression = feeling.expression)
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(image), Size(120f, 120f)) { puppet.draw(this, look, 0.4f, close) }
            assertTrue("$feeling", image.asAndroidBitmap().getPixel(60, 30) != 0)
        }
        assertEquals(Offset(1f, 2f), listOf(1f, 2f).at())
    }

    @Test
    fun `whatever cannot be shown is refused`() {
        val body = "body.png" to picture()
        fun changed(from: String, to: String) = full.replace(from, to).also { assertTrue(from, it != full) }
        val friend = "friend.png" to picture()
        assertNotNull(CharacterFile.read(file(full, body, friend)))
        for (rig in listOf("", "[]", "{", plain.replace(":1,", ":2,"), plain.replace("Robin", " "), plain.replace("1024]", "0]"), plain.replace("[0,0,1024,1024]", "[0,0]"),
            changed("[600,740]", "[740,600]"), changed("[600,740]", "[600,600]"), changed("#102030", "red"), changed("[512,640,30]", "[512,640,0]"),
            changed("[200,400,60]", "[200,1e30,60]"), changed("[460,600],", ""), changed("\"half\":50", "\"half\":0"), changed("[650,700,11,40]", "[650]"),
            changed("[[200,400,60]]", List(500) { "[1,1,1]" }.toString()), plain + " ".repeat(70_000)))
            assertNull(rig.take(300), CharacterFile.read(file(rig, body, friend)))
        assertNull("no picture", CharacterFile.read(file(plain)))
        assertNull("no friend", CharacterFile.read(file(full, body)))
        assertNull("not a picture", CharacterFile.read(file(plain, "body.png" to ByteArray(500) { 7 })))
        assertNull("a picture that is too large", CharacterFile.read(file(plain, "body.png" to picture(2100, 20))))
        assertNull("a small file that unpacks to a large one", CharacterFile.read(file(plain, "body.png" to ByteArray(9 * 1024 * 1024))))
        assertNull("not a zip", CharacterFile.read(File.createTempFile("picture", ".png").apply { writeBytes(picture()) }))
    }

    @Test
    fun `several characters live side by side, and a bad file changes nothing`() = runTest {
        suspend fun save(rig: String) = CharacterFile.save(app, Uri.fromFile(file(rig, "body.png" to picture())))
        val robin = save(plain)!!
        val echo = save(plain.replace("Robin", "Echo\n"))!!
        assertNull(save("{}"))
        assertNull(CharacterFile.save(app, Uri.fromFile(File("/nothing/here"))))
        assertEquals(listOf(robin to "Robin", echo to "Echo"), CharacterFile.all(app).map { (id, character) -> id to character.name })
        assertEquals(16, CharacterFile.all(app).first().second.body.width)
        assertEquals("Robin", CharacterFile.load(app, robin).second?.name)
        assertEquals(64, CharacterFile.loaded(robin)?.second?.body?.width)
        assertNull(CharacterFile.loaded(echo))
        assertNull(CharacterFile.load(app, 0).second)
        CharacterFile.load(app, robin)
        CharacterFile.delete(app, robin)
        assertNull(CharacterFile.load(app, robin).second)
        assertEquals(listOf(echo), CharacterFile.all(app).map { it.first })
        assertEquals(1, File(app.filesDir, "characters").list()?.size)
    }
}
