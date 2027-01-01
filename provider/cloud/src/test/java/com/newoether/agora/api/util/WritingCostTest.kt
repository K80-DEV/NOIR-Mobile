package com.newoether.agora.api.util

import java.lang.management.ManagementFactory
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Once, writing a file of 200 KB made 10 GB of copies, because each piece copied everything before it. */
class WritingCostTest {
    private fun megabytes(work: () -> Unit): Long {
        val bean = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val before = bean.getThreadAllocatedBytes(Thread.currentThread().id)
        work()
        return (bean.getThreadAllocatedBytes(Thread.currentThread().id) - before) / 1_000_000
    }

    @Test fun `a long file is not copied for every piece`() {
        var time = 0L
        val pieces = List(50_000) { (1_000 + it % 9_000).toString() }
        val written = ToolArgumentAccumulator(now = { time })
        var shown = 0
        val cost = megabytes { pieces.forEach { time += 5; written.append(it); if (written.isDue()) shown += written.toString().length } }
        assertTrue("$cost MB", cost < 150)
        assertTrue(shown > 0)
        assertEquals(pieces.joinToString(""), written.toString())
    }

    @Test fun `short arguments are shown with every piece and long ones after a pause`() {
        var time = 0L
        val written = ToolArgumentAccumulator(now = { time })
        repeat(20) { written.append("a$it"); assertTrue(written.isDue()) }
        written.replace("x".repeat(50_000))
        assertFalse(written.isDue())
        time += 179; assertFalse(written.isDue())
        time += 1; assertTrue(written.isDue())
        assertFalse(written.isDue())
        time -= 100; assertTrue("a clock that goes back must not stop it", written.isDue())
    }

    /** As it was before it became cheap. */
    private fun plain(before: String, piece: String): String = when {
        piece.isEmpty() -> before
        before.isEmpty() -> piece
        before.length >= 2 && piece.length >= 2 && piece == before -> before
        before.length >= 2 && piece.length > before.length && piece.startsWith(before) -> piece
        before.length >= 2 && piece.length >= 16 && piece.length * 2 >= before.length && before.startsWith(piece) -> before
        else -> before + piece
    }

    @Test fun `the result is the same as before`() {
        val random = Random(7)
        repeat(3_000) {
            val now = ToolArgumentAccumulator()
            var before = ""
            repeat(random.nextInt(1, 14)) {
                val piece = when (random.nextInt(5)) {
                    0 -> before
                    1 -> before + "ab{"[random.nextInt(3)]
                    2 -> before.take(random.nextInt(before.length + 1))
                    else -> List(random.nextInt(0, 9)) { "ab{\""[random.nextInt(4)] }.joinToString("")
                }
                before = plain(before, piece)
                now.append(piece)
                assertEquals(before, now.toString())
            }
        }
    }
}
