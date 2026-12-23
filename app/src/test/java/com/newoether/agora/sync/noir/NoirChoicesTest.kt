package com.newoether.agora.sync.noir

import com.newoether.agora.data.MemoryManager
import com.newoether.agora.data.PromptItemType
import com.newoether.agora.data.PromptTemplateItem
import com.newoether.agora.data.SettingsManager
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
    private val api = mockk<NoirSyncApi> {
        coEvery { library() } answers { NoirLibrarySnapshot("r", server) }
        coEvery { patchLibrary(any()) } answers {
            firstArg<NoirLibraryPatch>().changes.forEach { (key, value) -> server = if (value == null) server - key else server + (key to value) }
            mockk(relaxed = true)
        }
    }
    private val library = NoirSyncLibrary(memory, settings)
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
