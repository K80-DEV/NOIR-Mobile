package com.newoether.agora.util

import org.junit.Assert.assertEquals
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
    fun namedReleasesAreUnderstood() {
        assertEquals(0, UpdateChecker.compareVersions("NOIR-2.5.0", "2.5.0-alpha"))
        assertTrue(UpdateChecker.compareVersions("NOIR-2.5.1-alpha", "2.5.0") > 0)
        assertEquals(0, UpdateChecker.compareVersions("nothing", ""))
    }
}
