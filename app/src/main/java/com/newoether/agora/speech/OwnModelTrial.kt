package com.newoether.agora.speech

import android.app.Application
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.newoether.agora.api.local.LiteRtProcessor
import com.newoether.agora.data.ModelUse
import com.newoether.agora.speech.OwnModelException.Reason
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

/** The name of the process in which NOIR tries a model of the user for the first time. */
internal const val TRIAL_PROCESS = ":model"
private const val DIRECTORY = "directory"
private const val VOICES = "voices"
private const val PROBLEM = "problem"
private const val PATIENCE_MS = 180_000L

/** Whether this process only tries a model. Then nothing else of the app has to start in it. */
internal fun Application.onlyTriesModels(): Boolean = processName(this).endsWith(TRIAL_PROCESS)

private fun processName(app: Application): String =
    if (android.os.Build.VERSION.SDK_INT >= 28) Application.getProcessName()
    else runCatching { File("/proc/self/cmdline").readText().trimEnd('\u0000') }.getOrDefault(app.packageName)

/**
 * The library ends the whole process if a model is not as it expects, and nothing can catch that. So the first try
 * happens in a process of its own. If that one ends, the model is no good and NOIR still runs.
 */
class OwnModelTrialService : Service() {
    private val thread = HandlerThread("model-trial").apply { start() }

    override fun onBind(intent: Intent?): IBinder = Messenger(Handler(thread.looper) { message ->
        val answer = Bundle()
        try {
            answer.putInt(VOICES, run(File(message.data.getString(DIRECTORY).orEmpty())))
        } catch (e: Exception) {
            answer.putString(PROBLEM, e.message ?: e.javaClass.simpleName)
        } catch (e: LinkageError) {
            answer.putString(PROBLEM, e.message ?: e.javaClass.simpleName)
        }
        runCatching { message.replyTo?.send(Message.obtain().apply { data = answer }) }
        true
    }).binder

    override fun onDestroy() {
        super.onDestroy()
        Process.killProcess(Process.myPid())
    }

    private fun run(directory: File): Int {
        val model = readOwn(directory) ?: throw IllegalStateException("No description")
        return when (model.kind) {
            OwnKind.LITERT_VOICE -> openPhoneVoice(this, File(directory, model.parts.getValue("model")).path, 1f, listOf(LiteRtProcessor.CPU)).use { voice ->
                var heard = 0
                voice.say("Hello.", KOKORO_VOICES.first().id) { samples, _ -> heard += samples.size; true }
                check(heard > 0) { "No sound" }
                KOKORO_VOICES.size
            }
            OwnKind.LITERT_EAR -> {
                openTranscriber(this, File(directory, model.parts.getValue("model")).path, listOf(LiteRtProcessor.CPU)).close()
                0
            }
            else -> if (model.kind.use == ModelUse.SPEAK) speak(model, directory) else listen(model, directory)
        }
    }

    private fun speak(model: OwnSpeechModel, directory: File): Int {
        val voice = OfflineTts(assetManager = null, config = ownVoiceConfig(model, directory, 2))
        try {
            val sounds = ownSounds(model, directory)
            val sound = if (sounds == null) voice.generate("Hello.", 0, 1f)
            else voice.generateWithConfig("Hello.", GenerationConfig(phonemeCodepoints = sounds.sentences("Hello.")))
            check(sound.samples.isNotEmpty()) { "No sound" }
            return voice.numSpeakers().coerceAtLeast(1)
        } finally {
            voice.release()
        }
    }

    private fun listen(model: OwnSpeechModel, directory: File): Int {
        val config = ownEarConfig(model, directory, "", "").apply { numThreads = 2; provider = "cpu" }
        val ear = OfflineRecognizer(config = OfflineRecognizerConfig(modelConfig = config))
        val stream = ear.createStream()
        try {
            stream.acceptWaveform(FloatArray(SpeechAudioFormat.SAMPLE_RATE * 2) { if (it % 97 < 48) 0.01f else -0.01f }, SpeechAudioFormat.SAMPLE_RATE)
            ear.decode(stream)
            ear.getResult(stream)
            return 0
        } finally {
            stream.release()
            ear.release()
        }
    }
}

/** How many voices the model has. Throws if it does not run here. */
internal suspend fun tryOwnModel(context: Context, directory: File): Int {
    val result = CompletableDeferred<Bundle>()
    val replies = Messenger(Handler(Looper.getMainLooper()) { message -> result.complete(message.data) })
    val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            runCatching {
                Messenger(service).send(Message.obtain().apply { data = Bundle().apply { putString(DIRECTORY, directory.path) }; replyTo = replies })
            }.onFailure { result.complete(Bundle().apply { putString(PROBLEM, it.message.orEmpty()) }) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            result.complete(Bundle().apply { putString(PROBLEM, "It ended the process") })
        }
    }
    val app = context.applicationContext
    if (!app.bindService(Intent(app, OwnModelTrialService::class.java), connection, Context.BIND_AUTO_CREATE)) {
        runCatching { app.unbindService(connection) }
        throw OwnModelException(Reason.FAILED)
    }
    val answer = try {
        withTimeoutOrNull(PATIENCE_MS) { result.await() }
    } finally {
        runCatching { app.unbindService(connection) }
    } ?: throw OwnModelException(Reason.FAILED, "It took too long")
    answer.getString(PROBLEM)?.let { throw OwnModelException(Reason.FAILED, it.take(160)) }
    return answer.getInt(VOICES)
}
