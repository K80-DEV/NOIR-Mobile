package com.newoether.agora.util

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class FileHintsTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val code = "fun one() {\n\tval a = 1\n\treturn a\n}\n\nfun two() = 2\n"

    private fun edit(old: String) = editShellFileContent(code, old, "x", false).second.error.orEmpty()

    @Test
    fun `an edit that nearly fits shows what stands there`() {
        val spaces = edit("fun one() {\n    val a = 1\n    return a")
        assertTrue(spaces, "Lines 1-3 differ only in spaces or tabs" in spaces && spaces.endsWith("\tval a = 1\n\treturn a"))
        val near = edit("fun two() = 3")
        assertTrue(near, near.startsWith("old_string not found in file") && "line 6:" in near && "fun two() = 2" in near)
        assertTrue("read the file again" in edit("something else entirely"))
        assertEquals("", editMissedHint("a\n".repeat(6_000), "b"))
    }

    @Test
    fun `a missing file names those that are nearly called the same`() {
        folder.newFile("settings.json")
        folder.newFile("holiday.png")
        assertEquals(". In that folder there is: settings.json", fileMissingHint(File(folder.root, "setting.json")))
        assertEquals("", fileMissingHint(File(folder.root, "qqq")))
        assertEquals(". Its folder does not exist either", fileMissingHint(File(folder.root, "nowhere/a.txt")))
    }
}
