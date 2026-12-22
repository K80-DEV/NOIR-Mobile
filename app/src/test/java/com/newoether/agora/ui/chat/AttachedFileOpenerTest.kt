package com.newoether.agora.ui.chat

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AttachedFileOpenerTest {
    @Test fun onlyReadableTypesOpenAsText() {
        for (type in listOf(null, "", "text/plain; charset=utf-8", "application/json", "image/svg+xml")) {
            assertTrue("$type", isTextMimeType(type))
        }
        for (type in listOf("application/pdf", "application/zip", "video/mp4",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document")) {
            assertFalse(type, isTextMimeType(type))
        }
    }
}
