package com.newoether.agora.translate

import android.content.Context
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.newoether.agora.speech.SpeechAudioFormat

/** Cuts what the microphone hears into sentences. */
internal interface Sentences : AutoCloseable {
    val speaking: Boolean
    /** What is finished now. */
    fun add(samples: FloatArray): List<FloatArray>
    /** What is left, because nobody waits for a pause anymore. */
    fun rest(): List<FloatArray>
    fun forget()
    override fun close() {}
}

/** With the same small model that voice chat uses to hear when somebody speaks. */
internal class VadSentences(context: Context, pauseMs: Int) : Sentences {
    private val vad = Vad(
        assetManager = context.applicationContext.assets,
        config = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = "speech/silero_vad.onnx", threshold = 0.5f, minSilenceDuration = pauseMs / 1000f, minSpeechDuration = 0.25f, windowSize = WINDOW, maxSpeechDuration = 25f,
            ),
            sampleRate = SpeechAudioFormat.SAMPLE_RATE, numThreads = 1,
        ),
    )
    private var waiting = FloatArray(0)

    override val speaking: Boolean get() = vad.isSpeechDetected()

    override fun add(samples: FloatArray): List<FloatArray> {
        waiting += samples
        var at = 0
        while (at + WINDOW <= waiting.size) { vad.acceptWaveform(waiting.copyOfRange(at, at + WINDOW)); at += WINDOW }
        waiting = waiting.copyOfRange(at, waiting.size)
        return finished()
    }

    override fun rest(): List<FloatArray> { vad.flush(); return finished().also { forget() } }

    override fun forget() { waiting = FloatArray(0); vad.reset() }

    private fun finished() = buildList { while (!vad.empty()) { add(vad.front().samples); vad.pop() } }

    override fun close() = vad.release()

    private companion object { const val WINDOW = 512 }
}
