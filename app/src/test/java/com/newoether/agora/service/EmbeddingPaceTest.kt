package com.newoether.agora.service

import com.newoether.agora.api.EmbeddingProviderBusy
import com.newoether.agora.util.DebugLog
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.unmockkAll
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class EmbeddingPaceTest {
    @Before fun quiet() { mockkObject(DebugLog); every { DebugLog.w(any(), any()) } returns Unit }
    @After fun tearDown() = unmockkAll()

    @Test fun aBusyProviderGetsFewerRequestsAndEveryTextInTheEnd() = runTest {
        val pace = EmbeddingPace(4)
        var now = 0
        var late = 0
        val answers = (1..40).map { n ->
            async {
                pace.send({ false }) {
                    now++
                    try {
                        delay(100)
                        if (now > 2) throw EmbeddingProviderBusy(429)
                        if (n > 30) late = maxOf(late, now)
                        n
                    } finally { now-- }
                }
            }
        }.awaitAll()
        assertEquals((1..40).toList(), answers)
        assertEquals(2, late)
    }

    @Test fun itGivesUpWhenTheProviderStaysBusyOrTimeIsUp() = runTest {
        var tries = 0
        assertNull(EmbeddingPace(1).send<Int>({ false }) { tries++; throw EmbeddingProviderBusy(503) })
        assertEquals(5, tries)
        val before = currentTime
        assertNull(EmbeddingPace(1).send<Int>({ true }) { throw EmbeddingProviderBusy(503) })
        assertEquals(before, currentTime)
    }

    @Test fun repeatedTextsKeepTheirPlace() = runTest {
        val texts = RepeatedTexts()
        val asked = mutableListOf<List<String>>()
        val compute: suspend (List<String>) -> List<FloatArray?> = { asked += it; it.map { t -> if (t == "bad") null else floatArrayOf(t.length.toFloat()) } }
        val first = texts.embed(listOf("yes", "bad", "yes", "okay"), compute)!!
        assertEquals(listOf(3f, null, 3f, 4f), first.map { it?.single() })
        assertArrayEquals(floatArrayOf(4f), texts.embed(listOf("okay", "bad"), compute)!!.first(), 0f)
        assertEquals(listOf(listOf("yes", "bad", "okay"), listOf("bad")), asked)
        assertNull(texts.embed(listOf("new")) { emptyList() })
    }
}
