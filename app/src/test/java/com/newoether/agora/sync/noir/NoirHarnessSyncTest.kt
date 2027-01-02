package com.newoether.agora.sync.noir

import com.newoether.agora.data.MediaKind
import com.newoether.agora.data.MemoryManager
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.data.SkillManager
import com.newoether.agora.viewmodel.work.SecondLook
import com.newoether.agora.viewmodel.work.WorkOptions
import com.newoether.agora.viewmodel.work.WorkRule
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class NoirHarnessSyncTest {
    /** The same texts as in tests/test_mobile_sync.py of the server. */
    private val texts = mapOf(
        "keep_going" to "off", "review" to "always",
        "rules" to """[{"files":"db/*","tell":"Grüße \"du\"\n\u0001","require":"*check*"},{"command":"rm *","refuse":"No."}]""",
        "dev" to """["new-in-app","tidy"]""", "notebook" to "off", "notebook_early" to "off", "notebook_tools" to "100", "notebook_thinking" to "50",
        "result" to "50000", "read_ahead" to "on", "media" to "pictures,files", "summary_at" to "70", "support_card" to "off",
    )

    private var here = NoirHarness()
    private var server = mapOf<String, NoirLibraryEntry>()
    private var knows = true
    private var base = emptyMap<String, String>()
    private val off = mutableSetOf<NoirSyncPart>()
    private val store = object : NoirHarnessStore {
        override suspend fun read() = here
        override suspend fun change(change: (NoirHarness) -> NoirHarness) { here = change(here) }
    }
    private val api = mockk<NoirSyncApi> {
        coEvery { library() } answers { NoirLibrarySnapshot("r", if (knows) server else emptyMap(), harness = knows) }
        coEvery { patchLibrary(any(), any(), any(), any()) } answers {
            assertEquals(knows, arg<Boolean>(3))
            firstArg<NoirLibraryPatch>().changes.forEach { (key, value) -> server = if (value == null) server - key else server + (key to value) }
        }
    }
    private val settings = mockk<SettingsManager> {
        every { systemPrompts } returns flowOf(emptyList())
        every { contextCompactPrompt } returns flowOf("")
    }
    private val library = NoirSyncLibrary(mockk<MemoryManager> { every { listFiles() } returns emptyList() }, settings, mockk<SkillManager>(), store) { it !in off }

    private suspend fun sync(keep: NoirKeep? = null) = library.sync(api, base, keep) { base = it }
    private fun there(name: String) = server["setting:harness.$name"]?.text
    private fun put(name: String, text: String?) {
        val key = "setting:harness.$name"
        server = if (text == null) server - key else server + (key to NoirLibraryEntry("", text))
    }

    @Test fun everySettingHasTheSameTextOnBothSides() {
        assertEquals(emptyMap<String, String>(), NoirHarness().entries())
        val all = texts.entries.fold(NoirHarness()) { state, (name, text) -> state.with(name, text) }
        assertEquals(texts, all.entries())
        assertEquals(WorkRule(files = "db/*", tell = "Grüße \"du\"\n\u0001", require = "*check*"), all.work.rules.first())
        assertTrue(all.media.leavesOut(MediaKind.PAGES))
        assertEquals(NoirHarness(), texts.keys.fold(all) { state, name -> state.with(name, null) })
        for ((name, wrong) in listOf("review" to "x", "rules" to "[{}]", "dev" to "x", "result" to "x", "summary_at" to "20", "new" to "x")) assertEquals(all, all.with(name, wrong))
        // What the server cannot do stays on the phone.
        assertEquals(emptyMap<String, String>(), NoirHarness(summaryAt = 100).entries())
    }

    @Test fun changesOnBothSidesDoNotGetInEachOthersWay() = runBlocking {
        assertEquals(0, sync())
        texts.forEach(::put)
        sync()
        assertEquals(texts, here.entries())
        here = here.copy(keepGoing = true)
        put("result", "16000")
        assertEquals(2, sync())
        assertEquals(null, there("keep_going"))
        assertEquals(16_000, here.notebook.result)
        // The same switch on both sides: the phone wins and nobody is asked.
        here = here.copy(work = here.work.copy(review = SecondLook.OFF))
        put("review", null)
        sync()
        assertEquals("off", there("review"))
        // Turned off on the website: everything is on here, too.
        put("dev", null)
        sync()
        assertEquals(false to emptySet<String>(), here.developer to here.work.off)
        assertEquals(0, sync())
    }

    @Test fun rulesThatBothSidesChangedAreAQuestion() = runBlocking {
        put("rules", """[{"command":"a","refuse":"b"}]""")
        sync()
        val mine = listOf(WorkRule(command = "mine", refuse = "b"))
        here = here.copy(work = here.work.copy(rules = mine))
        put("rules", """[{"command":"theirs","refuse":"b"}]""")
        try { sync(); fail("The user has to choose") } catch (review: NoirReviewException) { assertEquals(listOf("Harness"), review.items) }
        assertEquals(mine, here.work.rules)
        sync(NoirKeep.NOIR)
        assertEquals("theirs", here.work.rules.single().command)
        assertEquals(0, sync())
    }

    @Test fun anOlderServerOrASwitchThatIsOffChangesNothing() = runBlocking {
        here = texts.entries.fold(NoirHarness()) { state, (name, text) -> state.with(name, text) }
        sync()
        val kept = here
        knows = false
        assertEquals(0, sync())
        knows = true
        off += NoirSyncPart.HARNESS
        put("keep_going", null)
        put("dev", """["repeated"]""")
        assertEquals(1, sync())
        assertEquals(false to setOf("repeated"), here.keepGoing to here.work.off)
        off += NoirSyncPart.DEVELOPER
        put("dev", null)
        assertEquals(0, sync())
        assertEquals(kept.notebook, here.notebook)
        off.clear()
        assertEquals(2, sync())
        assertEquals(true to WorkOptions().off, here.keepGoing to here.work.off)
    }
}
