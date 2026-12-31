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
        assertTrue(UpdateChecker.compareVersions("0.8.6.1", "0.8.6") > 0)
        assertTrue(UpdateChecker.compareVersions("0.8.7", "0.8.6.1") > 0)
        assertTrue(UpdateChecker.compareVersions("0.9.4.8.1", "0.9.4.8") > 0)
        assertTrue(UpdateChecker.compareVersions("0.9.5", "0.9.4.8.1") > 0)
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

    @Test
    fun aReleaseTellsItsFileItsDateAndWhetherItIsASecurityUpdate() {
        val sum = "A".repeat(64)
        fun asset(name: String, state: String = "uploaded", url: String = "https://github.com/x/$name", digest: String = "\"sha256:$sum\"") =
            """{"name":"$name","state":"$state","size":7,"digest":$digest,"browser_download_url":"$url"}"""
        fun release(tag: String, more: String, assets: String = "") =
            """{"tag_name":"v$tag","html_url":"https://example.com","published_at":"2026-12-24T10:00:00Z",$more,"assets":[$assets]}"""
        val found = UpdateChecker.parseAll(
            listOf(
                release("0.8.1", """"name":"NOIR 0.8.1 [Security]"""", asset("noir-debug.apk") + "," + asset("notes.txt") + "," + asset("noir.apk")),
                release("0.8.3", """"body":"Fixes"""", asset("noir.apk", state = "open") + "," + asset("noir.apk", url = "https://evil.example/noir.apk")),
                release("0.8.2", """"body":"[security] Fix"""", asset("noir.apk", digest = "null")),
                release("0.7", """"body":"old""""),
            ).joinToString(",", "[", "]"),
            "0.8",
        )
        assertEquals(listOf("0.8.3", "0.8.2", "0.8.1"), found.map { it.version })
        assertEquals(listOf(false, true, true), found.map { it.security })
        assertNull(found[0].apk)
        assertEquals(UpdateApk("https://github.com/x/noir.apk", 7, null), found[1].apk)
        assertEquals(UpdateApk("https://github.com/x/noir.apk", 7, sum.lowercase()), found[2].apk)
        assertEquals(1_798_106_400_000L, found[2].publishedAt)
    }
}
