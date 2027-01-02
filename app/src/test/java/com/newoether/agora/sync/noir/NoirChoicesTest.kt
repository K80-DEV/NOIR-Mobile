package com.newoether.agora.sync.noir

import com.newoether.agora.data.FaceKind
import com.newoether.agora.data.FoldFeature
import com.newoether.agora.data.FoldSettings
import com.newoether.agora.data.FoldSettingsStore
import com.newoether.agora.data.MemoryManager
import com.newoether.agora.data.PromptItemType
import com.newoether.agora.data.PromptTemplateItem
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.data.SkillManager
import com.newoether.agora.data.SystemPromptEntry
import com.newoether.agora.ui.settings.datacontrol.noirChoices
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class NoirChoicesTest {
    private val prompts = MutableStateFlow(listOf(SystemPromptEntry(id = "p", title = "Agent", content = "first")))
    private val look = MutableStateFlow(FoldSettings())
    private val faces = mockk<FoldSettingsStore> {
        every { settings } returns look
        coEvery { change(any()) } answers { look.value = firstArg<(FoldSettings) -> FoldSettings>()(look.value) }
    }
    private val settings = mockk<SettingsManager> {
        every { foldables } returns faces
        every { systemPrompts } returns prompts
        every { contextCompactPrompt } returns flowOf("")
        coEvery { saveSystemPrompts(any()) } answers { prompts.value = firstArg() }
    }
    private val memory = mockk<MemoryManager> { every { listFiles() } returns emptyList() }
    private var server = mapOf<String, NoirLibraryEntry>()
    private var skillful = true
    private var faced = true
    private var longest = 256 * 1024
    private val files = sortedMapOf<String, Pair<String, String>>()
    private val skills = mockk<SkillManager> {
        every { listFiles() } answers { files.map { SkillManager.SkillFileInfo(it.key, it.value.second) } }
        every { readFile(any()) } answers { files.getValue(firstArg()).first }
        every { getDescription(any()) } answers { files[firstArg<String>()]?.second.orEmpty() }
        every { createFile(any(), any(), any()) } answers { files[firstArg()] = secondArg<String>() to thirdArg<String>(); "" }
        every { editFile(any(), any(), any(), any(), any(), any()) } answers { files[firstArg()] = secondArg<String>() to arg<String>(3); "" }
        every { deleteFile(any()) } answers { files.remove(firstArg<String>()); "" }
    }
    private val api = mockk<NoirSyncApi> {
        coEvery { library() } answers { NoirLibrarySnapshot("r", server.filterKeys { (skillful || !it.startsWith("skill:")) && (faced || it != "setting:face") }, skillful, faced, skillBytes = longest) }
        coEvery { patchLibrary(any(), any(), any(), any()) } answers {
            if (!secondArg<Boolean>()) assertTrue(firstArg<NoirLibraryPatch>().changes.keys.none { it.startsWith("skill:") })
            firstArg<NoirLibraryPatch>().changes.forEach { (key, value) -> server = if (value == null) server - key else server + (key to value) }
            mockk(relaxed = true)
        }
    }
    private val off = mutableSetOf<NoirSyncPart>()
    private val library = NoirSyncLibrary(memory, settings, skills) { it !in off }
    private var base = emptyMap<String, String>()

    private suspend fun sync(keep: NoirKeep? = null) = library.sync(api, base, keep) { base = it }

    private suspend fun expectChoice() {
        try {
            sync()
        } catch (review: NoirReviewException) {
            assertEquals(listOf("Agent"), review.items)
            return
        }
        fail("The user has to choose")
    }

    private suspend fun bothChanged() {
        sync()
        assertEquals("first", server.getValue("prompt:p").text)
        prompts.value = prompts.value.map { it.copy(content = "phone") }
        server = mapOf("prompt:p" to NoirLibraryEntry("Agent", "noir"))
        expectChoice()
        assertEquals("phone", prompts.value.single().content)
        assertEquals("noir", server.getValue("prompt:p").text)
    }

    @Test fun aLongSkillWaitsForAServerThatTakesIt() = runBlocking {
        longest = 64 * 1024
        files["long.md"] = "a".repeat(100_000) to ""
        files["short.md"] = "b" to ""
        sync()
        assertEquals(setOf("skill:short.md"), server.keys.filter { it.startsWith("skill:") }.toSet())
        longest = 256 * 1024
        sync()
        assertEquals(100_000, server.getValue("skill:long.md").text.length)
        // Back on the older server it stays where it is.
        longest = 64 * 1024
        server = server - "skill:long.md"
        sync()
        assertTrue("long.md" in files)
        assertEquals(0, sync())
    }

    @Test fun accountDataCanKeepThePhoneVersion() = runBlocking {
        bothChanged()
        sync(NoirKeep.PHONE)
        assertEquals("phone", server.getValue("prompt:p").text)
        assertEquals(0, sync())
    }

    @Test fun accountDataCanKeepTheNoirVersion() = runBlocking {
        bothChanged()
        sync(NoirKeep.NOIR)
        assertEquals("noir", prompts.value.single().content)
        assertEquals(0, sync())
    }

    private suspend fun severalParts() {
        sync()
        val parts = listOf("one", "two").map { PromptTemplateItem(type = PromptItemType.CUSTOM, value = it) }
        prompts.value = prompts.value.map { it.copy(systemItems = parts) }
        expectChoice()
    }

    @Test fun aPromptOfSeveralPartsStaysOnThePhoneAndIsNotAskedAboutAgain() = runBlocking {
        severalParts()
        sync(NoirKeep.PHONE)
        assertEquals("first", server.getValue("prompt:p").text)
        assertEquals(2, prompts.value.single().systemItems.size)
        assertEquals(0, sync())
        server = mapOf("prompt:p" to NoirLibraryEntry("Agent", "newer"))
        expectChoice()
    }

    @Test fun aPromptOfSeveralPartsCanBeReplacedByTheNoirVersion() = runBlocking {
        severalParts()
        sync(NoirKeep.NOIR)
        assertEquals("first", prompts.value.single().content)
        assertTrue(prompts.value.single().systemItems.isEmpty())
        assertEquals(0, sync())
    }

    @Test fun skillsTravelInBothDirections() = runBlocking {
        files["cook.md"] = "# Cooking" to "How to cook"
        server = mapOf("skill:web.md" to NoirLibraryEntry("", "From NOIR"))
        sync()
        assertEquals(NoirLibraryEntry("How to cook", "# Cooking"), server["skill:cook.md"])
        assertEquals("From NOIR" to "", files["web.md"])
        assertEquals(0, sync())
        server = server + ("skill:cook.md" to NoirLibraryEntry("How to bake", "# Baking")) - "skill:web.md"
        assertEquals(2, sync())
        assertEquals(mapOf("cook.md" to ("# Baking" to "How to bake")), files.toMap())
        files.clear()
        assertEquals(1, sync())
        assertTrue(server.keys.none { it.startsWith("skill:") })
    }

    @Test fun theFaceTravelsInBothDirections() = runBlocking {
        val face = "setting:face"
        sync()
        assertTrue(face !in server)
        look.value = look.value.copy(faceKey = FaceKind.CAT.key, textFaceSize = 64, bend = 40)
        assertEquals(1, sync())
        // The same text as in tests/test_mobile_sync.py of the server.
        assertEquals("""{"face":"cat","color":"neon","small":true,"size":64}""", server.getValue(face).text)
        server = server + (face to NoirLibraryEntry("", """{"face":"robot","color":"ice","small":false,"size":48}"""))
        assertEquals(1, sync())
        assertEquals(listOf("robot", "ice", 48, false, 40), look.value.run { listOf(faceKey, faceColorKey, textFaceSize, on(FoldFeature.TEXT_FACE), bend) })
        assertEquals(0, sync())
        // Changed on both sides: nobody is asked, the phone wins.
        look.value = look.value.copy(textFaceSize = 80)
        server = server + (face to NoirLibraryEntry("", """{"face":"visor","color":"ice","small":true,"size":24}"""))
        assertEquals(1, sync())
        assertTrue(server.getValue(face).text.endsWith("\"size\":80}"))
        // The usual face again.
        server = server - face
        assertEquals(1, sync())
        assertEquals(FoldSettings(bend = 40), look.value)
    }

    @Test fun aPartThatIsOffStaysAsItIsOnBothSidesAndGoesOnLater() = runBlocking {
        files["cook.md"] = "# Cooking" to ""
        files["old.md"] = "old" to ""
        sync()
        val before = server
        off += listOf(NoirSyncPart.SKILLS, NoirSyncPart.FACE)
        files["cook.md"] = "# Baking" to ""
        files.remove("old.md")
        look.value = look.value.copy(faceKey = FaceKind.CAT.key)
        server = server + ("skill:web.md" to NoirLibraryEntry("", "web"))
        prompts.value = prompts.value.map { it.copy(content = "second") }
        // Only the prompt moves.
        assertEquals(1, sync())
        assertEquals(before.filterKeys { it.startsWith("skill:") } + ("skill:web.md" to NoirLibraryEntry("", "web")), server.filterKeys { it.startsWith("skill:") })
        assertTrue("setting:face" !in server)
        assertEquals(setOf("cook.md"), files.keys.toSet())
        off.clear()
        assertEquals(4, sync())
        assertEquals("# Baking", server.getValue("skill:cook.md").text)
        assertTrue("skill:old.md" !in server)
        assertEquals("web" to "", files["web.md"])
        assertTrue("setting:face" in server)
    }

    @Test fun anOlderServerKnowsNothingOfTheFace() = runBlocking {
        look.value = look.value.copy(faceKey = FaceKind.CAT.key)
        sync()
        val kept = server
        faced = false
        assertEquals(0, sync())
        assertEquals(kept, server)
        assertEquals(FaceKind.CAT, look.value.face)
        faced = true
        assertEquals(0, sync())
        assertEquals(FaceKind.CAT, look.value.face)
        val strange = FoldSettings(faceKey = "cat").withFace("""{"face":"dragon","color":"ice","small":true,"size":900,"new":1}""")
        assertEquals(listOf("cat", "ice", 96), strange.run { listOf(faceKey, faceColorKey, textFaceSize) })
        assertEquals(strange, strange.withFace("no face"))
    }

    @Test fun anOlderServerOrALongSkillDeletesNothing() = runBlocking {
        files["cook.md"] = "# Cooking" to ""
        sync()
        skillful = false
        assertEquals(0, sync())
        files["cook.md"] = "# Baking" to ""
        assertEquals(0, sync())
        skillful = true
        assertEquals(1, sync())
        assertEquals("# Baking", server.getValue("skill:cook.md").text)
        files["cook.md"] = "x".repeat(300_000) to ""
        assertEquals(0, sync())
        assertEquals("# Baking", server.getValue("skill:cook.md").text)
        assertEquals(1, files.size)
    }

    @Test fun eachChatIsListedOnce() {
        val links = listOf(NoirBinding("a", "remote-a"), NoirBinding("gone", "remote-gone"))
        val found = noirChoices(
            NoirReview(setOf("a", "remote-a", "gone", "remote-gone", "unlinked"), listOf("Agent")),
            mapOf("a" to "Chat A", "unlinked" to "Chat B", "fine" to "Chat C"),
            mapOf("remote-a" to "Chat A", "remote-gone" to "Deleted here"),
            links, "Account data", "On the server",
        )
        assertEquals(listOf("Account data", "Chat A", "Chat B", "Deleted here"), found.map { it.title })
        assertEquals(listOf(true, true, true, false), found.map { it.onPhone })
        assertEquals("remote-gone", found.last().id)
    }
}
