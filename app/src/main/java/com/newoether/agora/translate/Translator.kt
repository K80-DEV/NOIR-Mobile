package com.newoether.agora.translate

import android.content.SharedPreferences
import androidx.core.content.edit
import com.newoether.agora.speech.SpeechAudioFormat
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

internal data class TranslatorOptions(
    val a: String = "en",
    /** Empty: found out from what is said. */
    val b: String = "",
    /** Typed text and messages are translated into this one. Empty: the same as [a]. */
    val into: String = "",
    /** Ids of a recognizer, a chat model and a synthesizer. Null is the usual one. */
    val ear: String? = null,
    val model: String? = null,
    val voice: String? = null,
    val aloud: Boolean = true,
    /** The upper half is turned around for somebody opposite. */
    val opposite: Boolean = false,
    val pauseMs: Int = 800,
    /** Goes on listening while the translation is spoken. Only sensible with earphones. */
    val listenOver: Boolean = false,
)

internal class TranslatorOptionsStore(private val prefs: SharedPreferences, phoneLanguage: String) {
    private val state = MutableStateFlow(TranslatorOptions(
        a = prefs.getString("a", null) ?: phoneLanguage.takeIf { it in Interpreter.languages } ?: "en", b = prefs.getString("b", null).orEmpty(), into = prefs.getString("into", null).orEmpty(),
        ear = prefs.getString("ear", null), model = prefs.getString("model", null), voice = prefs.getString("voice", null),
        aloud = prefs.getBoolean("aloud", true), opposite = prefs.getBoolean("opposite", false),
        pauseMs = prefs.getInt("pause", 800).coerceIn(300, 3_000), listenOver = prefs.getBoolean("over", false),
    ))
    val options: StateFlow<TranslatorOptions> = state.asStateFlow()

    fun change(how: (TranslatorOptions) -> TranslatorOptions) {
        state.update(how)
        val now = state.value
        prefs.edit {
            putString("a", now.a); putString("b", now.b); putString("into", now.into); putString("ear", now.ear); putString("model", now.model); putString("voice", now.voice)
            putBoolean("aloud", now.aloud); putBoolean("opposite", now.opposite); putInt("pause", now.pauseMs); putBoolean("over", now.listenOver)
        }
    }
}

internal enum class Doing { NOTHING, LISTENING, WRITING, TRANSLATING, SPEAKING }

internal data class Talk(
    /** The microphone is on until the user stops it. */
    val open: Boolean = false,
    /** Whose button is held. */
    val held: Side? = null,
    val doing: Doing = Doing.NOTHING,
    val level: Float = 0f,
    val said: List<Said> = emptyList(),
    /** The language that was found out for the other person. */
    val found: String = "",
    val problem: String? = null,
)

/** What the translator uses from the rest of the app. */
internal interface TranslatorWork {
    /** Starts the microphone. What it returns stops it. */
    fun listen(onSound: (FloatArray) -> Unit, onLevel: (Float) -> Unit, onLost: () -> Unit): () -> Unit
    fun sentences(pauseMs: Int): Sentences
    /** [language] is empty if nobody knows it yet. */
    suspend fun hear(sound: FloatArray, language: String): String
    suspend fun ask(rules: String, question: String): String
    /** Returns when it was spoken to the end or [hush] was called. */
    suspend fun say(text: String, language: String)
    fun hush()
}

/** Hears a sentence, translates it and says it, one after the other. Keeps the talk only in memory. */
internal class Translator(private val scope: CoroutineScope, private val options: StateFlow<TranslatorOptions>, private val work: TranslatorWork, private val noAnswer: () -> String) {
    private class Piece(val sound: FloatArray, val side: Side?)

    private val state = MutableStateFlow(Talk())
    val talk: StateFlow<Talk> = state.asStateFlow()
    private val pieces = Channel<Piece>(Channel.UNLIMITED)
    private val speaking = AtomicBoolean()
    private val lock = Any()
    private var stopMicrophone: (() -> Unit)? = null
    private var sentences: Sentences? = null
    private var hold: ArrayList<FloatArray>? = null
    private var count = 0
    private val worker: Job = scope.launch { for (piece in pieces) one(piece) }

    fun start() = open { state.update { it.copy(open = true) } }

    fun hold(side: Side) {
        work.hush()
        open { synchronized(lock) { hold = ArrayList(); sentences?.forget() }; state.update { it.copy(held = side) } }
    }

    fun release() {
        val side = state.value.held ?: return
        val sound = synchronized(lock) { hold.also { hold = null } }.orEmpty().joined()
        state.update { it.copy(held = null) }
        if (sound.size >= SHORTEST) pieces.trySend(Piece(sound, side))
        if (!state.value.open) closeMicrophone()
    }

    fun stop() {
        val rest = synchronized(lock) { if (hold == null) sentences?.rest() else null }.orEmpty()
        state.update { it.copy(open = false, held = null) }
        closeMicrophone()
        rest.forEach { pieces.trySend(Piece(it, null)) }
    }

    /** Nobody looks at it anymore. */
    fun leave() {
        synchronized(lock) { sentences?.forget() }
        stop()
        while (pieces.tryReceive().isSuccess) { /* thrown away */ }
        work.hush()
    }

    fun clear() = state.update { it.copy(said = emptyList(), found = "", problem = null) }
    fun forgetFound() = state.update { it.copy(found = "") }
    fun problem(text: String?) = state.update { it.copy(problem = text) }

    fun again(said: Said) { scope.launch { speak(said) } }
    fun hush() = work.hush()

    /** Reads a text aloud. A second time stops it. */
    fun read(text: String, language: String) {
        if (speaking.get()) return hush()
        scope.launch { say(text, language) }
    }

    private fun open(then: () -> Unit) {
        problem(null)
        if (options.value.a == options.value.b) return
        try {
            if (stopMicrophone == null) {
                synchronized(lock) { sentences = work.sentences(options.value.pauseMs) }
                stopMicrophone = work.listen(::sound, { level -> state.update { it.copy(level = level) } }, ::lost)
            }
            then()
            state.update { if (it.doing == Doing.NOTHING) it.copy(doing = Doing.LISTENING) else it }
        } catch (e: Exception) {
            DebugLog.w(TAG, "No microphone", e)
            closeMicrophone()
            state.update { it.copy(open = false, held = null, problem = e.message ?: e.javaClass.simpleName) }
        }
    }

    private fun lost() { scope.launch { closeMicrophone(); state.update { it.copy(open = false, held = null) } } }

    /** On the thread that records. */
    private fun sound(samples: FloatArray) {
        val done = synchronized(lock) {
            hold?.let { it += samples; return }
            // Otherwise it would translate itself.
            if (speaking.get() && !options.value.listenOver) { sentences?.forget(); return }
            if (state.value.open) sentences?.add(samples).orEmpty() else emptyList()
        }
        done.forEach { if (it.size >= SHORTEST) pieces.trySend(Piece(it, null)) }
    }

    private fun closeMicrophone() {
        val stop = stopMicrophone
        stopMicrophone = null
        stop?.invoke()
        synchronized(lock) { hold = null; sentences?.close(); sentences = null }
        state.update { it.copy(level = 0f, doing = if (it.doing == Doing.LISTENING) Doing.NOTHING else it.doing) }
    }

    private suspend fun one(piece: Piece) {
        try {
            val chosen = options.value
            val b = chosen.b.ifEmpty { state.value.found }
            doing(Doing.WRITING)
            val text = work.hear(piece.sound, when (piece.side) { Side.A -> chosen.a; Side.B -> b; null -> "" }).trim()
            if (text.none(Char::isLetterOrDigit)) return
            doing(Doing.TRANSLATING)
            val answer = Interpreter.read(work.ask(Interpreter.rules(chosen.a, b, piece.side), Interpreter.question(text, state.value.said)), chosen.a, b, piece.side)
            if (answer == null) return problem(noAnswer())
            val found = if (chosen.b.isEmpty() && answer.from == Side.B && answer.language != chosen.a && answer.language in Interpreter.languages) answer.language else state.value.found
            val said = Said(++count, answer.from, text, answer.text, answer.language, if (answer.from == Side.A) chosen.b.ifEmpty { found } else chosen.a)
            state.update { it.copy(said = (it.said + said).takeLast(200), found = found, problem = null) }
            if (chosen.aloud) speak(said)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.w(TAG, "A sentence was not translated", e)
            problem(e.message ?: e.javaClass.simpleName)
        } finally {
            doing(null)
        }
    }

    private suspend fun speak(said: Said) {
        if (said.translation.isNotBlank()) say(said.translation, said.to)
    }

    private suspend fun say(text: String, language: String) {
        speaking.set(true)
        doing(Doing.SPEAKING)
        try { work.say(text, language) } finally { speaking.set(false); doing(null) }
    }

    private fun doing(what: Doing?) = state.update { it.copy(doing = what ?: if (it.open || it.held != null) Doing.LISTENING else Doing.NOTHING) }

    fun close() { leave(); worker.cancel() }

    private companion object {
        const val TAG = "Translator"
        const val SHORTEST = SpeechAudioFormat.SAMPLE_RATE * 3 / 10
        fun List<FloatArray>.joined(): FloatArray {
            val all = FloatArray(sumOf { it.size })
            var at = 0
            for (part in this) { part.copyInto(all, at); at += part.size }
            return all
        }
    }
}
