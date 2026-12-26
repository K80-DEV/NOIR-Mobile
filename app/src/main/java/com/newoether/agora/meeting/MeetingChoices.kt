package com.newoether.agora.meeting

import com.newoether.agora.data.ModelUse
import com.newoether.agora.data.RecommendedGguf
import com.newoether.agora.data.SpeechEngineType
import com.newoether.agora.data.SpeechRecognitionConfig
import com.newoether.agora.data.fits
import com.newoether.agora.data.recommendedPixelTools
import com.newoether.agora.speech.LocalSpeechModel
import com.newoether.agora.speech.LocalSpeechModels
import com.newoether.agora.speech.SpeechCloudPreset
import com.newoether.agora.speech.SpeechCloudPresets
import com.newoether.agora.speech.toSpeechModel

/** A service with the model that suits meetings best. */
internal class ServiceChoice(val preset: SpeechCloudPreset, val models: List<String>) {
    val recommended: String get() = models.first()
    fun tellsVoicesApart(model: String) = cloudHearing(config(model, "")).hearing == Hearing.SPEAKERS
    fun config(model: String, key: String) = SpeechRecognitionConfig(
        name = "${preset.displayName} $model", type = SpeechEngineType.CLOUD, protocol = preset.protocol, presetId = preset.id,
        baseUrl = preset.baseUrl, model = model, apiKey = key,
    )
}

/** What is worth using for a whole meeting, which is a different question than for one spoken sentence. */
internal object MeetingChoices {
    /** The most suitable model first, and first the services that tell voices apart themselves. */
    private val services = linkedMapOf(
        "elevenlabs" to listOf("scribe_v3"),
        "deepgram" to listOf("nova-3"),
        "mistral" to listOf("voxtral-small-transcribe-3", "voxtral-mini-transcribe-3"),
        "gemini" to listOf("gemini-3.5-transcribe"),
        // OpenAI recommends this one for recordings. Its model that tells voices apart is switched off on February 26, 2027.
        "openai" to listOf("gpt-transcribe", "gpt-4o-transcribe-diarize"),
        // Says when each sentence was said, so ten minutes fit into one request.
        "groq" to listOf("whisper-large-v3", "whisper-large-v3-turbo"),
        "openrouter" to listOf("openai/whisper-large-v3", "openai/gpt-4o-transcribe-diarize"),
        "together" to listOf("openai/whisper-large-v3"),
        "chutes" to listOf("whisper-large-v3-turbo"),
        "qwen" to listOf("qwen3-asr-flash"),
        "deepseek" to listOf("deepseek-asr"),
        "siliconflow" to listOf("FunAudioLLM/SenseVoiceSmall"),
    )

    val cloud: List<ServiceChoice> = services.mapNotNull { (id, models) ->
        SpeechCloudPresets.all.find { it.id == id }?.let { ServiceChoice(it, (models + it.models).distinct()) }
    }

    /** One's own server, or any other with the same interface as OpenAI. */
    fun ownServer(url: String, model: String, key: String) = SpeechRecognitionConfig(
        name = url.substringAfter("://").substringBefore('/').take(60), type = SpeechEngineType.CLOUD, presetId = SpeechCloudPresets.CUSTOM_ID,
        baseUrl = url.trim(), model = model.trim().ifEmpty { "whisper-1" }, apiKey = key.trim(),
    )

    fun local(model: LocalSpeechModel) = SpeechRecognitionConfig(
        name = model.displayName, type = SpeechEngineType.LOCAL, presetId = model.id, model = model.displayName,
    )

    /** Those that Parakeet knows. */
    private val european = "bg hr cs da nl en et fi fr de el hu it lv lt mt pl pt ro sk sl es sv ru uk".split(' ').toSet()

    /**
     * Models for this phone, the best one for [language] first. [tensor] is the generation of the chip in a Pixel, for
     * which there is a file of its own. The file without a chip runs on the graphics processor of other phones too.
     */
    fun local(language: String, tensor: String?): List<LocalSpeechModel> {
        val parakeets = recommendedPixelTools.filter { it.use == ModelUse.LISTEN && it.fits(tensor) }.sortedBy { it.tensor == null }
        // Known from now on, also after a restart.
        LocalSpeechModels.know(parakeets)
        fun rank(model: LocalSpeechModel): Int = when {
            // Whoever brings a model wants to use it.
            model.own != null -> -1
            model.liteRt?.tensor != null -> if (language in european) 0 else 4
            model.id.startsWith("parakeet") -> if (language in european) 1 else 5
            model.id.startsWith("sense-voice") -> if (language in setOf("zh", "yue", "ja", "ko")) 0 else 6
            model.id.startsWith("qwen3") -> 3
            else -> if (language in european) 2 else 5
        }
        return (LocalSpeechModels.own + LocalSpeechModels.all + parakeets.map(RecommendedGguf::toSpeechModel)).sortedBy(::rank)
    }
}
