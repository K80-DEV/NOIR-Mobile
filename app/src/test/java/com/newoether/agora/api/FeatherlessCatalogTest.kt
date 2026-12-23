package com.newoether.agora.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FeatherlessCatalogTest {
    @Test fun asksForOnePageOfASearch() {
        assertEquals("https://api.featherless.ai/v1/models?page=1", FeatherlessCatalog.address(" ", newest = false, page = 1))
        assertEquals("https://api.featherless.ai/v1/models?page=3&q=qwen%20coder&sort=-created_at",
            FeatherlessCatalog.address(" qwen coder", newest = true, page = 3))
    }

    @Test fun readsWhatAModelCanDoAndLeavesOutVoices() {
        val page = FeatherlessCatalog.read("""{"data":[
            {"id":"a/chat","is_gated":true,"model_class":"qwen3-14b","context_length":32768,"pricing":{"input":1},"features":{"image_input":true}},
            {"id":"b/plain"},{"id":"c/voice","features":{"audio_output":true}}],
            "pagination":{"current_page":2,"per_page":100,"total_items":203,"total_pages":3},"total":203}""")
        assertEquals(listOf("a/chat", "b/plain"), page.models.map { it.id })
        assertEquals(listOf(2, 3, 203), listOf(page.page, page.pages, page.total))
        assertTrue(page.models[0].gated && page.models[0].features!!.images)
        assertFalse(page.models[0].features!!.tools)
    }
}
