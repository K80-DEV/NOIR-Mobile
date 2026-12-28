package com.newoether.agora.api.util

import com.newoether.agora.api.EngineFields
import com.newoether.agora.api.OpenAiChatRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EngineFieldsTest {
    private val request = OpenAiChatRequest(model = "m", messages = emptyList(), chatTemplateKwargs = JsonObject(mapOf("enable_thinking" to JsonPrimitive(false))))

    private fun ProviderControlRecovery.sent() = Json.encodeToString(OpenAiChatRequest.serializer(), apply(request))

    @Test fun othersGetNothing() = assertEquals(Json.encodeToString(OpenAiChatRequest.serializer(), request), ProviderControlRecovery("m").sent())

    @Test fun theEngineGetsItsFields() {
        val sent = ProviderControlRecovery("m", EngineFields(keepThinking = true, cachePrompt = true, forget = true)).sent()
        listOf("\"strata_checkpoint\":false", "\"cache_prompt\":true", "\"preserve_thinking\":true", "\"enable_thinking\":false").forEach { assertTrue(it, it in sent) }
    }

    @Test fun aServerThatRefusesThemIsAskedOnceMoreWithout() {
        val recovery = ProviderControlRecovery("m", EngineFields(forget = true))
        assertFalse(recovery.recoveredByDropping(500, "strata_checkpoint", "Mine"))
        assertTrue(recovery.recoveredByDropping(400, "Unknown field: strata_checkpoint", "Mine"))
        assertEquals(ProviderControlRecovery("m").sent(), recovery.sent())
        assertFalse("only once", recovery.recoveredByDropping(400, "Unknown field: strata_checkpoint", "Mine"))
    }
}
