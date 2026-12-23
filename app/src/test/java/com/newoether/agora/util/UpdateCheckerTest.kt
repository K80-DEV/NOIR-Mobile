package com.newoether.agora.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckerTest {
    @Test
    fun versionsAreComparedByNumber() {
        assertTrue(UpdateChecker.compareVersions("1.0.10", "1.0.9") > 0)
        assertTrue(UpdateChecker.compareVersions("2.4.1", "2.5") < 0)
        assertEquals(0, UpdateChecker.compareVersions("2.5", "2.5.0"))
    }

    @Test
    fun namedAndEarlyReleasesAreUnderstood() {
        assertEquals(0, UpdateChecker.compareVersions("noir-v0.2.0", "0.2.0"))
        assertEquals(0, UpdateChecker.compareVersions("nothing", ""))
        val inOrder = listOf("0.1.0-alpha", "0.1.0-alpha.2", "0.1.0-alpha.10", "0.1.0-beta", "0.1.0", "0.1.1-alpha", "1.0.0")
        for ((older, newer) in inOrder.zipWithNext()) {
            assertTrue(older, UpdateChecker.compareVersions(newer, older) > 0)
            assertTrue(older, UpdateChecker.compareVersions(older, newer) < 0)
        }
    }

    @Test
    fun theNewestFittingReleaseIsOffered() {
        fun release(tag: String, draft: Boolean = false) =
            """{"tag_name":"$tag","html_url":"https://example.com/$tag","body":null,"draft":$draft,"id":1}"""
        val list = listOf(release("noir-v0.1.1"), release("v0.2.0-alpha"), release("v9.0.0", draft = true), release("v0.1.0"))
            .joinToString(",", "[", "]")
        assertEquals("0.2.0-alpha", UpdateChecker.parse(list, "0.1.0-alpha")?.version)
        assertEquals("0.1.1", UpdateChecker.parse(list, "0.1.0")?.version)
        assertNull(UpdateChecker.parse(list, "0.2.0-alpha"))
        assertNull(UpdateChecker.parse("[]", "0.1.0"))
    }
}
