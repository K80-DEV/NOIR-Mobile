package com.newoether.agora.meeting

import android.content.Context
import com.k2fsa.sherpa.onnx.FastClusteringConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarization
import com.k2fsa.sherpa.onnx.OfflineSpeakerDiarizationConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeakerSegmentationPyannoteModelConfig
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import com.newoether.agora.speech.LocalSpeechModelStore
import com.newoether.agora.speech.LocalSpeechModels
import com.newoether.agora.speech.SpeechAudioFormat
import com.newoether.agora.speech.SpeechHardware
import com.newoether.agora.speech.SpeechProcessor
import com.newoether.agora.speech.SpeechRecognitionException
import com.newoether.agora.speech.SpeechSpeed
import java.io.Closeable
import java.io.File

/** Finds out who speaks when. Everything happens on this phone. */
internal interface VoiceTools : Closeable {
    /** Each voice in one part of a recording, with times from the start of that part. */
    fun separate(samples: FloatArray): List<List<Span>>

    /** How a voice sounds. */
    fun print(samples: FloatArray): FloatArray?
}

internal class VoiceSeparator(context: Context, store: LocalSpeechModelStore) : VoiceTools {
    private val folder = store.directory(LocalSpeechModels.voices)
    private val voiceModel = File(folder, "voice.onnx").path
    private val threads = Runtime.getRuntime().availableProcessors().coerceIn(1, 4)
    private val candidates = SpeechHardware.candidates(LocalSpeechModels.voices.id, null, forTpu = false, tpu = false)
    private var processor = SpeechProcessor.CPU
    private var separator: OfflineSpeakerDiarization? = null
    private var extractor: SpeakerEmbeddingExtractor? = null

    init {
        if (!store.isInstalled(LocalSpeechModels.voices)) throw SpeechRecognitionException("The models that tell voices apart are not downloaded")
        SpeechHardware.initialize(context)
        processor = SpeechHardware.processor(ID, candidates)
    }

    private fun embedding(on: SpeechProcessor) = SpeakerEmbeddingExtractorConfig(voiceModel, threads, false, on.provider ?: "cpu")

    private fun <T> loading(load: () -> T): T = try {
        load()
    } catch (e: IllegalArgumentException) {
        throw SpeechRecognitionException("The models that tell voices apart could not be loaded")
    }

    override fun separate(samples: FloatArray): List<List<Span>> = SpeechHardware.guard(ID, processor) {
        val active = separator ?: loading {
            OfflineSpeakerDiarization(config = OfflineSpeakerDiarizationConfig(
                // This one is tiny and made for the CPU.
                segmentation = OfflineSpeakerSegmentationModelConfig(OfflineSpeakerSegmentationPyannoteModelConfig(File(folder, "segmentation.onnx").path), threads, false, "cpu"),
                embedding = embedding(processor),
                clustering = FastClusteringConfig(-1, THRESHOLD),
                minDurationOn = 0.3f, minDurationOff = 0.5f,
            ))
        }.also { separator = it }
        active.process(samples).groupBy { it.speaker }.values.map { spans ->
            spans.map { Span((it.start * 1000).toLong(), (it.end * 1000).toLong()) }.sortedBy { it.start }
        }
    }

    override fun print(samples: FloatArray): FloatArray? = SpeechHardware.guard(ID, processor) {
        print(extractor ?: loading { SpeakerEmbeddingExtractor(config = embedding(processor)) }.also { extractor = it }, samples)
    }

    private fun print(active: SpeakerEmbeddingExtractor, samples: FloatArray): FloatArray? {
        if (samples.size < SpeechAudioFormat.SAMPLE_RATE / 2) return null
        val stream = active.createStream()
        return try {
            stream.acceptWaveform(samples, SpeechAudioFormat.SAMPLE_RATE)
            stream.inputFinished()
            if (active.isReady(stream)) active.compute(stream) else null
        } finally {
            stream.release()
        }
    }

    /** Once per phone: which processor is fastest for the larger of the two models, and still right? */
    fun measureOnce(samples: FloatArray) {
        if (!SpeechHardware.shouldMeasure(ID, candidates)) return
        var truth: FloatArray? = null
        val results = candidates.map { on ->
            runCatching {
                SpeechHardware.guard(ID, on) {
                    val tried = SpeakerEmbeddingExtractor(config = embedding(on))
                    try {
                        print(tried, samples)
                        val start = System.nanoTime()
                        val print = repeat(ROUNDS, tried, samples)
                        val ms = (System.nanoTime() - start) / 1_000_000
                        if (on == SpeechProcessor.CPU) truth = print
                        SpeechSpeed(on, ms, print != null && truth != null && likeness(print, truth!!) > 0.99f)
                    } finally {
                        tried.release()
                    }
                }
            }.getOrElse { SpeechSpeed(on, null, false) }
        }
        SpeechHardware.report(ID, results)
        processor = SpeechHardware.processor(ID, candidates)
    }

    private fun repeat(times: Int, tried: SpeakerEmbeddingExtractor, samples: FloatArray): FloatArray? {
        var print: FloatArray? = null
        for (round in 0 until times) print = print(tried, samples)
        return print
    }

    override fun close() {
        separator?.release()
        separator = null
        extractor?.release()
        extractor = null
    }

    private companion object {
        val ID = LocalSpeechModels.voices.id
        const val THRESHOLD = 0.5f
        const val ROUNDS = 3
    }
}
