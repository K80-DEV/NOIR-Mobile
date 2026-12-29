package com.newoether.agora.speech

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.newoether.agora.data.TextToSpeechConfig
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeout
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/** Summary of an Android system TTS voice for display in the settings editor. */
internal data class SystemTtsVoiceOption(
    val id: String,
    val label: String,
)

/**
 * Wraps Android's built-in [TextToSpeech] service for chunked assistant playback and voice listing.
 */
internal class SystemTtsEngine(context: Context) {
    private val appContext = context.applicationContext
    private val initLock = Any()
    @Volatile
    private var engine: TextToSpeech? = null
    private var ready: CompletableDeferred<TextToSpeech>? = null
    /** The voice app that is connected. Empty means the one the user chose in Android's settings. */
    private var app = ""

    /** The voice apps on this phone, by their package. */
    fun apps(): List<Pair<String, String>> {
        val packages = appContext.packageManager
        return packages.queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0)
            .mapNotNull { it.serviceInfo }.map { it.packageName to it.applicationInfo.loadLabel(packages).toString() }
            .distinctBy { it.first }.sortedBy { it.second.lowercase() }
    }

    private suspend fun obtain(wanted: String): TextToSpeech {
        // An app that was removed since must not take the voice away.
        val choice = wanted.takeIf { it.isNotBlank() && apps().any { app -> app.first == it } }.orEmpty()
        val deferred = synchronized(initLock) {
            if (choice != app) {
                runCatching { engine?.stop(); engine?.shutdown() }
                engine = null
                ready = null
                app = choice
            }
            ready ?: CompletableDeferred<TextToSpeech>().also { d ->
                ready = d
                var instance: TextToSpeech? = null
                instance = TextToSpeech(appContext, { status ->
                    if (status == TextToSpeech.SUCCESS && instance != null) {
                        engine = instance
                        d.complete(instance!!)
                    } else {
                        synchronized(initLock) { ready = null }
                        runCatching { instance?.shutdown() }
                        d.completeExceptionally(TtsException("System TTS engine failed to initialize"))
                    }
                }, choice.ifEmpty { null })
            }
        }
        return withTimeout(10_000L) { deferred.await() }
    }

    /** Returns installed offline/online system voices sorted by locale and name. */
    suspend fun listVoices(app: String = ""): List<SystemTtsVoiceOption> = withContext(Dispatchers.Default) {
        runCatching {
            val tts = obtain(app)
            tts.voices.orEmpty()
                .filter { !it.isNetworkConnectionRequired || it.quality >= Voice.QUALITY_NORMAL }
                .sortedWith(compareBy<Voice>({ it.locale.toLanguageTag() }, { it.name }))
                .map { voice ->
                    val localeLabel = voice.locale.getDisplayName(Locale.getDefault())
                    val suffix = if (voice.isNetworkConnectionRequired) " · Online" else ""
                    SystemTtsVoiceOption(
                        id = voice.name,
                        label = "$localeLabel (${voice.name})$suffix",
                    )
                }
        }.getOrDefault(emptyList())
    }

    suspend fun speak(
        config: TextToSpeechConfig,
        chunks: List<String>,
        aborted: AtomicBoolean,
        onFirstAudio: () -> Unit,
        onPart: () -> Unit = {},
    ) {
        val all = Channel<String>(Channel.UNLIMITED)
        chunks.forEach { all.trySend(it) }
        all.close()
        speak(config, all, aborted, onFirstAudio, onPart = onPart, waiting = Int.MAX_VALUE)
    }

    /**
     * Speaks what comes from [chunks]. Up to [waiting] parts are queued behind the one that is heard, so Android can make the next
     * one in time, and a change of [volume] still arrives soon.
     */
    suspend fun speak(
        config: TextToSpeechConfig,
        chunks: ReceiveChannel<String>,
        aborted: AtomicBoolean,
        onFirstAudio: () -> Unit,
        communicationMode: Boolean = false,
        volume: () -> Float = { 1.0f },
        onPart: () -> Unit = {},
        waiting: Int = 1,
    ) {
        val first = chunks.receiveCatching().getOrNull() ?: return
        if (aborted.get()) return
        val tts = obtain(config.model)
        tts.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(
                    if (communicationMode) AudioAttributes.USAGE_VOICE_COMMUNICATION
                    else AudioAttributes.USAGE_MEDIA
                )
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
        )
        tts.setSpeechRate(config.speed.coerceIn(0.5f, 2.0f))
        applyVoiceOrLanguage(tts, config)
        val started = AtomicBoolean(false)
        val open = MutableStateFlow(emptySet<String>())
        val ended = CompletableDeferred<Unit>()
        fun fail(id: String?, message: String) {
            if (id !in open.value) return
            runCatching { tts.stop() }
            if (aborted.get()) ended.complete(Unit) else ended.completeExceptionally(TtsException(message))
        }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) {
                if (id !in open.value) return
                if (started.compareAndSet(false, true)) onFirstAudio()
                onPart()
            }

            override fun onDone(id: String?) {
                if (id != null) open.update { it - id }
            }

            @Deprecated("Deprecated in Android API")
            override fun onError(id: String?) = fail(id, "System TTS synthesis error")

            override fun onError(id: String?, errorCode: Int) = fail(id, "System TTS error ($errorCode)")

            override fun onStop(id: String?, interrupted: Boolean) {
                if (id in open.value) ended.complete(Unit)
            }
        })
        /** False if the voice has ended before. */
        suspend fun until(most: Int): Boolean = coroutineScope {
            val room = async { open.first { it.size <= most } }
            select {
                ended.onAwait { room.cancel(); false }
                room.onAwait { true }
            }
        }
        var finished = false
        try {
            var chunk: String? = first
            var mode = TextToSpeech.QUEUE_FLUSH
            while (chunk != null && !aborted.get()) {
                val id = UUID.randomUUID().toString()
                open.update { it + id }
                val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, volume().coerceIn(0f, 1f)) }
                if (tts.speak(chunk, mode, params, id) != TextToSpeech.SUCCESS) throw TtsException("System TTS rejected speech request")
                mode = TextToSpeech.QUEUE_ADD
                if (!until(waiting)) return
                chunk = chunks.receiveCatching().getOrNull()
            }
            finished = !aborted.get() && until(0)
        } finally {
            if (!finished) runCatching { tts.stop() }
        }
    }

    /** Writes [text] into [file] as a WAV file instead of saying it aloud. */
    suspend fun write(config: TextToSpeechConfig, text: String, file: java.io.File) {
        val tts = obtain(config.model)
        tts.setSpeechRate(config.speed.coerceIn(0.5f, 2.0f))
        applyVoiceOrLanguage(tts, config)
        val mine = UUID.randomUUID().toString()
        val ended = CompletableDeferred<Unit>()
        fun fail(id: String?) { if (id == mine) ended.completeExceptionally(TtsException("System TTS synthesis error")) }
        tts.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(id: String?) = Unit
            override fun onDone(id: String?) { if (id == mine) ended.complete(Unit) }
            @Deprecated("Deprecated in Android API")
            override fun onError(id: String?) = fail(id)
            override fun onError(id: String?, errorCode: Int) = fail(id)
            override fun onStop(id: String?, interrupted: Boolean) = fail(id)
        })
        if (tts.synthesizeToFile(text, Bundle(), file, mine) != TextToSpeech.SUCCESS) throw TtsException("System TTS rejected speech request")
        ended.await()
    }

    private fun applyVoiceOrLanguage(tts: TextToSpeech, config: TextToSpeechConfig) {
        if (config.voice.isNotBlank()) {
            val matched = tts.voices.orEmpty().firstOrNull { it.name == config.voice }
            if (matched != null) {
                tts.voice = matched
                return
            }
        }
        if (config.language.isNotBlank()) {
            val tag = SpeechLanguages.androidTag(config.language)
            if (tag.isNotBlank()) {
                tts.language = Locale.forLanguageTag(tag)
            }
        }
    }

    fun stop() {
        runCatching { engine?.stop() }
    }

    fun shutdown() {
        synchronized(initLock) {
            runCatching { engine?.stop() }
            runCatching { engine?.shutdown() }
            engine = null
            ready = null
        }
    }
}
