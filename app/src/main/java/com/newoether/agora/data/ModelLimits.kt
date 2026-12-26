package com.newoether.agora.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.newoether.agora.model.ContextBudget
import com.newoether.agora.model.ModelId
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/*
 * Values for one model or for all models of a provider. The key is the ID of the model, "Provider:model",
 * or "Provider:" for all of them, so it survives a new name of a custom provider.
 */

internal fun providerRule(provider: String): String = "$provider:"

/** The value for [modelId]: its own first, then that of its provider. */
internal fun <T> Map<String, T>.forModel(modelId: String): T? =
    this[modelId] ?: this[providerRule(ModelId.parse(modelId).providerName)]

internal fun <T> Map<String, T>.forModel(modelId: String, custom: List<CustomProviderConfig>): T? =
    if (isEmpty()) null else forModel(canonicalCustomModelId(modelId, custom))

/**
 * The context window of a chat. [own] is the value of the chat, [limit] what its model can read.
 * A smaller value of the chat counts, a larger one would only make the provider refuse the request.
 */
internal fun contextWindowFor(own: Int?, limit: Int?, general: Int?): Int {
    val window = ContextBudget.normalize(own ?: limit ?: general)
    return if (limit == null) window else minOf(window, ContextBudget.normalize(limit))
}

/** Reads "256K", "1M" or a plain number. Null if it is none of them, or outside of what the app supports. */
internal fun parseTokens(text: String): Int? {
    val match = TOKENS.matchEntire(text.trim()) ?: return null
    val number = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
    val unit = when (match.groupValues[2].lowercase()) { "k" -> 1_024; "m" -> 1_048_576; else -> 1 }
    return (number * unit).takeIf { it >= ContextBudget.MIN_TOKENS && it <= ContextBudget.MAX_TOKENS }?.toInt()
}

private val TOKENS = Regex("(\\d{1,8}(?:[.,]\\d{1,3})?)\\s*([kKmM]?)")

internal val CONTEXT_LIMITS = stringPreferencesKey("context_limits")
internal val SPENDING = stringPreferencesKey("spending")
internal val SPENDING_TOLD = stringPreferencesKey("spending_told")

private val limitsJson = Json { ignoreUnknownKeys = true }

private inline fun <reified T> decode(text: String?): T? = text?.let { runCatching { limitsJson.decodeFromString<T>(it) }.getOrNull() }

/** How much each model can read, where it differs from the general context window. */
class ContextLimitStore(private val store: DataStore<Preferences>) {
    val limits: Flow<Map<String, Int>> = store.data.map { decode<Map<String, Int>>(it[CONTEXT_LIMITS]).orEmpty() }

    suspend fun save(limits: Map<String, Int>) { store.edit { it[CONTEXT_LIMITS] = limitsJson.encodeToString(limits) } }
}

/** What a million tokens cost. Without [cached], input from the cache costs as much as other input. */
@Serializable
data class ModelPrice(val input: Double, val output: Double, val cached: Double? = null) {
    val isFree: Boolean get() = input <= 0 && output <= 0
}

/** [day] and [month] are limits, null for none. [stop] ends requests there; otherwise the app only says so. */
@Serializable
data class SpendingSettings(
    val on: Boolean = false,
    val stop: Boolean = true,
    val day: Double? = null,
    val month: Double? = null,
    val prices: Map<String, ModelPrice> = emptyMap(),
)

class SpendingStore(private val store: DataStore<Preferences>) {
    val settings: Flow<SpendingSettings> = store.data.map { decode<SpendingSettings>(it[SPENDING]) ?: SpendingSettings() }

    suspend fun save(settings: SpendingSettings) { store.edit { it[SPENDING] = limitsJson.encodeToString(settings) } }

    /** True the first time for [key], so that one message a day is enough. */
    suspend fun tellOnce(key: String): Boolean {
        var first = false
        store.edit { first = it[SPENDING_TOLD] != key; it[SPENDING_TOLD] = key }
        return first
    }
}

/** Renames the models in both lists, or drops those for which [change] returns null. Rules for a whole provider stay. */
internal fun MutablePreferences.changeModelLimits(change: (String) -> String?) {
    decode<Map<String, Int>>(this[CONTEXT_LIMITS])?.let { this[CONTEXT_LIMITS] = limitsJson.encodeToString(it.renamed(change)) }
    decode<SpendingSettings>(this[SPENDING])?.let {
        this[SPENDING] = limitsJson.encodeToString(it.copy(prices = it.prices.renamed(change)))
    }
}

private fun <T> Map<String, T>.renamed(change: (String) -> String?): Map<String, T> =
    entries.mapNotNull { (model, value) -> change(model)?.let { it to value } }.toMap()
