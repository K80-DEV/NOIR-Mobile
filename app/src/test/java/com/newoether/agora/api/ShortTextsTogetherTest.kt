package com.newoether.agora.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortTextsTogetherTest {
    @Test fun keepsTheOrderAndLeavesLongTextsAlone() {
        val texts = List(20) { "short $it" } + "x".repeat(4000) + "after" + "" + "y".repeat(700) + "z".repeat(200)
        val groups = texts.shortTogether()
        assertEquals(texts, groups.flatten())
        assertEquals(listOf(8, 8, 4, 1, 3, 1), groups.map { it.size })
        assertTrue(emptyList<String>().shortTogether().isEmpty())
    }
}
