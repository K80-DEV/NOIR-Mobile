package com.newoether.agora.data

import com.newoether.agora.model.RequestPace
import com.newoether.agora.model.RequestTokenUsageAccumulator
import com.newoether.agora.model.TokenUsage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedsTest {
    private val now = 10_000_000L

    private fun request(input: Int, cached: Int?, waitMs: Long?, output: Int = 100, writeMs: Long = 2_000, minutesAgo: Int = 0, model: String = "m", chat: String = "c", thinking: Int? = null, seen: Boolean = false) =
        Speeds.sample(
            model, chat,
            TokenUsage(input + output, inputTokenCount = input, cachedInputTokenCount = cached, outputTokenCount = output, reasoningTokenCount = thinking, generationDurationMs = writeMs),
            RequestPace(waitMs, seen), now - minutesAgo * 60_000L,
        )

    private fun average(vararg samples: SpeedSample, minutes: Int = 15) = Speeds.average(samples.toList(), "c", minutes, now)

    @Test fun theCacheDoesNotMakeReadingLookFast() {
        // 100,000 tokens in a second, but only 2,000 of them were read.
        val one = average(request(100_000, 98_000, 1_000))!!
        assertEquals(2_000.0, one.read!!, 0.01)
        assertEquals(50.0, one.write!!, 0.01)
        assertEquals(0.98, one.cachedShare!!, 0.0001)
        // Almost everything cached: the wait is the network, so this request says nothing about reading.
        val more = average(request(100_000, 98_000, 1_000), request(100_000, 99_950, 1_000))!!
        assertEquals(2_000.0, more.read!!, 0.01)
        assertEquals(0.98975, more.cachedShare!!, 0.0001)
        val none = average(request(100_000, 99_950, 1_000))!!
        assertNull(none.read)
        assertTrue(none.allCached)
    }

    @Test fun longRequestsWeighMore() {
        val both = average(request(9_000, 0, 3_000, output = 900, writeMs = 9_000), request(1_000, 0, 1_000, output = 100, writeMs = 1_000 / 2))!!
        assertEquals(2_500.0, both.read!!, 0.01)
        assertEquals(1_000 / 9.5, both.write!!, 0.01)
        assertEquals(2_000L, both.firstMs)
    }

    @Test fun onlyTheTimeAndTheModelOfTheChatCount() {
        val old = request(5_000, 0, 1_000, minutesAgo = 20)
        assertNull(average(old))
        assertEquals(2, average(old, request(5_000, 0, 5_000), minutes = 60)!!.requests)
        val other = average(request(5_000, 0, 1_000, model = "m"), request(5_000, 0, 2_000, model = "x", chat = "other"), request(5_000, 0, 5_000, chat = "other"))!!
        assertEquals("m", other.model)
        assertEquals(10_000 / 6.0, other.read!!, 0.01)
        assertNull(Speeds.average(listOf(old), "nobody", 60, now))
    }

    @Test fun unknownCacheIsSaidAndNeverMixedWithKnownNumbers() {
        val unknown = average(request(50_000, null, 1_000))!!
        assertTrue(unknown.cacheUnknown)
        assertNull(unknown.cachedShare)
        assertEquals(50_000.0, unknown.read!!, 0.01)
        val mixed = average(request(50_000, null, 1_000), request(4_000, 0, 2_000))!!
        assertFalse(mixed.cacheUnknown)
        assertEquals(2_000.0, mixed.read!!, 0.01)
    }

    @Test fun hiddenThinkingAndBurstsAreLeftOut() {
        val hidden = average(request(5_000, 0, 30_000, output = 5_000, thinking = 4_900))!!
        assertNull(hidden.read)
        assertNull(hidden.write)
        // The user waited for it all the same.
        assertEquals(30_000L, hidden.firstMs)
        assertEquals(50.0, average(request(5_000, 0, 1_000, thinking = 50, seen = true))!!.write!!, 0.01)
        assertNull(average(request(5_000, 0, 1_000, output = 2_000, writeMs = 5))!!.write)
    }

    @Test fun theWaitIsMeasuredUntilTheFirstWordAndNotAcrossARetry() {
        var time = 0L
        val counter = RequestTokenUsageAccumulator { time * 1_000_000 }
        counter.beginRequest()
        time = 700
        counter.observeGenerationContent(thought = true)
        time = 900
        counter.observeGenerationContent()
        counter.finishRequest()
        assertEquals(RequestPace(700, true), counter.pace)
        counter.beginRequest()
        time = 5_000
        counter.resetCurrentAttempt()
        time = 6_000
        counter.observeGenerationContent()
        counter.finishRequest()
        assertEquals(RequestPace(null, false), counter.pace)
    }
}
