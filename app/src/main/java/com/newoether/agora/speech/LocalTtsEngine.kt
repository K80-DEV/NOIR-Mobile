package com.newoether.agora.speech

import android.content.Context
import androidx.annotation.Keep
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsMatchaModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsSupertonicModelConfig
import com.newoether.agora.api.local.LiteRtProcessor
import com.newoether.agora.api.local.liteRtToolOrder
import com.newoether.agora.api.local.tpuReady
import com.newoether.agora.data.TextToSpeechConfig
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Runs sherpa-onnx offline text-to-speech and models in LiteRT format on-device. Keeps one voice model resident between
 * utterances and releases it after [IDLE_RELEASE_MS] to reclaim memory.
 *
 * Nothing can interrupt the native code of a voice, and a driver can hang in it. So it works in a [Room] of its own: who
 * stops does not wait for it, and a room that does not become free is left behind for a new one.
 */
internal class LocalTtsEngine(
    context: Context,
    private val store: LocalTtsModelStore,
    private val scope: CoroutineScope,
    /** Where a voice in LiteRT format can run, best first. */
    private val processors: () -> List<LiteRtProcessor> = { liteRtToolOrder(tpuReady(context.applicationContext)) },
    private val phononRuns: () -> Boolean = PhononLibrary::runsHere,
    private val openVoice: (String, Float, List<LiteRtProcessor>) -> PhoneVoice = { path, speed, order ->
        openPhoneVoice(context.applicationContext, path, speed, order)
    },
    private val openPhonon: (File, Float) -> PhoneVoice = ::PhononVoice,
    /** How long a voice on the TPU may take to its first sound. The first start prepares the model, which is slow. */
    private val tpuPatienceMs: Long = 30_000L,
    /** How long a voice that nobody waits for any more may keep the next one waiting. */
    private val stuckMs: Long = 10_000L,
) {
    private class Room {
        val mutex = Mutex()
        @Volatile var liteRtVoice: PhoneVoice? = null
        var tts: OfflineTts? = null
        var sounds: EnglishSounds? = null
        var loadedModelId: String? = null

        /** Since when nobody waits for what is being made here, or 0. */
        @Volatile var leftAt = 0L

        fun unload() {
            tts?.release()
            tts = null
            sounds = null
            liteRtVoice?.close()
            liteRtVoice = null
            loadedModelId = null
        }
    }

    private val appContext = context.applicationContext
    @Volatile private var room = Room()
    /** Rooms that were left behind and did not come back yet. Each one holds a model in memory. */
    private val lost = AtomicInteger(0)
    /** Voices that made no sound on the TPU since the app was started. */
    private val notOnTpu = ConcurrentHashMap.newKeySet<String>()
    @Volatile private var releaseJob: Job? = null
    /** Loading a voice takes seconds, so a phone with much memory keeps it longer. */
    private val roomy by lazy {
        val memory = android.app.ActivityManager.MemoryInfo()
        appContext.getSystemService(android.app.ActivityManager::class.java)?.getMemoryInfo(memory)
        memory.totalMem >= ROOMY_BYTES
    }

    /** Fails fast when the selected on-device model is unknown or not downloaded. */
    fun requireReady(config: TextToSpeechConfig): LocalTtsModel {
        val model = LocalTtsModels.byId(config.presetId)
            ?: throw TtsException("Unknown local TTS model")
        if (!store.isInstalled(model)) {
            throw TtsException("${model.displayName} is not downloaded")
        }
        if (model.kind == LocalTtsModelKind.PHONON && !phononRuns()) throw TtsException("${model.displayName} does not run on the processor of this phone")
        return model
    }

    /**
     * Synthesizes [chunks] sequentially and streams PCM floats into [player]. Calls
     * [onFirstAudio] once the first non-empty audio buffer arrives so the UI can transition from
     * loading to speaking.
     */
    suspend fun speak(
        config: TextToSpeechConfig,
        chunks: List<String>,
        player: TtsAudioSink,
        aborted: AtomicBoolean,
        onFirstAudio: () -> Unit,
    ) {
        val model = requireReady(config)
        while (true) {
            val order = if (model.kind != LocalTtsModelKind.LITERT) emptyList()
            // A file that was not built for a TPU would only lose time there.
            else processors().filterNot { it == LiteRtProcessor.TPU && (model.liteRt?.tensor == null || model.id in notOnTpu) }
            val tpu = LiteRtProcessor.TPU in order
            val here = enter()
            val gone = AtomicBoolean(false)
            val started = AtomicBoolean(false)
            // Not a child of the caller: whoever stops must not wait until the native code comes back.
            val work = scope.async(Dispatchers.Default) {
                try {
                    runCatching { make(here, model, config, chunks, order, player, { gone.get() || aborted.get() }) {
                        if (started.compareAndSet(false, true)) onFirstAudio()
                    } }
                } finally {
                    leave(here)
                }
            }
            try {
                val quiet = tpu && withTimeoutOrNull(tpuPatienceMs) { while (!started.get() && !work.isCompleted) delay(50) } == null
                if (!quiet) {
                    work.await().getOrThrow()
                    return
                }
            } finally {
                // Also when the caller was cancelled. If the work is done, this changes nothing any more.
                gone.set(true)
                if (!work.isCompleted) {
                    here.leftAt = now()
                    here.liteRtVoice?.stop()
                }
            }
            DebugLog.w(TAG, "No sound from ${model.displayName} on the TPU, now without it")
            notOnTpu += model.id
            if (order.size == 1) throw TtsException("${model.displayName} makes no sound on the TPU")
            replace(here)
        }
    }

    private fun now() = System.nanoTime() / 1_000_000

    /** The room, locked. A stuck one is not waited for. */
    private suspend fun enter(): Room {
        while (true) {
            val here = room
            if (here.mutex.tryLock()) {
                if (here === room) {
                    releaseJob?.cancel()
                    here.leftAt = 0
                    return here
                }
                here.mutex.unlock()
            } else if (here.leftAt.let { it > 0 && now() - it >= stuckMs }) {
                replace(here)
            } else {
                delay(20)
            }
        }
    }

    private fun replace(stuck: Room) = synchronized(lost) {
        if (room !== stuck) return@synchronized
        if (lost.get() >= MAX_LOST) throw TtsException("The voice on this phone is stuck. Close NOIR and open it again")
        lost.incrementAndGet()
        room = Room()
        DebugLog.w(TAG, "A voice did not stop, so the next one gets a new place")
    }

    private fun leave(here: Room) {
        val left = synchronized(lost) { (here !== room).also { if (it) lost.decrementAndGet() } }
        if (left) runCatching { here.unload() } else scheduleRelease(here)
        here.leftAt = 0
        here.mutex.unlock()
    }

    /** The native part. It ends early once [stopped], but only between two pieces of sound. */
    private fun make(
        here: Room,
        model: LocalTtsModel,
        config: TextToSpeechConfig,
        chunks: List<String>,
        order: List<LiteRtProcessor>,
        player: TtsAudioSink,
        stopped: () -> Boolean,
        onFirstAudio: () -> Unit,
    ) {
        val speed = config.speed.coerceIn(0.5f, 2.0f)
        fun play(samples: FloatArray, sampleRate: Int): Boolean {
            if (stopped()) return false
            if (samples.isNotEmpty()) {
                onFirstAudio()
                player.writeFloatPcm(samples, sampleRate)
            }
            return !stopped()
        }
        if (stopped()) return
        if (model.kind == LocalTtsModelKind.LITERT || model.kind == LocalTtsModelKind.PHONON) {
            val voice = obtainVoice(here, model, speed, order)
            val voiceId = model.voices.firstOrNull { it.id == config.voice }?.id ?: model.defaultVoiceId
            for (chunk in chunks) {
                if (stopped()) return
                player.nextPart()
                voice.say(chunk, voiceId, ::play)
            }
            return
        }
        val engine = obtain(here, model)
        val sampleRate = engine.sampleRate().takeIf { it > 0 } ?: 24_000
        val maxSpeakers = engine.numSpeakers().coerceAtLeast(1)
        val sid = (config.voice.toIntOrNull() ?: model.defaultVoiceId.toIntOrNull() ?: 0)
            .coerceIn(0, maxSpeakers - 1)
        val callback = SherpaTtsCallback { samples -> if (play(samples, sampleRate)) 1 else 0 }
        for (chunk in chunks) {
            if (stopped()) return
            player.nextPart()
            when (model.kind) {
                LocalTtsModelKind.SUPERTONIC -> {
                    val lang = SpeechLanguages.primary(config.language)
                        .takeIf { it in model.languages } ?: "na"
                    val genConfig = GenerationConfig(
                        sid = sid,
                        speed = speed,
                        numSteps = SUPERTONIC_STEPS,
                        extra = mapOf("lang" to lang),
                    )
                    engine.generateWithConfigAndCallback(chunk, genConfig, callback)
                }
                LocalTtsModelKind.KOKORO,
                LocalTtsModelKind.OWN,
                LocalTtsModelKind.MATCHA -> {
                    val sounds = here.sounds
                    if (sounds == null) engine.generateWithCallback(chunk, sid, speed, callback)
                    else sounds.sentences(chunk).takeIf { it.isNotEmpty() }?.let { said ->
                        engine.generateWithConfigAndCallback(chunk, GenerationConfig(sid = sid, speed = speed, phonemeCodepoints = said), callback)
                    }
                }
                LocalTtsModelKind.LITERT, LocalTtsModelKind.PHONON -> error("Not a sherpa-onnx model")
            }
        }
    }

    private fun obtainVoice(here: Room, model: LocalTtsModel, speed: Float, order: List<LiteRtProcessor>): PhoneVoice {
        val key = "${model.id}@$speed@$order"
        here.liteRtVoice?.let { if (here.loadedModelId == key) return it }
        here.unload()
        val created = try {
            if (model.kind == LocalTtsModelKind.PHONON) openPhonon(store.directory(model), speed)
            else openVoice(File(store.directory(model), model.own?.parts?.get("model") ?: model.files.single().path).path, speed, order)
        } catch (e: LinkageError) {
            throw TtsException("Cannot load ${model.displayName}: ${e.message}")
        } catch (e: IllegalStateException) {
            throw TtsException("Cannot load ${model.displayName}")
        }
        here.liteRtVoice = created
        here.loadedModelId = key
        return created
    }

    private fun obtain(here: Room, model: LocalTtsModel): OfflineTts {
        here.tts?.let { if (here.loadedModelId == model.id) return it }
        here.unload()
        val dir = store.directory(model)
        val created = try {
            here.sounds = model.own?.let { ownSounds(it, dir) }
            OfflineTts(assetManager = null, config = buildConfig(model, dir))
        } catch (e: Exception) {
            throw TtsException("Cannot load ${model.displayName}: ${e.message ?: e.javaClass.simpleName}")
        }
        here.tts = created
        here.loadedModelId = model.id
        return created
    }

    private fun buildConfig(model: LocalTtsModel, dir: File): OfflineTtsConfig {
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 4)
        val zhFsts = listOf("phone-zh.fst", "date-zh.fst", "number-zh.fst")
            .map { File(dir, it).absolutePath }
            .joinToString(",")
        return when (model.kind) {
            LocalTtsModelKind.KOKORO -> OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    kokoro = OfflineTtsKokoroModelConfig(
                        model = File(dir, "model.int8.onnx").absolutePath,
                        voices = File(dir, "voices.bin").absolutePath,
                        tokens = File(dir, "tokens.txt").absolutePath,
                        lexicon = "${File(dir, "lexicon-us-en.txt").absolutePath},${File(dir, "lexicon-zh.txt").absolutePath}",
                    ),
                    numThreads = threads,
                    provider = "cpu",
                ),
                ruleFsts = zhFsts,
                maxNumSentences = 1,
            )
            LocalTtsModelKind.SUPERTONIC -> OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    supertonic = OfflineTtsSupertonicModelConfig(
                        durationPredictor = File(dir, "duration_predictor.int8.onnx").absolutePath,
                        textEncoder = File(dir, "text_encoder.int8.onnx").absolutePath,
                        vectorEstimator = File(dir, "vector_estimator.int8.onnx").absolutePath,
                        vocoder = File(dir, "vocoder.int8.onnx").absolutePath,
                        ttsJson = File(dir, "tts.json").absolutePath,
                        unicodeIndexer = File(dir, "unicode_indexer.bin").absolutePath,
                        voiceStyle = File(dir, "voice.bin").absolutePath,
                    ),
                    numThreads = threads,
                    provider = "cpu",
                ),
                maxNumSentences = 1,
            )
            LocalTtsModelKind.MATCHA -> OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    matcha = OfflineTtsMatchaModelConfig(
                        acousticModel = File(dir, "model-steps-3.onnx").absolutePath,
                        vocoder = File(dir, "vocos-16khz-univ.onnx").absolutePath,
                        lexicon = File(dir, "lexicon.txt").absolutePath,
                        tokens = File(dir, "tokens.txt").absolutePath,
                    ),
                    numThreads = threads,
                    provider = "cpu",
                ),
                ruleFsts = zhFsts,
                maxNumSentences = 1,
            )
            LocalTtsModelKind.OWN -> ownVoiceConfig(model.own!!, dir, threads)
            LocalTtsModelKind.LITERT, LocalTtsModelKind.PHONON -> error("Not a sherpa-onnx model")
        }
    }

    private fun scheduleRelease(here: Room) {
        releaseJob = scope.launch(Dispatchers.Default) {
            delay(if (roomy) IDLE_RELEASE_ROOMY_MS else IDLE_RELEASE_MS)
            here.mutex.withLock { here.unload() }
        }
    }

    fun releaseNow() {
        releaseJob?.cancel()
        val here = room
        scope.launch(Dispatchers.Default) {
            here.mutex.withLock { here.unload() }
        }
    }

    private companion object {
        const val IDLE_RELEASE_MS = 120_000L
        const val IDLE_RELEASE_ROOMY_MS = 900_000L
        const val ROOMY_BYTES = 7_000_000_000L
        const val SUPERTONIC_STEPS = 5
        const val MAX_LOST = 2
        const val TAG = "LocalTts"
    }
}

/**
 * Concrete [Function1] kept intact across R8. sherpa-onnx's JNI resolves
 * `invoke([F)Ljava/lang/Integer;` directly on the callback object, whereas Kotlin/D8 synthetic
 * lambdas only expose the erased `invoke(Ljava/lang/Object;)Ljava/lang/Object;` bridge and cause
 * a native abort on release builds.
 */
@Keep
internal class SherpaTtsCallback(
    private val block: (FloatArray) -> Int,
) : Function1<FloatArray, Int> {
    @Keep
    override fun invoke(samples: FloatArray): Int = block(samples)
}
