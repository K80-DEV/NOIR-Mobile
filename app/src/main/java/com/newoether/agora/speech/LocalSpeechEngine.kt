package com.newoether.agora.speech

import android.content.Context
import com.google.mediapipe.tasks.audio.audiotranscriber.AudioTranscriber
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineQwen3AsrModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineSenseVoiceModelConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.newoether.agora.api.local.LiteRtProcessor
import com.newoether.agora.data.SpeechRecognitionConfig
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Decoder inputs that change the native recognizer; a new key forces a reload. */
private data class LoadedKey(val modelId: String, val language: String, val hotwords: String, val processor: SpeechProcessor)

/**
 * Runs sherpa-onnx offline recognition, and models in LiteRT format. Keeps one recognizer resident between dictations and frees
 * it after [IDLE_RELEASE_MS] so a 1 GB model does not stay in memory. Silero VAD splits the clip
 * into speech segments of at most [MAX_SEGMENT_SECONDS] seconds, which bounds per-call decoder
 * length and drops silence that some models would otherwise hallucinate over. Adjacent segments
 * are then packed back into chunks up to the same limit, because models with punctuation (Qwen3-ASR)
 * end every decode call with a full stop and would otherwise break one sentence at each short pause.
 */
internal class LocalSpeechEngine(
    context: Context,
    private val store: LocalSpeechModelStore,
    private val scope: CoroutineScope,
) {
    private val appContext = context.applicationContext
    private val mutex = Mutex()

    init { SpeechHardware.initialize(appContext) }

    private var recognizer: OfflineRecognizer? = null
    private var transcriber: AudioTranscriber? = null
    private var loadedKey: LoadedKey? = null
    private var releaseJob: Job? = null

    /** Fails fast before recording when the selected model is unknown or not fully downloaded. */
    fun requireReady(config: SpeechRecognitionConfig): LocalSpeechModel {
        val model = LocalSpeechModels.byId(config.presetId)
            ?: throw SpeechRecognitionException("Unknown local model")
        if (!store.isInstalled(model)) throw SpeechRecognitionException("${model.displayName} is not downloaded")
        return model
    }

    suspend fun transcribe(config: SpeechRecognitionConfig, samples: FloatArray): String =
        withContext(Dispatchers.Default) {
            val model = requireReady(config)
            mutex.withLock {
                releaseJob?.cancel()
                try {
                    val processor = SpeechHardware.processor(model.id, SpeechHardware.candidates(appContext, model))
                    SpeechHardware.guard(model.id, processor) { listen(model, config, samples, processor) }
                } finally {
                    scheduleRelease()
                }
            }
        }

    private fun listen(model: LocalSpeechModel, config: SpeechRecognitionConfig, samples: FloatArray, processor: SpeechProcessor): String {
        if (model.kind == LocalSpeechModelKind.LITERT) {
            val active = obtainTranscriber(model, processor)
            // Works on five seconds at a time and may repeat a word where those meet, so keep each part short.
            return joinSegments(speechSegments(samples).map(active::listen))
        }
        val active = obtain(model, config, processor)
        val chunks = packSegments(speechSegments(samples), MAX_SEGMENT_SAMPLES, SEGMENT_GAP_SAMPLES)
        return joinSegments(chunks.map { chunk -> decode(active, chunk) })
    }

    fun candidates(model: LocalSpeechModel): List<SpeechProcessor> = SpeechHardware.candidates(appContext, model)

    fun shouldMeasure(model: LocalSpeechModel): Boolean = SpeechHardware.shouldMeasure(model.id, candidates(model))

    /** Hears the same [samples] on everything this phone has for the model, and remembers what was best. */
    suspend fun measure(config: SpeechRecognitionConfig, samples: FloatArray): List<SpeechSpeed> = withContext(Dispatchers.Default) {
        val model = requireReady(config)
        mutex.withLock {
            releaseJob?.cancel()
            try {
                var truth = ""
                val results = SpeechHardware.candidates(appContext, model).map { processor ->
                    currentCoroutineContext().ensureActive()
                    try {
                        SpeechHardware.guard(model.id, processor) {
                            // The first run loads the model and prepares the driver, which happens only once.
                            listen(model, config, samples, processor)
                            val start = System.nanoTime()
                            val text = listen(model, config, samples, processor)
                            val ms = (System.nanoTime() - start) / 1_000_000
                            if (processor == SpeechProcessor.CPU) truth = text
                            SpeechSpeed(processor, ms, sameSpeech(truth, text))
                        }
                    } catch (e: SpeechRecognitionException) {
                        DebugLog.w("LocalSpeechEngine", "${model.displayName} does not run on $processor", e)
                        SpeechSpeed(processor, null, false)
                    } catch (e: RuntimeException) {
                        if (e is CancellationException) throw e
                        DebugLog.w("LocalSpeechEngine", "${model.displayName} does not run on $processor", e)
                        SpeechSpeed(processor, null, false)
                    }
                }
                SpeechHardware.report(model.id, results)
                results
            } finally {
                unload()
            }
        }
    }

    private fun obtain(model: LocalSpeechModel, config: SpeechRecognitionConfig, processor: SpeechProcessor): OfflineRecognizer {
        val language = SpeechLanguages.primary(config.language).takeIf { it in model.languages }.orEmpty()
        val hotwords = if (model.supportsVocabulary) speechVocabularyTerms(config.vocabulary).joinToString(",") else ""
        val key = LoadedKey(model.id, language, hotwords, processor)
        recognizer?.let { if (loadedKey == key) return it }
        unload()
        val dir = store.directory(model)
        val created = try {
            OfflineRecognizer(config = recognizerConfig(model, dir, language, hotwords, processor))
        } catch (e: IllegalArgumentException) {
            throw SpeechRecognitionException("Cannot load ${model.displayName}")
        }
        recognizer = created
        loadedKey = key
        return created
    }

    private fun obtainTranscriber(model: LocalSpeechModel, processor: SpeechProcessor): AudioTranscriber {
        val key = LoadedKey(model.id, "", "", processor)
        transcriber?.let { if (loadedKey == key) return it }
        unload()
        val file = File(store.directory(model), model.own?.parts?.get("model") ?: model.files.single().path)
        val created = try {
            openTranscriber(appContext, file.path, listOfNotNull(processor.liteRt, LiteRtProcessor.CPU).distinct())
        } catch (e: IllegalStateException) {
            throw SpeechRecognitionException("Cannot load ${model.displayName}")
        }
        transcriber = created
        loadedKey = key
        return created
    }

    private fun decode(active: OfflineRecognizer, samples: FloatArray): String {
        val stream = active.createStream()
        return try {
            stream.acceptWaveform(samples, SpeechAudioFormat.SAMPLE_RATE)
            active.decode(stream)
            active.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    private fun speechSegments(samples: FloatArray): List<FloatArray> {
        val vad = Vad(
            assetManager = appContext.assets,
            config = VadModelConfig(
                sileroVadModelConfig = SileroVadModelConfig(
                    model = VAD_ASSET,
                    threshold = 0.5f,
                    minSilenceDuration = 0.4f,
                    minSpeechDuration = 0.25f,
                    windowSize = VAD_WINDOW,
                    maxSpeechDuration = MAX_SEGMENT_SECONDS,
                ),
                sampleRate = SpeechAudioFormat.SAMPLE_RATE,
                numThreads = 1,
            ),
        )
        val segments = mutableListOf<FloatArray>()
        try {
            var offset = 0
            while (offset + VAD_WINDOW <= samples.size) {
                vad.acceptWaveform(samples.copyOfRange(offset, offset + VAD_WINDOW))
                offset += VAD_WINDOW
                while (!vad.empty()) {
                    segments += vad.front().samples
                    vad.pop()
                }
            }
            vad.flush()
            while (!vad.empty()) {
                segments += vad.front().samples
                vad.pop()
            }
        } finally {
            vad.release()
        }
        return segments
    }

    private fun scheduleRelease() {
        releaseJob = scope.launch {
            delay(IDLE_RELEASE_MS)
            mutex.withLock { unload() }
        }
    }

    private fun unload() {
        recognizer?.release()
        recognizer = null
        transcriber?.close()
        transcriber = null
        loadedKey = null
    }

    private companion object {
        const val VAD_ASSET = "speech/silero_vad.onnx"
        const val VAD_WINDOW = 512
        const val MAX_SEGMENT_SECONDS = 20f
        const val MAX_SEGMENT_SAMPLES = 20 * SpeechAudioFormat.SAMPLE_RATE

        /** Silence kept between packed segments so the decoder still hears the pause. */
        const val SEGMENT_GAP_SAMPLES = SpeechAudioFormat.SAMPLE_RATE * 3 / 10
        const val IDLE_RELEASE_MS = 90_000L
    }
}

private fun recognizerConfig(
    model: LocalSpeechModel,
    dir: File,
    language: String,
    hotwords: String,
    processor: SpeechProcessor,
): OfflineRecognizerConfig {
    fun path(name: String) = File(dir, name).path
    val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
    val modelConfig = when (model.kind) {
        LocalSpeechModelKind.SENSE_VOICE -> OfflineModelConfig(
            senseVoice = OfflineSenseVoiceModelConfig(
                model = path("model.int8.onnx"),
                language = language,
                useInverseTextNormalization = true,
            ),
            tokens = path("tokens.txt"),
        )
        LocalSpeechModelKind.QWEN3_ASR -> OfflineModelConfig(
            qwen3Asr = OfflineQwen3AsrModelConfig(
                convFrontend = path("conv_frontend.onnx"),
                encoder = path("encoder.int8.onnx"),
                decoder = path("decoder.int8.onnx"),
                tokenizer = path("tokenizer"),
                maxTotalLen = 1024,
                maxNewTokens = 384,
                hotwords = hotwords,
            ),
        )
        LocalSpeechModelKind.NEMO_TRANSDUCER -> OfflineModelConfig(
            transducer = OfflineTransducerModelConfig(
                encoder = path("encoder.int8.onnx"),
                decoder = path("decoder.int8.onnx"),
                joiner = path("joiner.int8.onnx"),
            ),
            tokens = path("tokens.txt"),
            modelType = "nemo_transducer",
        )
        LocalSpeechModelKind.OWN -> ownEarConfig(model.own!!, dir, language, hotwords)
        LocalSpeechModelKind.LITERT, LocalSpeechModelKind.HELPER -> error("Not a sherpa-onnx recognizer")
    }.apply {
        numThreads = threads
        provider = processor.provider ?: "cpu"
    }
    return OfflineRecognizerConfig(modelConfig = modelConfig)
}

/**
 * Concatenates consecutive VAD segments, separated by [gapSamples] of silence, into chunks of at
 * most [maxSamples]. A segment that alone exceeds the limit stays its own chunk.
 */
internal fun packSegments(segments: List<FloatArray>, maxSamples: Int, gapSamples: Int): List<FloatArray> {
    val chunks = mutableListOf<FloatArray>()
    val group = mutableListOf<FloatArray>()
    var groupSize = 0
    fun flush() {
        if (group.isEmpty()) return
        val out = FloatArray(groupSize)
        var pos = 0
        group.forEachIndexed { index, segment ->
            if (index > 0) pos += gapSamples
            segment.copyInto(out, pos)
            pos += segment.size
        }
        chunks += out
        group.clear()
        groupSize = 0
    }
    for (segment in segments) {
        if (segment.isEmpty()) continue
        val added = if (group.isEmpty()) segment.size else gapSamples + segment.size
        if (group.isNotEmpty() && groupSize + added > maxSamples) flush()
        groupSize += if (group.isEmpty()) segment.size else added
        group += segment
    }
    flush()
    return chunks
}

/** Joins segment transcripts, adding a space only between two Latin-script words. */
internal fun joinSegments(parts: List<String>): String {
    val out = StringBuilder()
    for (part in parts) {
        if (part.isEmpty()) continue
        val prev = out.lastOrNull()
        if (prev != null && prev.isLatinWordChar() && part.first().isLatinWordChar()) out.append(' ')
        else if (prev != null && prev in ".,!?;:" && part.first().isLatinWordChar()) out.append(' ')
        out.append(part)
    }
    return out.toString()
}

private fun Char.isLatinWordChar(): Boolean = this.code < 0x2E80 && isLetterOrDigit()

/** Little-endian 16-bit PCM to floats in [-1, 1), the input sherpa-onnx expects. */
internal fun pcm16ToFloat(pcm: ByteArray): FloatArray {
    val out = FloatArray(pcm.size / 2)
    for (i in out.indices) {
        val lo = pcm[2 * i].toInt() and 0xFF
        val hi = pcm[2 * i + 1].toInt()
        out[i] = ((hi shl 8) or lo).toShort() / 32768f
    }
    return out
}
