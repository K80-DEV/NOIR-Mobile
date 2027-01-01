package com.newoether.agora.sync.noir

import android.content.Context
import com.newoether.agora.data.FaceKind
import io.mockk.coEvery
import io.mockk.mockk
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class NoirSyncPartsTest {
    @get:Rule val folder = TemporaryFolder()
    private val store = RuntimeEnvironment.getApplication().getSharedPreferences("parts", Context.MODE_PRIVATE)
    private var failure: Exception? = null
    private var off = listOf<String>()
    private var picture: ByteArray? = null
    private val api = mockk<NoirSyncApi> {
        coEvery { partsOff() } answers { failure?.let { throw it }; NoirPartsOff(off) }
        coEvery { setPartsOff(any()) } answers { off = firstArg<NoirPartsOff>().off }
        coEvery { faceFile(any()) } answers { failure?.let { throw it }; NoirStoredFile(picture?.let(::hash).orEmpty()) }
        coEvery { sendFaceFile(any(), any(), any()) } answers { assertEquals(hash(secondArg()), thirdArg<String>()); picture = secondArg() }
        coEvery { removeFaceFile(any()) } answers { picture = null }
        coEvery { fetchFaceFile(any()) } answers { picture!! }
    }

    private fun hash(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test fun theChoiceIsTheSameOnBothSides() = runBlocking {
        val parts = NoirSyncParts(store)
        off = listOf("tasks")
        parts.turn(NoirSyncPart.CHATS, false)
        // The first time, both count.
        parts.sync(api, "a")
        assertEquals(setOf("chats", "tasks"), off.toSet())
        assertEquals(off.toSet(), parts.off.value)
        // Then the side that changed.
        off = listOf("chats")
        parts.sync(api, "a")
        assertTrue(parts.syncs(NoirSyncPart.TASKS) && !parts.syncs(NoirSyncPart.CHATS))
        parts.turn(NoirSyncPart.CHATS, true)
        parts.sync(api, "a")
        assertEquals(emptyList<String>(), off)
        parts.turn(NoirSyncPart.FACE, false)
        assertEquals(setOf("face"), NoirSyncParts(store).off.value)
    }

    @Test fun withoutAnAnswerNothingMayMoveButAnOlderServerIsFine() = runBlocking {
        val parts = NoirSyncParts(store)
        parts.turn(NoirSyncPart.SKILLS, false)
        failure = NoirHttpException(404, "unknown mobile sync route")
        parts.sync(api, "a")
        assertEquals(setOf("skills"), parts.off.value)
        failure = IOException("no connection")
        assertTrue(runCatching { parts.sync(api, "a") }.exceptionOrNull() is IOException)
    }

    private var chosen: File? = null
    private var face = FaceKind.PICTURE
    private var readable = true
    private val files = NoirFaceFiles(store, { face }, listOf(FacePart(FaceKind.PICTURE, { chosen }) { bytes ->
        if (readable) choose(bytes.decodeToString())
        readable
    }))

    private fun choose(text: String?) { chosen = text?.let { File(folder.root, "picture").apply { writeText(it) } } }
    private fun sync() = runBlocking { files.sync(api, "a") }
    private fun both() = chosen?.readText() to picture?.decodeToString()

    @Test fun aPictureTravelsInBothDirections() {
        assertEquals(0, sync())
        choose("phone")
        assertEquals(1, sync())
        assertEquals("phone" to "phone", both())
        assertEquals(0, sync())
        picture = "web".toByteArray()
        assertEquals(1, sync())
        assertEquals("web" to "web", both())
        choose("phone 2")
        picture = "web 2".toByteArray()
        assertEquals(1, sync())
        assertEquals("phone 2" to "phone 2", both())
        choose(null)
        assertEquals(1, sync())
        assertEquals(null to null, both())
        assertEquals(0, sync())
    }

    @Test fun aNewPhoneGetsWhatIsThere() {
        picture = "web".toByteArray()
        assertEquals(1, sync())
        assertEquals("web" to "web", both())
        assertEquals(0, sync())
    }

    @Test fun whatIsRemovedThereStaysHereUntilItIsTheFaceAgain() {
        choose("phone")
        sync()
        picture = null
        face = FaceKind.EYES
        assertEquals(0, sync())
        assertEquals("phone" to null, both())
        face = FaceKind.PICTURE
        assertEquals(1, sync())
        assertEquals("phone" to "phone", both())
    }

    @Test fun aFileThatCannotBeShownChangesNothingAndIsNotAskedForAgain() {
        choose("phone")
        sync()
        picture = "newer".toByteArray()
        readable = false
        assertEquals(0, sync())
        assertEquals("phone" to "newer", both())
        failure = NoirHttpException(404, "unknown mobile sync route")
        assertEquals(0, sync())
    }
}
