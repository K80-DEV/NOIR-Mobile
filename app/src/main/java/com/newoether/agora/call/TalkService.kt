package com.newoether.agora.call

import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Binder
import android.os.Bundle
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.Process
import com.newoether.agora.NoirApplication
import com.newoether.agora.automation.isLocalModel
import com.newoether.agora.data.SpeechEngineType
import com.newoether.agora.data.SpeechRecognitionConfig
import com.newoether.agora.data.TextToSpeechConfig
import com.newoether.agora.data.shownAgentName
import com.newoether.agora.di.AppContainer
import com.newoether.agora.meeting.MeetingSound
import com.newoether.agora.profile.ProfileKeys
import com.newoether.agora.profile.text
import com.newoether.agora.speech.CloudTtsClient
import com.newoether.agora.speech.LocalTtsEngine
import com.newoether.agora.speech.LocalTtsModelStore
import com.newoether.agora.speech.LocalTtsModels
import com.newoether.agora.speech.PcmAudioPlayer
import com.newoether.agora.speech.SystemTtsEngine
import com.newoether.agora.speech.TtsTextPreprocessor
import com.newoether.agora.speech.pcm16ToFloat
import com.newoether.agora.util.DebugLog
import com.newoether.agora.viewmodel.oneAnswer
import com.newoether.agora.viewmodel.transcribeVoiceUtterance
import dev.k80.noir.talk.INoirTalk
import java.io.File
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Lets the agent speak on the phone through NOIR Dialer. The person on the line is a stranger, so this gives away nothing of
 * the user: the model gets no tools, no memories and no chats, only the two texts that NOIR Dialer sends.
 */
class TalkService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val localVoice = lazy { LocalTtsModelStore(applicationContext, scope).let { it to LocalTtsEngine(applicationContext, it, scope) } }
    private val systemVoice = lazy { SystemTtsEngine(applicationContext) }

    /** Android would let every app connect, so each call is checked: only NOIR Dialer, and only signed by the same person as NOIR. */
    private fun check() {
        val uid = Binder.getCallingUid()
        val packages = packageManager
        if (packages.getPackagesForUid(uid)?.contains(PHONE) != true || packages.checkSignatures(uid, Process.myUid()) != PackageManager.SIGNATURE_MATCH) throw SecurityException("Only for NOIR Dialer")
    }

    /** TalkService's own threads. The conversation runs on the pool this app uses for everything else; a call handshake must never queue up behind it. */
    private val workPool = Executors.newFixedThreadPool(TALK_WORKERS) { made -> Thread(made, "noir-talk").apply { isDaemon = true } }

    /**
     * Runs one binder job with a hard deadline. The job runs on [workPool] — never starved by the
     * conversation — and [withHardDeadline] gives up on the clock rather than on the job's
     * cooperation, so NOIR Dialer is never left waiting in silence: it gets an answer, or a clean
     * problem it can act on and let the phone ring for.
     */
    private fun <T> work(seconds: Long, job: suspend (AppContainer) -> T): T =
        withHardDeadline(workPool, seconds, HARD_DEADLINE_GRACE_SECONDS) {
            runBlocking {
                withTimeoutOrNull(seconds * 1000) {
                    val container = (application as NoirApplication).awaitContainer() ?: throw IOException("NOIR could not start")
                    container.settingsRepository.awaitInitialLoad()
                    container.providerRegistry.awaitInitialSync()
                    job(container)
                } ?: throw IOException("NOIR ran out of time getting ready")
            }
        }

    private fun answer(what: String, seconds: Long, job: suspend (AppContainer) -> String): Bundle {
        check()
        return Bundle().apply { try { putString("text", work(seconds, job)) } catch (wrong: Exception) { putString("problem", said(what, wrong)) } }
    }

    private fun said(what: String, wrong: Exception): String {
        DebugLog.w("Talk", "$what failed", wrong)
        return wrong.message?.take(300)?.ifBlank { null } ?: wrong.javaClass.simpleName
    }

    private val talk = object : INoirTalk.Stub() {
        override fun version() = 1

        override fun about(): Bundle {
            check()
            // Kept under NOIR Dialer's wait for this handshake, so even a slow answer arrives in time to act on.
            return handshake { work(ABOUT_SECONDS) { container ->
                val ears = ears(container)
                val voice = voice(container)
                val model = container.settingsRepository.selectedModel.value
                val online = buildList {
                    ears?.takeIf { it.type == SpeechEngineType.CLOUD }?.let { add(it.name) }
                    if (model.isNotBlank() && !container.providerRegistry.isLocalModel(model)) add(container.providerRegistry.providerForModel(model))
                    voice?.takeIf { it.type == SpeechEngineType.CLOUD }?.let { add(it.name) }
                }
                val missing = buildList {
                    if (ears == null || ears.type == SpeechEngineType.LOCAL && runCatching { container.chatRuntime.speechInput.localEngine.requireReady(ears) }.isFailure) add("ears")
                    if (model.isBlank()) add("model")
                    if (voice == null || voice.type == SpeechEngineType.LOCAL && LocalTtsModels.byId(voice.presetId)?.let(localVoice.value.first::isInstalled) != true) add("voice")
                }
                val fields = container.profile.profiles.load()
                Bundle().apply {
                    putString("agent", container.settingsManager.shownAgentName.first().orEmpty())
                    putString("agent_pronouns", fields.text(ProfileKeys.AGENT_PRONOUNS))
                    putString("user", fields.text(ProfileKeys.USER_NAME))
                    putString("user_pronouns", fields.text(ProfileKeys.USER_PRONOUNS))
                    putString("language", ears?.language.orEmpty())
                    putStringArrayList("missing", ArrayList(missing))
                    putStringArrayList("online", ArrayList(online.distinct()))
                }
            } }
        }

        override fun hear(sound: ParcelFileDescriptor): Bundle = ParcelFileDescriptor.AutoCloseInputStream(sound).use { input ->
            answer("Hearing", 60) { container ->
                val pcm = TalkSound.read(input, MOST_SOUND)
                transcribeVoiceUtterance(ears(container) ?: throw IOException("No speech recognition is chosen in NOIR"), container.chatRuntime.speechInput, pcm, pcm16ToFloat(pcm))
            }
        }

        override fun ask(rules: String, question: String): Bundle = answer("Thinking", 60) { container ->
            val model = container.settingsRepository.selectedModel.value.ifBlank { throw IOException("No model is chosen in NOIR") }
            oneAnswer(container.settingsRepository, container.providerRegistry, model, rules, question)
        }

        override fun say(text: String, sound: ParcelFileDescriptor): String = ParcelFileDescriptor.AutoCloseOutputStream(sound).use { out ->
            check()
            try {
                work(120) { container -> speak(voice(container) ?: throw IOException("No voice is chosen in NOIR"), text, out) }
                ""
            } catch (wrong: Exception) {
                said("Speaking", wrong)
            }
        }
    }

    /** Android's own recognition only listens to the microphone, so it is of no use for a call. */
    private suspend fun ears(container: AppContainer): SpeechRecognitionConfig? =
        container.settingsManager.speechRecognition.settings.first().active?.takeIf { it.type != SpeechEngineType.SYSTEM }

    private suspend fun voice(container: AppContainer): TextToSpeechConfig? = container.settingsManager.textToSpeech.settings.first().active

    private suspend fun speak(voice: TextToSpeechConfig, text: String, out: java.io.OutputStream) {
        val parts = TtsTextPreprocessor.splitIntoChunks(TtsTextPreprocessor.prepareForSpeech(text), maxChars = 220, firstChunkMaxChars = 100)
        if (parts.isEmpty()) return
        val gone = AtomicBoolean(false)
        val sink = TalkSound(out, ::decode) { gone.set(true) }
        when (voice.type) {
            SpeechEngineType.CLOUD -> CloudTtsClient.speak(voice, parts, sink, gone, onFirstAudio = {})
            SpeechEngineType.LOCAL -> localVoice.value.second.speak(voice, parts, sink, gone) {}
            SpeechEngineType.SYSTEM -> for (part in parts) if (!gone.get()) file("wav") { made ->
                systemVoice.value.write(voice, part, made)
                val wav = made.readBytes()
                PcmAudioPlayer.parseWavHeader(wav)?.let { (start, rate) -> sink.writePcm16(wav, start, wav.size - start, rate) }
            }
        }
        if (sink.empty && !gone.get()) throw IOException("The voice made no sound")
    }

    /** Some services answer with MP3 and the like. */
    private suspend fun decode(bytes: ByteArray, extension: String): Pair<ByteArray, Int> = file(extension) { given ->
        given.writeBytes(bytes)
        file("wav") { plain ->
            MeetingSound.decode(given, plain) {}
            val wav = plain.readBytes()
            val (start, rate) = PcmAudioPlayer.parseWavHeader(wav) ?: throw IOException("The voice sent a sound that this phone cannot read")
            wav.copyOfRange(start.coerceAtMost(wav.size), wav.size) to rate
        }
    }

    private suspend fun <T> file(extension: String, use: suspend (File) -> T): T {
        val made = File.createTempFile("talk", "." + extension.filter(Char::isLetterOrDigit), cacheDir)
        return try { use(made) } finally { made.delete() }
    }

    override fun onBind(intent: Intent?): IBinder = talk

    override fun onDestroy() {
        if (localVoice.isInitialized()) localVoice.value.second.releaseNow()
        if (systemVoice.isInitialized()) systemVoice.value.shutdown()
        scope.cancel()
        workPool.shutdownNow()
        super.onDestroy()
    }

    private companion object {
        const val PHONE = "dev.k80.noir.dialer"
        /** Two minutes. NOIR Dialer sends one sentence or a few. */
        const val MOST_SOUND = 2 * 60 * 16_000 * 2
        /** TalkService's own worker threads — phone calls never queue up behind the conversation. */
        const val TALK_WORKERS = 4
        /** Slack past a job's own timeout, for the hard deadline to fire when the job cannot be cancelled. */
        const val HARD_DEADLINE_GRACE_SECONDS = 1L
        /** NOIR may have to start first, which takes some seconds. */
        const val ABOUT_SECONDS = 10L
    }
}

/**
 * Android hands only a few kinds of errors to the other app. Any other one, such as an IOException, arrives there as an
 * empty answer that says nothing.
 */
internal fun <T> handshake(block: () -> T): T = try {
    block()
} catch (known: SecurityException) {
    throw known
} catch (wrong: Exception) {
    throw IllegalStateException(wrong.message ?: wrong.javaClass.simpleName)
}

/**
 * Runs [block] on [pool] and always returns within `seconds + graceSeconds` — even if [block] is
 * stuck on something no cancellation can reach. The deadline is hard because [java.util.concurrent.Future.get]
 * gives up on the clock, not on the block's cooperation. This is what keeps a binder call from ever
 * leaving NOIR Dialer hanging when NOIR is busy carrying a conversation.
 */
internal fun <T> withHardDeadline(pool: ExecutorService, seconds: Long, graceSeconds: Long, block: () -> T): T {
    val future = pool.submit(Callable { block() })
    return try {
        future.get(seconds + graceSeconds, TimeUnit.SECONDS)
    } catch (lost: TimeoutException) {
        future.cancel(true)
        throw IOException("NOIR is busy and could not answer in time")
    } catch (lost: ExecutionException) {
        throw lost.cause ?: IOException("NOIR could not answer", lost)
    }
}
