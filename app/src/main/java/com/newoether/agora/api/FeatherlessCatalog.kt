package com.newoether.agora.api

import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl

@Serializable
internal data class FeatherlessModel(
    val id: String,
    /** The architecture and size, such as qwen3-14b. */
    @SerialName("model_class") val family: String = "",
    @SerialName("context_length") val contextLength: Int = 0,
    /** Its maker wants you to accept terms on Hugging Face first. */
    @SerialName("is_gated") val gated: Boolean = false,
    val features: Features? = null,
) {
    @Serializable
    internal data class Features(
        @SerialName("image_input") val images: Boolean = false,
        @SerialName("tool_use") val tools: Boolean = false,
        @SerialName("audio_output") val speech: Boolean = false,
    )
}

/** [page] is the last one read, of [pages]. */
internal data class FeatherlessPage(val models: List<FeatherlessModel>, val total: Int, val page: Int, val pages: Int)

/** Featherless offers tens of thousands of models. They are searched there, a hundred at a time, and never all loaded. */
internal object FeatherlessCatalog {
    const val BASE_URL = "https://api.featherless.ai/v1"

    /** Searches for these find the best-known families. */
    val families = listOf("Llama", "Qwen", "Mistral", "Gemma", "DeepSeek", "GLM", "Kimi", "MiniMax", "Glimmer", "Coder")

    @Serializable
    private data class Reply(val data: List<FeatherlessModel>, val pagination: Pages? = null, val total: Int = 0) {
        @Serializable
        data class Pages(@SerialName("current_page") val page: Int = 1, @SerialName("total_pages") val pages: Int = 1)
    }

    private val json = Json { ignoreUnknownKeys = true }

    internal fun address(search: String, newest: Boolean, page: Int): String = "$BASE_URL/models".toHttpUrl().newBuilder()
        .addQueryParameter("page", page.toString())
        .apply {
            if (search.isNotBlank()) addQueryParameter("q", search.trim())
            // Without this, the most popular come first.
            if (newest) addQueryParameter("sort", "-created_at")
        }.build().toString()

    internal fun read(text: String): FeatherlessPage = json.decodeFromString<Reply>(text).let { reply ->
        // Models that only speak cannot hold a chat.
        FeatherlessPage(reply.data.filter { it.features?.speech != true }, reply.total,
            reply.pagination?.page ?: 1, reply.pagination?.pages ?: 1)
    }

    suspend fun page(search: String, newest: Boolean, page: Int): FeatherlessPage = runInterruptible(Dispatchers.IO) {
        val text = HttpClient.fetchModels(address(search, newest, page), callTimeoutMillis = 20_000)
            ?: throw IOException("Featherless did not send its models")
        try {
            read(text)
        } catch (failure: IllegalArgumentException) {
            throw IOException("Featherless sent an answer that NOIR cannot read", failure)
        }
    }
}
