package com.newoether.agora.ears

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.k2fsa.sherpa.onnx.KeywordSpotter
import com.k2fsa.sherpa.onnx.KeywordSpotterConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineStream
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.newoether.agora.meeting.NoiseFilter
import com.newoether.agora.speech.SpeechAudioFormat
import com.newoether.agora.speech.SpeechRecognitionException
import java.io.File

private const val RATE = SpeechAudioFormat.SAMPLE_RATE

/** The small model only listens for the name. What else is said, it does not write down. */
internal class NameSpotter(folder: File, cache: File, ways: List<String>, strictness: Strictness) : Spotter {
    private val spotter: KeywordSpotter
    private val cleaner = NoiseFilter(File(folder, "gtcrn.onnx"), 1)
    private var waiting = FloatArray(0)

    init {
        require(ways.isNotEmpty())
        val names = File(cache, "ears-name.txt").apply { writeText(ways.joinToString("\n", postfix = "\n") { "$it @name" }) }
        spotter = KeywordSpotter(config = KeywordSpotterConfig(modelConfig = model(folder), keywordsFile = names.path, keywordsScore = strictness.score, keywordsThreshold = strictness.threshold, maxActivePaths = 4))
    }

    override fun begin() { waiting = FloatArray(0) }

    override fun hear(samples: FloatArray): Boolean { waiting += samples; return false }

    /** The noise is taken out of the start of the sentence in one piece: that finds the name more often, in a car and at home. */
    override fun end(): Boolean {
        val stream = spotter.createStream("")
        try {
            stream.acceptWaveform(cleaner.clean(waiting), RATE)
            // The model looks a little ahead, so silence after the last word brings out what it has already heard.
            stream.acceptWaveform(FloatArray(RATE * 8 / 10), RATE)
            return found(stream)
        } finally {
            stream.release()
            waiting = FloatArray(0)
        }
    }

    private fun found(now: OnlineStream): Boolean {
        while (spotter.isReady(now)) {
            spotter.decode(now)
            if (spotter.getResult(now).keyword.isNotEmpty()) return true
        }
        return false
    }

    override fun close() {
        spotter.release()
        cleaner.close()
    }

    companion object {
        private val SHIFTS = listOf(RATE / 2, RATE * 6 / 10, RATE * 7 / 10)

        /** The rumble of a road, [share] as loud as the voice. */
        internal fun inCar(samples: FloatArray, share: Float): FloatArray {
            val random = java.util.Random(7)
            var low = 0f
            val road = FloatArray(samples.size) { low = low * 0.985f + random.nextGaussian().toFloat(); low }
            fun strength(of: FloatArray) = kotlin.math.sqrt(of.sumOf { (it * it).toDouble() } / of.size.coerceAtLeast(1)).toFloat()
            val scale = strength(samples) * share / strength(road).coerceAtLeast(1e-6f)
            return FloatArray(samples.size) { samples[it] + road[it] * scale }
        }

        private fun model(folder: File) = OnlineModelConfig(
            transducer = OnlineTransducerModelConfig(File(folder, "encoder.onnx").path, File(folder, "decoder.onnx").path, File(folder, "joiner.onnx").path),
            tokens = File(folder, "tokens.txt").path, numThreads = 1,
        )

        fun sounds(folder: File, name: String): List<String> = File(folder, "words.txt").useLines { Sounds.of(name, it) }

        /**
         * How the model itself writes a name that somebody says. It cuts sound into steps, so the same word comes out a little
         * different depending on where a step begins, and in a car. All of these help to know the name again.
         */
        fun hear(folder: File, said: List<FloatArray>): List<String> {
            val recognizer = OnlineRecognizer(config = OnlineRecognizerConfig(modelConfig = model(folder), enableEndpoint = false))
            try {
                return said.flatMap { samples -> SHIFTS.map { FloatArray(it) + samples } + listOf(FloatArray(SHIFTS[0]) + inCar(samples, 0.25f), FloatArray(SHIFTS[1]) + inCar(samples, 0.4f)) }.map { samples ->
                    val stream = recognizer.createStream("")
                    try {
                        stream.acceptWaveform(samples + FloatArray(RATE * 8 / 10), RATE)
                        stream.inputFinished()
                        while (recognizer.isReady(stream)) recognizer.decode(stream)
                        recognizer.getResult(stream).tokens.joinToString(" ")
                    } finally {
                        stream.release()
                    }
                }
            } finally {
                recognizer.release()
            }
        }
    }
}

/** For a bigger model: it writes down the start of every sentence, and NOIR looks for the name in it. */
internal class TextSpotter(private val names: List<String>, private val write: (FloatArray) -> String) : Spotter {
    private var heard = FloatArray(0)
    override fun begin() { heard = FloatArray(0) }
    override fun hear(samples: FloatArray): Boolean { heard += samples; return false }
    override fun end(): Boolean = (runCatching { write(heard) }.getOrNull()?.let { EarsWords.afterName(it, names) } != null).also { heard = FloatArray(0) }
}

internal class SileroSense(context: Context) : VoiceSense {
    private val vad = Vad(
        assetManager = context.applicationContext.assets,
        config = VadModelConfig(
            sileroVadModelConfig = SileroVadModelConfig(
                model = "speech/silero_vad.onnx", threshold = 0.45f, minSilenceDuration = 0.25f, minSpeechDuration = 0.1f, windowSize = WINDOW, maxSpeechDuration = 25f,
            ),
            sampleRate = RATE, numThreads = 1,
        ),
    )

    override fun speaking(samples: FloatArray): Boolean {
        for (at in 0..samples.size - WINDOW step WINDOW) vad.acceptWaveform(samples.copyOfRange(at, at + WINDOW))
        // Only the yes or no is wanted, not the sound that it collects.
        while (!vad.empty()) vad.pop()
        return vad.isSpeechDetected()
    }

    override fun forget() = vad.reset()
    override fun close() = vad.release()

    private companion object { const val WINDOW = 512 }
}

/** Reads the microphone in long steps: the processor sleeps in between. */
/** Where the ears get their sound from. */
internal interface EarsSound : AutoCloseable {
    /** The next [EarsMicrophone.STEP] samples, or null if nothing comes for now. */
    fun next(): FloatArray?
}

/** Listens along with a recording, because only one of them can have the microphone. */
internal class EarsBeside : EarsSound {
    private val waiting = java.util.concurrent.ArrayBlockingQueue<FloatArray>(190)
    private var part = FloatArray(EarsMicrophone.STEP)
    private var filled = 0

    init { MeetingsNow.tap = ::take }

    private fun take(samples: ShortArray, count: Int) {
        for (index in 0 until count) {
            part[filled++] = samples[index] / 32768f
            if (filled < part.size) continue
            // While something is being answered nobody takes these. The newest ones count.
            while (!waiting.offer(part)) waiting.poll()
            part = FloatArray(EarsMicrophone.STEP)
            filled = 0
        }
    }

    override fun next(): FloatArray? = waiting.poll(1, java.util.concurrent.TimeUnit.SECONDS)
    override fun close() { MeetingsNow.tap = null }
}

internal class EarsMicrophone : EarsSound {
    private val shorts = ShortArray(STEP)

    @SuppressLint("MissingPermission")
    private val record = AudioRecord(
        MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
        maxOf(AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), RATE * 2 * 4),
    )

    init {
        if (record.state != AudioRecord.STATE_INITIALIZED) { record.release(); throw SpeechRecognitionException("Microphone is unavailable") }
        runCatching { record.startRecording() }
        if (record.recordingState != AudioRecord.RECORDSTATE_RECORDING) { record.release(); throw SpeechRecognitionException("Microphone is busy") }
    }

    override fun next(): FloatArray {
        var filled = 0
        while (filled < STEP) {
            val got = record.read(shorts, filled, STEP - filled)
            if (got <= 0) throw SpeechRecognitionException("Microphone was taken away")
            filled += got
        }
        return FloatArray(STEP) { shorts[it] / 32768f }
    }

    override fun close() {
        runCatching { record.stop() }
        record.release()
    }

    companion object {
        /** 160 ms, five windows of the model for voices. */
        const val STEP = 2_560
    }
}
