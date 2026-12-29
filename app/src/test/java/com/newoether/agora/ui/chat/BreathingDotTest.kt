package com.newoether.agora.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BreathingDotTest {
    @Test
    fun theDotGrowsAndShrinksWithoutAJump() {
        assertEquals(0.55f, breathingScaleAt(0), 0.001f)
        assertEquals(1.30f, breathingScaleAt(1_000), 0.001f)
        assertEquals(breathingScaleAt(0), breathingScaleAt(2_000), 0.001f)
        assertEquals(breathingScaleAt(700), breathingScaleAt(1_300), 0.001f)
        val steps = (0L..4_000L step 33).map(::breathingScaleAt)
        assertTrue(steps.zipWithNext().all { (a, b) -> kotlin.math.abs(a - b) < 0.08f })
    }
}
