package com.newoether.agora.data

import android.util.Log
import androidx.datastore.preferences.core.edit
import com.newoether.agora.api.GenerationError
import com.newoether.agora.api.SpendingPeriod
import com.newoether.agora.api.StreamEvent
import com.newoether.agora.data.local.UsageLedgerRow
import io.mockk.every
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelLimitsTest {
    private val today = LocalDate.parse("2026-11-02")

    private fun row(date: String, model: String = "Chutes:big", input: Long = 1_000_000, cached: Long = 0, output: Long = 0, total: Long = input + output) =
        UsageLedgerRow(
            LocalDate.parse(date).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli() / UsageRecorder.BUCKET_MILLIS,
            model.substringBefore(':'), model, "chat", 1, total, input, cached, output, input,
        )

    @After
    fun tearDown() { SpendingGuard.source = null }

    @Test
    fun `sizes are read the way people write them`() {
        assertEquals(262_144, parseTokens("256K"))
        assertEquals(1_048_576, parseTokens(" 1 m "))
        assertEquals(393_216, parseTokens("0,375M"))
        assertEquals(200_000, parseTokens("200000"))
        for (text in listOf("", "K", "abc", "-5", "1", "2M", "1.2.3")) assertNull(text, parseTokens(text))
    }

    @Test
    fun `the model itself counts before its provider`() {
        val limits = mapOf("Chutes:" to 1, "Chutes:small" to 2)
        assertEquals(2, limits.forModel("Chutes:small"))
        assertEquals(1, limits.forModel("Chutes:org/other:free"))
        assertNull(limits.forModel("OpenAI:small"))
    }

    @Test
    fun `the smaller of chat and model wins`() {
        assertEquals(262_144, contextWindowFor(null, 262_144, 32_768))
        assertEquals(32_768, contextWindowFor(null, null, 32_768))
        assertEquals(262_144, contextWindowFor(1_048_576, 262_144, 32_768))
        assertEquals(65_536, contextWindowFor(65_536, 262_144, 32_768))
    }

    @Test
    fun `costs follow the price list`() {
        val price = ModelPrice(2.0, 10.0, 0.5)
        assertEquals(2 * 0.6 + 0.5 * 0.4 + 10 * 0.1, costOf(row("2026-11-02", cached = 400_000, output = 100_000), price), 1e-9)
        assertEquals(2.0, costOf(row("2026-11-02", cached = 400_000), ModelPrice(2.0, 10.0)), 1e-9)
        assertEquals("only a total", 2.0, costOf(row("2026-11-02", input = 0, total = 1_000_000), price), 1e-9)
    }

    @Test
    fun `day and month are added up and models without a price are named`() {
        val rows = listOf(
            row("2026-11-02"), row("2026-11-01"), row("2026-10-31"),
            row("2026-11-02", "OpenAI:x"), row("2026-11-02", "Local:mine"),
        )
        val spending = spendingOf(rows, mapOf("Chutes:" to ModelPrice(3.0, 0.0)), emptyList(), ZoneOffset.UTC, today)
        assertEquals(3.0, spending.today, 1e-9)
        assertEquals(6.0, spending.month, 1e-9)
        assertEquals(listOf("OpenAI:x"), spending.withoutPrice)
    }

    @Test
    fun `a notice comes near the limit, and never while it is off`() {
        val on = SpendingSettings(on = true, day = 1.0, month = 10.0)
        assertNull(noticeOf(on, Spending(0.7, 7.0)))
        assertEquals(SpendingNotice(SpendingPeriod.DAY, false, 0.8, 1.0), noticeOf(on, Spending(0.8, 1.0)))
        assertEquals(SpendingNotice(SpendingPeriod.DAY, true, 1.0, 1.0), noticeOf(on, Spending(1.0, 9.0)))
        assertNull(noticeOf(on.copy(on = false), Spending(5.0, 50.0)))
        assertFalse("off until the user turns it on", SpendingSettings().on)
    }

    private var asked = 0
    private suspend fun ask(model: String): StreamEvent = SpendingGuard.guard(model, flow { asked++; emit(StreamEvent.TextChunk("yes")) }).toList().single()

    private fun source(settings: SpendingSettings, rows: suspend () -> List<UsageLedgerRow> = { listOf(row("2026-11-02")) }): MutableList<String> {
        val told = mutableListOf<String>()
        SpendingGuard.source = SpendingGuard.Source(
            tellOnce = { key -> (key !in told).also { told += key } },
            settings = { settings }, custom = { emptyList() }, rowsSince = { rows() }, zone = { ZoneOffset.UTC }, today = { today },
        )
        return told
    }

    @Test
    fun `at the limit paid models stop, all others go on`() = runTest {
        val settings = SpendingSettings(on = true, day = 1.0, prices = mapOf("Chutes:" to ModelPrice(3.0, 0.0), "Free:" to ModelPrice(0.0, 0.0)))
        source(settings)
        val error = (ask("Chutes:big") as StreamEvent.Error).error
        assertEquals(GenerationError.SpendingLimit(SpendingPeriod.DAY, 3.0, 1.0), error)
        assertEquals("the provider was not asked", 0, asked)
        for (model in listOf("Free:x", "Unknown:x", "Local:x")) assertTrue(model, ask(model) is StreamEvent.TextChunk)

        source(settings.copy(on = false))
        assertTrue(ask("Chutes:big") is StreamEvent.TextChunk)
    }

    @Test
    fun `without stop it only tells, and a broken count does not block`() = runTest {
        val settings = SpendingSettings(on = true, stop = false, day = 1.0, prices = mapOf("Chutes:" to ModelPrice(3.0, 0.0)))
        val told = source(settings)
        assertTrue(ask("Chutes:big") is StreamEvent.TextChunk)
        assertEquals(1, told.size)
        assertEquals(SpendingNotice(SpendingPeriod.DAY, true, 3.0, 1.0), SpendingGuard.notices.first())
        source(settings.copy(stop = true)) { error("no database") }
        mockkStatic(Log::class)
        try {
            every { Log.e(any(), any()) } returns 0
            every { Log.e(any(), any(), any()) } returns 0
            assertTrue(ask("Chutes:big") is StreamEvent.TextChunk)
        } finally {
            unmockkStatic(Log::class)
        }
    }

    @Test
    fun `limits and prices are kept, follow a renamed model and move with the settings file`() = runTest {
        withImageQualityTestSettings { manager, context ->
            assertEquals(emptyMap<String, Int>(), manager.contextLimits.limits.first())
            assertEquals(SpendingSettings(), manager.spending.settings.first())
            manager.contextLimits.save(mapOf("Chutes:" to 1_048_576, "Chutes:old" to 262_144, "Chutes:gone" to 8_192))
            val spending = SpendingSettings(on = true, stop = false, day = 2.0, prices = mapOf("Chutes:old" to ModelPrice(1.0, 2.0, 0.1)))
            manager.spending.save(spending)
            context.dataStore.edit { prefs -> prefs.changeBackupModels { if (it == "Chutes:old") "Chutes:new" else it.takeIf { id -> id != "Chutes:gone" } } }
            val limits = mapOf("Chutes:" to 1_048_576, "Chutes:new" to 262_144)
            assertEquals(limits, manager.contextLimits.limits.first())
            val renamed = spending.copy(prices = mapOf("Chutes:new" to ModelPrice(1.0, 2.0, 0.1)))
            assertEquals(renamed, manager.spending.settings.first())

            val file = PortableSettingsArchive.toJsonObject(manager, false)
            manager.contextLimits.save(emptyMap())
            manager.spending.save(SpendingSettings())
            PortableSettingsArchive.restoreFromJsonObject(
                obj = file, sm = manager, replace = false, allowLegacySecrets = false, restoredCustomFont = null, resolveSystemPromptId = { it },
            )
            assertEquals(limits, manager.contextLimits.limits.first())
            assertEquals(renamed, manager.spending.settings.first())

            assertTrue(manager.spending.tellOnce("a"))
            assertFalse(manager.spending.tellOnce("a"))
            assertTrue(manager.chatList.open.first())
            manager.chatList.save(false)
            assertFalse(manager.chatList.open.first())
        }
    }
}
