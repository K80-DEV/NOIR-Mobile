package com.newoether.agora.sync.noir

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
    private val settings = mockk<SettingsManager> {
        every { systemPrompts } returns prompts
        every { contextCompactPrompt } returns flowOf("")
        coEvery { saveSystemPrompts(any()) } answers { prompts.value = firstArg() }
    }
    private val memory = mockk<MemoryManager> { every { listFiles() } returns emptyList() }
    private var server = mapOf<String, NoirLibraryEntry>()
    private var skillful = true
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
        coEvery { library() } answers { NoirLibrarySnapshot("r", if (skillful) server else server.filterKeys { !it.startsWith("skill:") }, skillful) }
        coEvery { patchLibrary(any(), any()) } answers {
            if (!secondArg<Boolean>()) assertTrue(firstArg<NoirLibraryPatch>().changes.keys.none { it.startsWith("skill:") })
            firstArg<NoirLibraryPatch>().changes.forEach { (key, value) -> server = if (value == null) server - key else server + (key to value) }
            mockk(relaxed = true)
        }
    }
    private val library = NoirSyncLibrary(memory, settings, skills)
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
        files["cook.md"] = "x".repeat(70_000) to ""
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
