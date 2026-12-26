package com.newoether.agora.data

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put

/** An import that is under way. [remapModel] gives a model the name of its provider on this phone. */
internal class SettingsImport(val obj: JsonObject, val sm: SettingsManager, val replace: Boolean, val remapModel: (String) -> String)

internal fun JsonObject.string(key: String): String? =
    (get(key) as? JsonPrimitive)?.contentOrNull

internal fun JsonObject.nullableString(key: String): String? =
    if (get(key) == JsonNull) null else string(key)

internal fun JsonObject.boolean(key: String): Boolean? =
    (get(key) as? JsonPrimitive)?.booleanOrNull

internal fun JsonObject.int(key: String): Int? =
    (get(key) as? JsonPrimitive)?.intOrNull

internal fun JsonObject.float(key: String): Float? =
    (get(key) as? JsonPrimitive)?.floatOrNull

internal inline fun <reified T> JsonObject.decode(key: String): T? =
    get(key)?.let { element ->
        runCatching { settingsJson.decodeFromJsonElement<T>(element) }.getOrNull()
    }

internal inline fun <reified T> JsonObjectBuilder.putEncoded(key: String, value: T) {
    put(key, settingsJson.encodeToJsonElement(value))
}

internal fun JsonObjectBuilder.putNullableString(key: String, value: String?) {
    put(key, value?.let(::JsonPrimitive) ?: JsonNull)
}

internal fun JsonObjectBuilder.putNullableInt(key: String, value: Int?) {
    put(key, value?.let(::JsonPrimitive) ?: JsonNull)
}

internal fun JsonObjectBuilder.putNullableFloat(key: String, value: Float?) {
    put(key, value?.let(::JsonPrimitive) ?: JsonNull)
}
