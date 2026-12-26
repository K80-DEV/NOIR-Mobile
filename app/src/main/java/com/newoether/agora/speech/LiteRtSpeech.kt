package com.newoether.agora.speech

import android.content.Context
import com.google.mediapipe.tasks.audio.audiotranscriber.AudioTranscriber
import com.google.mediapipe.tasks.audio.texttospeech.SynthesisOptions
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeech
import com.google.mediapipe.tasks.audio.texttospeech.TextToSpeechOptions
import com.google.mediapipe.tasks.audio.texttospeech.TtsStream
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.newoether.agora.api.local.LiteRtProcessor
import com.newoether.agora.api.local.liteRtToolOrder
import com.newoether.agora.api.local.openOnFirst
import com.newoether.agora.api.local.tpuReady
import com.newoether.agora.data.ModelUse
import com.newoether.agora.data.RecommendedGguf
import java.io.File
import kotlinx.serialization.json.Json

/** Such models are found by the checksum of their file. An updated file is a new model. */
private const val LITERT_ID = "litert-"
private const val DESCRIPTION = "model.json"
private val JSON = Json { ignoreUnknownKeys = true }

internal fun RecommendedGguf.speechId() = LITERT_ID + sha256.take(24)

internal fun RecommendedGguf.toSpeechModel() = LocalSpeechModel(
    id = speechId(), displayName = title, kind = LocalSpeechModelKind.LITERT, repo = repo, revision = revision,
    files = listOf(LocalSpeechModelFile(file, size, sha256)), liteRt = this,
)

internal fun RecommendedGguf.toTtsModel() = LocalTtsModel(
    id = speechId(), displayName = title, kind = LocalTtsModelKind.LITERT, repo = repo, revision = revision,
    files = listOf(LocalTtsModelFile(file, size, sha256)), voices = KOKORO_VOICES, defaultVoiceId = KOKORO_VOICES.first().id,
    liteRt = this,
)

/** The list on Hugging Face changes, so a downloaded model says itself what it is. */
internal fun describeLiteRt(directory: File, model: RecommendedGguf) {
    File(directory, DESCRIPTION).writeText(JSON.encodeToString(model))
}

internal fun downloadedLiteRt(root: File, use: ModelUse): List<RecommendedGguf> =
    root.listFiles { file -> file.isDirectory && file.name.startsWith(LITERT_ID) }.orEmpty().mapNotNull { directory ->
        runCatching { JSON.decodeFromString<RecommendedGguf>(File(directory, DESCRIPTION).readText()) }.getOrNull()
            ?.takeIf { it.use == use && it.speechId() == directory.name && it.liteRt && '/' !in it.file }
    }

private val VOICE_LANGUAGES = mapOf(
    'a' to "US", 'b' to "UK", 'e' to "ES", 'f' to "FR", 'h' to "HI", 'i' to "IT", 'j' to "JA", 'p' to "BR", 'z' to "ZH",
)

/** All voices in every Kokoro file. The name tells the language and the kind of voice. */
internal val KOKORO_VOICES: List<LocalTtsVoice> = (
    "af_heart af_alloy af_aoede af_bella af_jessica af_kore af_nicole af_nova af_river af_sarah af_sky " +
        "am_adam am_echo am_eric am_fenrir am_liam am_michael am_onyx am_puck am_santa bf_alice bf_emma bf_isabella bf_lily " +
        "bm_daniel bm_fable bm_george bm_lewis ef_dora em_alex em_santa ff_siwis hf_alpha hf_beta hm_omega hm_psi if_sara " +
        "im_nicola jf_alpha jf_gongitsune jf_nezumi jf_tebukuro jm_kumo pf_dora pm_alex pm_santa zf_xiaobei zf_xiaoni " +
        "zf_xiaoxiao zf_xiaoyi zm_yunjian zm_yunxi zm_yunxia zm_yunyang"
    ).split(' ').map { id ->
        val name = id.substring(3).replaceFirstChar(Char::uppercase)
        LocalTtsVoice(id, "$name (${VOICE_LANGUAGES[id[0]]} ${if (id[1] == 'f') "Female" else "Male"})")
    }

private fun options(path: String, processor: LiteRtProcessor) = BaseOptions.builder().setModelAssetPath(path)
    .setDelegate(
        when (processor) { LiteRtProcessor.TPU -> Delegate.NPU; LiteRtProcessor.GPU -> Delegate.GPU; else -> Delegate.CPU },
    ).build()

internal fun openTranscriber(context: Context, path: String, order: List<LiteRtProcessor> = liteRtToolOrder(tpuReady(context))): AudioTranscriber =
    openOnFirst(order) { processor ->
        AudioTranscriber.createFromOptions(
            context,
            AudioTranscriber.AudioTranscriberOptions.builder().setBaseOptions(options(path, processor))
                .setSampleRateHz(SpeechAudioFormat.SAMPLE_RATE).setEnableInterimResults(false)
                .setCacheDir(context.cacheDir.absolutePath).build(),
        )
    }

internal fun AudioTranscriber.listen(samples: FloatArray): String = transcribe(samples, true).text.trim()

/** A voice in LiteRT format. */
internal interface PhoneVoice : AutoCloseable {
    /** [play] gets the audio in pieces and returns false to stop. */
    fun say(text: String, voice: String, play: (FloatArray, Int) -> Boolean)

    /** Ends [say] from another thread. */
    fun stop()
}

/** The speed belongs to an open voice and cannot be changed later. */
internal fun openPhoneVoice(context: Context, path: String, speed: Float, order: List<LiteRtProcessor>): PhoneVoice =
    openOnFirst(order) { processor ->
        MediaPipeVoice(TextToSpeech.create(TextToSpeechOptions(
            baseOptions = options(path, processor), speakingRate = speed, cacheDir = context.cacheDir.absolutePath,
        )))
    }

internal class MediaPipeVoice(private val engine: TextToSpeech) : PhoneVoice {
    private var current: TtsStream? = null

    override fun say(text: String, voice: String, play: (FloatArray, Int) -> Boolean) {
        // "true" says that the text is complete. Without it the stream waits for more text, and never ends.
        val stream = engine.openStream(text, SynthesisOptions(voiceId = voice), true)
        synchronized(this) { current = stream }
        try {
            while (true) {
                val chunk = stream.readNext() ?: break
                if (!play(chunk.samples, chunk.sampleRateHz)) break
            }
        } finally {
            synchronized(this) { current = null }
            // This also cancels what is left.
            stream.close()
        }
    }

    override fun stop() = synchronized(this) { current?.cancel() ?: Unit }

    override fun close() = engine.close()
}
