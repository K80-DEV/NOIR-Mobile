package com.newoether.agora.speech

import android.content.Context
import androidx.core.content.edit
import com.newoether.agora.api.HttpClient
import com.newoether.agora.data.TextToSpeechConfig
import com.newoether.agora.data.TtsProtocols
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** Asks a service which voices it has. Most of them can say it, each in its own way. */
internal object TtsVoiceLists {
    private const val MOST_BYTES = 24L * 1024 * 1024
    private const val MOST_VOICES = 5_000
    private val json = Json { ignoreUnknownKeys = true }
    private val client by lazy { HttpClient.client.newBuilder().callTimeout(40, TimeUnit.SECONDS).build() }

    /** What to ask, best first. Empty if the service has no such question. */
    fun requests(config: TextToSpeechConfig): List<Request> {
        val base = config.baseUrl.trim().trimEnd('/')
        val model = config.model.trim()
        val key = config.apiKey.trim()
        fun ask(path: String, vararg query: Pair<String, String>): Request? {
            val url = "$base/$path".toHttpUrlOrNull()?.newBuilder() ?: return null
            query.forEach { (name, value) -> if (value.isNotEmpty()) url.addQueryParameter(name, value) }
            return Request.Builder().url(url.build()).apply {
                if (key.isEmpty()) return@apply
                if (config.protocol == TtsProtocols.ELEVENLABS) header("xi-api-key", key) else header("Authorization", "Bearer $key")
            }.build()
        }
        val host = base.toHttpUrlOrNull()?.host.orEmpty()
        return when (config.protocol) {
            TtsProtocols.ELEVENLABS -> listOfNotNull(ask("voices"))
            TtsProtocols.MISTRAL -> listOfNotNull(ask("audio/voices", "limit" to "500", "offset" to "0"))
            TtsProtocols.OPENAI -> when {
                host == "openrouter.ai" -> listOfNotNull(ask("models", "output_modalities" to "speech"))
                host.startsWith("api.together.") -> listOfNotNull(ask("voices", "model" to model))
                host == "api.openai.com" || host.startsWith("api.siliconflow.") -> emptyList()
                else -> listOfNotNull(ask("audio/voices", "model" to model), ask("voices", "model" to model))
            }
            else -> emptyList()
        }
    }

    suspend fun load(config: TextToSpeechConfig): List<TtsVoicePreset> = withContext(Dispatchers.IO) {
        var problem: TtsException? = null
        for (request in requests(config)) {
            val found = try {
                client.newCall(request).execute().use { response ->
                    val body = response.body?.source()?.let { source ->
                        source.request(MOST_BYTES)
                        if (source.buffer.size >= MOST_BYTES) throw TtsException("The list is too long")
                        source.readUtf8()
                    }.orEmpty()
                    if (!response.isSuccessful) throw TtsException("HTTP ${response.code}")
                    parse(body, config.model.trim())
                }
            } catch (e: TtsException) {
                problem = problem ?: e
                continue
            } catch (e: java.io.IOException) {
                throw TtsException(e.message?.take(160) ?: e.javaClass.simpleName)
            }
            if (found.isNotEmpty()) return@withContext found
        }
        throw problem ?: TtsException("No voices found")
    }

    /** The voices in an answer. If it lists several models, only those of [model]. */
    fun parse(body: String, model: String): List<TtsVoicePreset> {
        val root = runCatching { json.parseToJsonElement(body) }.getOrNull() ?: return emptyList()
        return voices(root, model).distinctBy { it.id }.take(MOST_VOICES)
    }

    private fun voices(from: JsonElement, model: String): List<TtsVoicePreset> = when (from) {
        is JsonObject -> LISTS.firstNotNullOfOrNull { name -> (from[name] as? JsonArray)?.let { voices(it, model) }?.takeIf { it.isNotEmpty() } }.orEmpty()
        is JsonArray -> {
            val models = from.filterIsInstance<JsonObject>().filter { entry -> LISTS.any { entry[it] is JsonArray } }
            if (models.isNotEmpty()) {
                val mine = models.filter { entry -> listOf("id", "model", "name").any { entry.text(it).equals(model, ignoreCase = true) } }
                mine.flatMap { voices(it, model) }
            } else {
                from.mapNotNull(::voice)
            }
        }
        else -> emptyList()
    }

    private fun voice(from: JsonElement): TtsVoicePreset? {
        if (from is JsonPrimitive) return from.contentOrNull?.takeIf { it.isNotBlank() }?.let { TtsVoicePreset(it) }
        val entry = from as? JsonObject ?: return null
        // A list of models without voices must not look like a list of voices.
        if (entry.text("object") == "model" || "architecture" in entry) return null
        val id = listOf("voice_id", "id", "uri", "voice", "name").firstNotNullOfOrNull { entry.text(it).ifBlank { null } } ?: return null
        val name = listOf("name", "display_name", "customName").firstNotNullOfOrNull { entry.text(it).ifBlank { null } } ?: id
        val labels = entry["labels"] as? JsonObject
        val more = listOf("language", "accent", "gender").mapNotNull { key ->
            entry.text(key).ifBlank { labels?.text(key).orEmpty() }.ifBlank { null }
        }.ifEmpty { listOfNotNull((entry["languages"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.joinToString(" ")?.ifBlank { null }) }
        return TtsVoicePreset(id, if (more.isEmpty()) name else "$name · ${more.joinToString(", ")}")
    }

    private fun JsonObject.text(key: String): String = (this[key] as? JsonPrimitive)?.contentOrNull.orEmpty()

    private val LISTS = listOf("supported_voices", "voices", "items", "data", "results", "result")
}

/** Voices that were loaded or typed in, for each service and model. They stay on this phone. */
internal class TtsVoiceMemory(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("tts_voices", Context.MODE_PRIVATE)

    private fun key(config: TextToSpeechConfig) = config.baseUrl.trim().trimEnd('/') + "|" + config.model.trim()

    fun loaded(config: TextToSpeechConfig): List<TtsVoicePreset> = read("loaded|" + key(config))
    fun own(config: TextToSpeechConfig): List<TtsVoicePreset> = read("own|" + key(config))

    fun keepLoaded(config: TextToSpeechConfig, voices: List<TtsVoicePreset>) = write("loaded|" + key(config), voices)

    fun add(config: TextToSpeechConfig, id: String) {
        if (id.isNotBlank()) write("own|" + key(config), (own(config) + TtsVoicePreset(id.trim())).distinctBy { it.id })
    }

    fun remove(config: TextToSpeechConfig, id: String) = write("own|" + key(config), own(config).filterNot { it.id == id })

    private fun read(key: String): List<TtsVoicePreset> = prefs.getString(key, null)?.lines().orEmpty().mapNotNull { line ->
        line.split('\t').takeIf { it.size == 2 }?.let { TtsVoicePreset(it[0], it[1]) }
    }

    private fun write(key: String, voices: List<TtsVoicePreset>) = prefs.edit {
        fun flat(text: String) = text.replace(Regex("[\\t\\r\\n]"), " ")
        if (voices.isEmpty()) remove(key) else putString(key, voices.joinToString("\n") { flat(it.id) + "\t" + flat(it.label) })
    }
}

/** Every word of [query] has to be in the voice. */
internal fun List<TtsVoicePreset>.matching(query: String): List<TtsVoicePreset> {
    val words = query.lowercase().split(' ').filter { it.isNotBlank() }
    return if (words.isEmpty()) this else filter { voice -> (voice.id + " " + voice.label).lowercase().let { text -> words.all { it in text } } }
}
