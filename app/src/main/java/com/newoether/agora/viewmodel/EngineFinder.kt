package com.newoether.agora.viewmodel

import com.newoether.agora.api.HttpClient
import com.newoether.agora.data.ServerEngine
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Asks a server which engine it runs. Null if it does not say so, or is another one. */
internal fun findEngine(address: String, key: String): ServerEngine? {
    val root = address.trim().trimEnd('/').removeSuffix("/v1")
    val headers = if (key.isBlank()) emptyMap() else mapOf("Authorization" to "Bearer $key")
    return listOf("/props", "/v1/models").firstNotNullOfOrNull { path ->
        runCatching { HttpClient.fetchModels(root + path, headers, callTimeoutMillis = 10_000) }.getOrNull()?.let(::engineOf)
    }
}

internal fun engineOf(answer: String): ServerEngine? {
    val told = runCatching { Json.parseToJsonElement(answer) as? JsonObject }.getOrNull() ?: return null
    fun JsonObject.text(name: String) = (get(name) as? JsonPrimitive)?.contentOrNull.orEmpty()
    val owners = (told["data"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonObject)?.text("owned_by") }
    val build = told.text("build_info")
    return when {
        build.startsWith("Strata") || "strata" in owners -> ServerEngine.STRATA
        "llamacpp" in owners || build.isNotEmpty() && "default_generation_settings" in told -> ServerEngine.LLAMA
        else -> null
    }
}
