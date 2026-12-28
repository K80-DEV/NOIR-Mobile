package com.newoether.agora.meeting

import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiser
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserGtcrnModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserModelConfig
import com.newoether.agora.speech.LocalSpeechModelStore
import com.newoether.agora.speech.LocalSpeechModels
import com.newoether.agora.speech.SpeechAudioFormat
import com.newoether.agora.speech.SpeechRecognitionException
import java.io.Closeable
import java.io.File
import java.io.IOException

/** Takes fans, traffic and other noise out of a recording. */
internal interface NoiseTool : Closeable {
    fun clean(samples: FloatArray): FloatArray
}

internal class NoiseFilter(model: File, threads: Int) : NoiseTool {
    constructor(store: LocalSpeechModelStore) : this(File(store.directory(LocalSpeechModels.noise), "gtcrn.onnx"), 2)

    private val active: OfflineSpeechDenoiser

    init {
        if (!model.isFile) throw SpeechRecognitionException("The noise filter is not downloaded")
        active = try {
            OfflineSpeechDenoiser(config = OfflineSpeechDenoiserConfig(OfflineSpeechDenoiserModelConfig(gtcrn = OfflineSpeechDenoiserGtcrnModelConfig(model.path), numThreads = threads)))
        } catch (e: IllegalArgumentException) {
            throw SpeechRecognitionException("The noise filter could not be loaded")
        }
    }

    override fun clean(samples: FloatArray): FloatArray = active.run(samples, SpeechAudioFormat.SAMPLE_RATE).samples
    override fun close() = active.release()
}

/** Cleans [source] in parts. Each one starts a little earlier, because the filter first has to get used to the noise. */
internal fun cleanAll(source: WavAudio, target: File, tool: NoiseTool, step: (Float) -> Unit) {
    val part = File(target.path + ".new")
    part.delete()
    WavWriter(part).use { out ->
        var at = 0L
        while (at < source.samples) {
            step(at.toFloat() / source.samples)
            val lead = minOf(at, LEAD).toInt()
            val count = minOf(STEP, source.samples - at).toInt()
            val clean = tool.clean(source.floats(at - lead, lead + count))
            // Exactly as long as before, or the times would no longer fit.
            out.write(ShortArray(count) { index -> ((clean.getOrElse(lead + index) { 0f }).coerceIn(-1f, 1f) * 32767).toInt().toShort() }, count)
            at += count
        }
    }
    if (!part.renameTo(target)) throw IOException("The cleaned sound could not be saved")
}

private const val STEP = 60L * SpeechAudioFormat.SAMPLE_RATE
private const val LEAD = 2L * SpeechAudioFormat.SAMPLE_RATE
