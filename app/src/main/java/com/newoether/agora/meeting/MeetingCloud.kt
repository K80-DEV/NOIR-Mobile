package com.newoether.agora.meeting

import com.newoether.agora.data.SpeechProtocols
import com.newoether.agora.data.SpeechRecognitionConfig
import com.newoether.agora.speech.CloudSpeechProtocol
import com.newoether.agora.speech.SpeechLanguages
import com.newoether.agora.speech.SpeechRecognitionException
import com.newoether.agora.speech.speechVocabularyTerms
import java.io.File
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody

/** What a service can say about a recording besides its text. */
internal enum class Hearing { TEXT, TIMES, SPEAKERS }

/** How much of a meeting fits into one request, and what comes back. */
internal data class CloudHearing(val hearing: Hearing, val longestMs: Long)

private const val MINUTE = 60_000L

internal fun cloudHearing(config: SpeechRecognitionConfig): CloudHearing {
    val model = config.model.lowercase()
    return when (config.protocol) {
        // An hour is about 14 MB.
        SpeechProtocols.DEEPGRAM, SpeechProtocols.ELEVENLABS -> CloudHearing(Hearing.SPEAKERS, 120 * MINUTE)
        // Google tells voices apart in recordings of up to 15 minutes.
        SpeechProtocols.GEMINI -> if ("transcribe" in model) CloudHearing(Hearing.SPEAKERS, 14 * MINUTE) else CloudHearing(Hearing.TEXT, MINUTE)
        SpeechProtocols.CHUTES -> CloudHearing(Hearing.TIMES, 10 * MINUTE)
        SpeechProtocols.OPENAI -> when {
            "voxtral" in model -> CloudHearing(Hearing.SPEAKERS, 60 * MINUTE)
            "diarize" in model -> CloudHearing(Hearing.SPEAKERS, 20 * MINUTE)
            "whisper" in model -> CloudHearing(Hearing.TIMES, 10 * MINUTE)
            else -> CloudHearing(Hearing.TEXT, MINUTE)
        }
        else -> CloudHearing(Hearing.TEXT, MINUTE)
    }
}

/** Requests and answers with times and speakers. The ones for plain text are in [CloudSpeechProtocol]. */
internal object MeetingCloud {
    private val json = Json { ignoreUnknownKeys = true }
    private val m4a = "audio/m4a".toMediaType()

    fun request(config: SpeechRecognitionConfig, sound: File, expected: Int?, base64: (ByteArray) -> String): Request {
        val base = config.baseUrl.trim().trimEnd('/')
        if (base.isEmpty()) throw SpeechRecognitionException("Base URL is empty")
        val language = SpeechLanguages.primary(config.language)
        val terms = speechVocabularyTerms(config.vocabulary)
        val key = config.apiKey.trim()
        fun form() = MultipartBody.Builder().setType(MultipartBody.FORM).addFormDataPart("file", "meeting.m4a", sound.asRequestBody(m4a))
        return when (config.protocol) {
            SpeechProtocols.DEEPGRAM -> {
                val url = "$base/listen".toHttpUrlOrNull()?.newBuilder() ?: throw SpeechRecognitionException("Invalid base URL")
                url.addQueryParameter("model", config.model).addQueryParameter("smart_format", "true").addQueryParameter("punctuate", "true")
                url.addQueryParameter("diarize_model", "latest").addQueryParameter("utterances", "true")
                url.addQueryParameter("language", config.language.trim().ifEmpty { "multi" })
                terms.forEach { url.addQueryParameter("keyterm", it) }
                Request.Builder().url(url.build()).post(sound.asRequestBody(m4a)).header("Authorization", "Token $key").build()
            }
            SpeechProtocols.ELEVENLABS -> {
                val body = form().addFormDataPart("model_id", config.model).addFormDataPart("tag_audio_events", "false")
                    .addFormDataPart("diarize", "true").addFormDataPart("timestamps_granularity", "word")
                expected?.let { body.addFormDataPart("num_speakers", it.coerceIn(1, 32).toString()) }
                if (language.isNotEmpty()) body.addFormDataPart("language_code", language)
                terms.forEach { body.addFormDataPart("keyterms", it) }
                Request.Builder().url("$base/speech-to-text").post(body.build()).header("xi-api-key", key).build()
            }
            SpeechProtocols.CHUTES -> CloudSpeechProtocol.chutesRequest(base, key, language, base64(sound.readBytes()), times = true)
            SpeechProtocols.GEMINI -> gemini(config, base, key, terms, base64(sound.readBytes()))
            else -> {
                val body = form().addFormDataPart("model", config.model)
                when {
                    "voxtral" in config.model.lowercase() -> {
                        body.addFormDataPart("diarize", "true").addFormDataPart("timestamp_granularities", "segment")
                        terms.forEach { body.addFormDataPart("context_bias", it) }
                    }
                    "diarize" in config.model.lowercase() -> {
                        body.addFormDataPart("response_format", "diarized_json").addFormDataPart("chunking_strategy", "auto")
                        if (language.isNotEmpty()) body.addFormDataPart("language", language)
                    }
                    else -> {
                        body.addFormDataPart("response_format", "verbose_json").addFormDataPart("timestamp_granularities[]", "segment")
                        if (language.isNotEmpty()) body.addFormDataPart("language", language)
                        if (terms.isNotEmpty()) body.addFormDataPart("prompt", terms.joinToString(", "))
                    }
                }
                Request.Builder().url("$base/audio/transcriptions").post(body.build())
                    .apply { if (key.isNotEmpty()) header("Authorization", "Bearer $key") }.build()
            }
        }
    }

    private fun gemini(config: SpeechRecognitionConfig, base: String, key: String, terms: List<String>, sound: String): Request {
        val language = config.language.trim()
        val body = buildJsonObject {
            put("model", if (config.model.startsWith("models/")) config.model else "models/${config.model}")
            putJsonArray("input") { add(buildJsonObject { put("type", "audio"); put("data", sound); put("mime_type", "audio/m4a") }) }
            putJsonObject("generation_config") {
                putJsonObject("transcription_config") {
                    putJsonArray("language_codes") { if (language.isNotEmpty()) add(language) }
                    if (terms.isNotEmpty()) putJsonArray("custom_vocabulary") { terms.forEach { add(it) } }
                    putJsonObject("mode") {
                        put("type", "verbatim")
                        put("diarization_mode", "speaker")
                        put("timestamp_granularities", buildJsonArray { add("word") })
                    }
                }
            }
        }
        return Request.Builder().url("$base/interactions").post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("x-goog-api-key", key).build()
    }

    /** Null if the answer has no times, which older or simpler servers ignore. */
    fun parse(protocol: String, body: String): List<Heard>? {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: throw SpeechRecognitionException("Unreadable response")
        return when (protocol) {
            SpeechProtocols.DEEPGRAM -> root.obj("results")?.list("utterances")?.mapNotNull { it.heard("start", "end", "transcript", "speaker") }
            SpeechProtocols.ELEVENLABS -> root.list("words")?.filter { it.text("type") != "audio_event" }?.let { words ->
                sentences(words.mapNotNull { it.word("start", "end", "speaker_id") }, spaced = true)
            }
            SpeechProtocols.GEMINI -> root.list("steps")?.flatMap { it.list("content").orEmpty() }?.flatMap { it.list("annotations").orEmpty() }
                ?.filter { it.text("type") == "word_info" }?.takeIf { it.isNotEmpty() }
                ?.let { words -> sentences(words.mapNotNull { it.word("start_offset", "end_offset", "speaker") }, spaced = false) }
            SpeechProtocols.CHUTES -> root.list("chunks")?.mapNotNull { chunk ->
                val (from, to) = (chunk["timestamp"] as? JsonArray)?.map { (it as? JsonPrimitive)?.doubleOrNull }?.takeIf { it.size == 2 } ?: return@mapNotNull null
                buildJsonObject { put("start", from ?: return@mapNotNull null); put("end", to ?: from); put("text", chunk.text("text")) }.heard("start", "end", "text", "speaker")
            }
            else -> root.list("segments")?.mapNotNull { it.heard("start", "end", "text", if ("speaker_id" in it) "speaker_id" else "speaker") }
        }
    }

    private fun JsonObject.heard(start: String, end: String, text: String, speaker: String): Heard? {
        val from = time(start) ?: return null
        val said = text(text)?.trim().orEmpty()
        return if (said.isEmpty()) null else Heard(from, maxOf(from, time(end) ?: from), said, text(speaker))
    }

    private fun JsonObject.word(start: String, end: String, speaker: String): Heard? {
        val from = time(start) ?: return null
        return Heard(from, maxOf(from, time(end) ?: from), text("text") ?: return null, text(speaker))
    }

    /** Words become a sentence until somebody else speaks, a sentence ends, or there is a pause. */
    private fun sentences(words: List<Heard>, spaced: Boolean): List<Heard> {
        val out = mutableListOf<Heard>()
        for (word in words) {
            val last = out.lastOrNull()
            val ended = last != null && last.text.trimEnd().lastOrNull()?.let { it in SENTENCE_END } == true && (word.text.isBlank() || word.start > last.end || !spaced)
            if (last == null || (word.text.isNotBlank() && (word.speaker != last.speaker || word.start - last.end > 1_000 || ended))) {
                if (word.text.isNotBlank()) out += word.copy(text = word.text.trimStart())
            } else {
                val gap = if (spaced || word.text.startsWith(' ') || !needsSpace(last.text, word.text)) "" else " "
                out[out.lastIndex] = last.copy(end = if (word.text.isBlank()) last.end else maxOf(last.end, word.end), text = last.text + gap + word.text)
            }
        }
        return out.map { it.copy(text = it.text.trim()) }.filter { it.text.isNotEmpty() }
    }

    /** Chinese and Japanese are written without spaces, and so are signs such as commas. */
    private fun needsSpace(before: String, next: String) = before.lastOrNull()?.let { it.code < 0x2E80 } == true && next.first().let { it.code < 0x2E80 && it !in ".,!?;:)" }

    private fun JsonObject.obj(key: String) = this[key] as? JsonObject
    private fun JsonObject.list(key: String) = (this[key] as? JsonArray)?.mapNotNull { it as? JsonObject }
    private fun JsonObject.text(key: String) = (this[key] as? JsonPrimitive)?.contentOrNull

    /** Seconds, as a number or like "1.5s". */
    private fun JsonObject.time(key: String): Long? = (this[key] as? JsonPrimitive)
        ?.let { it.doubleOrNull ?: it.contentOrNull?.removeSuffix("s")?.toDoubleOrNull() }?.takeIf { it.isFinite() && it >= 0 }?.let { (it * 1000).toLong() }

    private const val SENTENCE_END = ".?!。？！"
}
