package com.newoether.agora.ears

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.annotation.StringRes
import com.newoether.agora.ActivityLanguage
import com.newoether.agora.R
import com.newoether.agora.applock.AppLock
import com.newoether.agora.assistant.AssistantChat
import com.newoether.agora.assistant.AssistantOption
import com.newoether.agora.assistant.NoirAssistantService
import com.newoether.agora.data.AgentName
import com.newoether.agora.data.SpeechEngineType
import com.newoether.agora.data.SpeechRecognitionConfig
import com.newoether.agora.data.dataStore
import com.newoether.agora.data.shownAgentName
import com.newoether.agora.di.AppContainer
import com.newoether.agora.meeting.MeetingText
import com.newoether.agora.speech.LocalSpeechModels
import com.newoether.agora.speech.SpeechRecognitionException
import com.newoether.agora.speech.VoiceCallService
import com.newoether.agora.speech.floatSamplesToPcm16
import com.newoether.agora.translate.VadSentences
import com.newoether.agora.util.DebugLog
import com.newoether.agora.util.appLanguageResources
import com.newoether.agora.viewmodel.VoiceChatPhase
import com.newoether.agora.viewmodel.transcribeVoiceUtterance
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class EarsState(
    val phase: Phase = Phase.OFF,
    /** Elapsed time at which it ends, or 0. */
    val until: Long = 0,
    @StringRes val problem: Int? = null,
    val ears: Boolean = true,
    /** The camera may be used. It is only on while it takes a picture or a video. */
    val eyes: Boolean = false,
    val recording: Boolean = false,
    /** Everything that is said is written down. */
    val notes: Boolean = false,
    /** A fingerprint counts until listening ends. */
    val trusted: Boolean = false,
    /** The Bluetooth device that started it. */
    val car: String? = null,
) {
    enum class Phase { OFF, LISTENING, ANSWERING, PAUSED }

    val on: Boolean get() = phase != Phase.OFF
}

/**
 * Waits for the name of the assistant. Nothing that is said before the name is stored, written down with a service or sent.
 * After the name, the voice chat of the assistant takes over, with the voice, the recognition and the model the user set for it.
 */
internal class Ears(private val container: AppContainer, private val context: Context, private val scope: CoroutineScope) {
    val preferences = EarsPreferences(context.dataStore, scope)
    val camera: Eyes = EarsCamera(context)
    private val recorder = EarsRecorder({ container.meetings }, camera, scope) { notes -> _state.update { if (notes) it.copy(notes = false) else it.copy(recording = false) } }

    /** What was written down last. */
    private var written: String? = null

    /** How many deleted recordings can come back. */
    val bin: StateFlow<Int> get() = container.meetings.files.thrownAway

    fun bringBack() { scope.launch { order(Order.BACK) } }

    /** What was asked for in a conversation and has to wait for its end, because that has the microphone. */
    private var next: Order? = null

    /** The conversation that goes on was started on a locked phone. */
    private var fromLocked = false
    private var trustedUntil = 0L
    private var leaving: Job? = null
    /** The device that is connected now. */
    private var offered: String? = null
    private val speech get() = container.chatRuntime.speechInput
    private val _state = MutableStateFlow(EarsState())
    val state: StateFlow<EarsState> = _state.asStateFlow()
    private var work: Job? = null

    /** Open the whole time while it listens: opening it takes a moment in which a name would be missed. */
    private var microphone: EarsSound? = null
    private fun deaf() { microphone?.close(); microphone = null }

    val recognition get() = speech.settings

    val name: String get() = AgentName.current ?: "Noir"
    private val folder get() = speech.localModels.directory(LocalSpeechModels.ears)

    private fun allowed(permission: String = Manifest.permission.RECORD_AUDIO) = context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /** Why it cannot start, as text for the user, or null. */
    @StringRes
    fun obstacle(ears: Boolean = true, eyes: Boolean = false, notes: Boolean = false): Int? {
        if (eyes && !allowed(Manifest.permission.CAMERA)) return R.string.ears_need_camera
        if (!ears) return null
        val settings = preferences.settings.value
        val small = settings.model.isEmpty()
        return when {
            !allowed() -> R.string.ears_need_microphone
            small && !speech.localModels.isInstalled(LocalSpeechModels.ears) -> R.string.ears_need_model
            !small && LocalSpeechModels.byId(settings.model)?.let(speech.localModels::isInstalled) != true -> R.string.ears_need_model
            online(speech.settings.value.active)?.let(preferences::agrees) == false -> R.string.ears_need_online
            small && ways(settings).isEmpty() -> R.string.ears_need_teaching
            notes && !container.meetings.ready(writer()) -> R.string.ears_need_writer
            notes && online(writer())?.let { preferences.agrees(everything(it)) } == false -> R.string.ears_need_online
            else -> null
        }
    }

    /** What writes along: the same as in the meetings. */
    fun writer(): SpeechRecognitionConfig? = container.meetings.recognizer()

    private fun taught(settings: EarsSettings) = settings.taught.takeIf { it.name == name } ?: Taught()

    private fun ways(settings: EarsSettings): List<String> =
        (runCatching { NameSpotter.sounds(folder, name) }.getOrDefault(emptyList()) + taught(settings).pieces).distinct()

    /** Android allows this only while something of NOIR is on the screen, or if NOIR is the assistant. Returns what stands in the way, or null. */
    @StringRes
    fun start(minutes: Int? = null, ears: Boolean = true, eyes: Boolean = false, notes: Boolean = false, car: String? = null): Int? {
        obstacle(ears, eyes, notes)?.let { return it }
        val long = minutes ?: preferences.settings.value.minutes
        // Changing what it does must not give a limit to what has none, such as in the car.
        val until = if (long == 0 || minutes == null && _state.value.run { on && until == 0L }) 0 else SystemClock.elapsedRealtime() + long * 60_000L
        if (_state.value.on) { _state.update { it.copy(until = until, ears = ears, eyes = eyes, notes = ears && notes, problem = null) }; return null }
        _state.value = EarsState(EarsState.Phase.LISTENING, until, ears = ears, eyes = eyes, notes = ears && notes, car = car)
        if (!EarsService.start(context)) { stop(R.string.ears_refused); return R.string.ears_refused }
        work = scope.launch {
            try {
                run()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Throwable) {
                DebugLog.w(TAG, "Listening ended", failure)
                stop(R.string.ears_failed)
            }
        }
        return null
    }

    /** A recording is always saved. */
    fun stop(@StringRes problem: Int? = null) {
        if (!_state.value.on) return
        val car = _state.value.car
        _state.value = EarsState(problem = problem)
        next = null
        fromLocked = false
        trustedUntil = 0
        if (recorder.on || recorder.writing) scope.launch { recorder.end(keep = true) }
        work?.cancel()
        work = null
        if (problem == R.string.ears_refused && car != null) EarsCar.offer(context, name)
    }

    /** "Lock it up": it ends, and NOIR asks for the fingerprint again if the user has set that. */
    fun lockUp() {
        stop()
        AppLock.get(context).close()
    }

    /** Android would not let the camera be used. The ears can go on. */
    fun blinded() = _state.update { it.copy(eyes = false, problem = R.string.ears_refused) }

    // Trust

    /** The user has just used the fingerprint or the PIN of the phone. */
    fun trust() {
        if (!_state.value.on) return
        trustedUntil = SystemClock.elapsedRealtime() + TRUST_MS
        _state.update { it.copy(trusted = true) }
    }

    private val trusted: Boolean get() = (SystemClock.elapsedRealtime() < trustedUntil).also { now -> if (!now && _state.value.trusted) _state.update { it.copy(trusted = false) } }

    private fun phoneLocked() = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked

    /** What the AI may not do in this conversation, as an answer for it, or null. */
    fun refuses(conversationId: String?, need: ToolNeed): String? {
        if (!fromLocked || need == ToolNeed.NOTHING || !phoneLocked() || conversationId != container.assistantChat.conversationId) return null
        if (need == ToolNeed.TRUST && trusted) return null
        return "Error: the phone is locked and you were called by voice, which anyone nearby can do. The user has to unlock the phone for this. Tell them so in a few words."
    }

    // Bluetooth

    /** Android may have started NOIR only for this. Without the stored settings it would listen for the wrong name. */
    private suspend fun loaded(): EarsSettings? = withTimeoutOrNull(LOAD_MS) {
        val stored = container.settingsManager.shownAgentName.first()
        while (AgentName.current != stored) delay(20)
        speech.loaded()
        preferences.settings.first { it.loaded }
    }

    /** A Bluetooth device connected. */
    suspend fun arrived(address: String) {
        val settings = loaded() ?: return
        if (address !in settings.cars) return
        offered = address
        if (_state.value.on) {
            // Back again, or another one came before the time was over, and now it depends on that one.
            if (leaving?.isActive == true) { leaving?.cancel(); _state.update { it.copy(car = address) } }
            return
        }
        // Older Androids do not refuse. They would just give silence.
        if (Build.VERSION.SDK_INT in 30..33 && !NoirAssistantService.isChosen(context)) return EarsCar.offer(context, name)
        start(minutes = 0, car = address)?.let { problem -> if (problem != R.string.ears_refused) EarsCar.offer(context, name, problem) }
    }

    /** The user tapped on the notification for the car. */
    suspend fun began(): Boolean {
        val settings = loaded() ?: return false
        val address = offered?.takeIf { it in settings.cars }
        val problem = start(minutes = if (address == null) null else 0, car = address)
        if (problem != null) EarsCar.offer(context, name, problem)
        return problem == null
    }

    /** It is gone. Some connect again after a moment. */
    fun left(address: String) {
        EarsCar.withdraw(context)
        if (offered == address) offered = null
        if (_state.value.car != address) return
        leaving?.cancel()
        leaving = scope.launch { delay(LEFT_MS); if (_state.value.car == address) stop() }
    }

    // Orders

    /** Something said in the conversation after the name. True if it was for the ears and not for the AI. */
    fun takes(said: String): Boolean {
        if (!_state.value.on) return false
        val order = Order.of(EarsWords.afterName(said, names()) ?: said) ?: return false
        if (order == Order.LOCK) { lockUp(); return true }
        if (order == Order.SAVE || order == Order.DELETE || order == Order.BACK && container.meetings.files.thrownAway.value == 0) return false
        next = order
        return true
    }

    /** The AI's tools. Returns what stands in the way, or null. */
    @StringRes
    suspend fun order(order: Order): Int? {
        when (order) {
            Order.LOCK -> lockUp()
            Order.RECORD -> {
                if (!_state.value.on) start()?.let { return it }
                next = Order.RECORD
            }
            Order.SAVE, Order.DELETE -> {
                if (!recorder.on) return R.string.ears_no_recording
                recorder.end(order == Order.SAVE)
                _state.update { it.copy(recording = false) }
            }
            Order.BACK -> container.meetings.files.bringBack() ?: return R.string.ears_no_recording
            Order.STANDBY, Order.EARS, Order.EYES, Order.BOTH ->
                return start(ears = order != Order.EYES, eyes = order == Order.EYES || order == Order.BOTH, notes = order == Order.EARS || order == Order.BOTH)
        }
        return null
    }

    /** Does it, and says what came of it. */
    private suspend fun carryOut(order: Order) {
        deaf()
        recorder.hold(true)
        when (order) {
            Order.LOCK -> lockUp()
            Order.RECORD -> {
                if (recorder.on) return
                val now = _state.value
                // People nearby have to hear it before it begins.
                if (now.ears) say(R.string.ears_say_recording)
                try {
                    recorder.begin(sound = now.ears, video = now.eyes)
                    _state.update { it.copy(recording = recorder.on) }
                } catch (full: EarsRecorder.NoRoom) {
                    report(R.string.ears_no_room)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: Exception) {
                    DebugLog.w(TAG, "The recording did not start", failure)
                    report(R.string.ears_record_failed)
                }
            }
            else -> {
                val problem = order(order)
                if (problem != null) return report(problem)
                when (order) {
                    Order.SAVE -> say(R.string.ears_say_saved)
                    Order.DELETE -> say(R.string.ears_say_deleted)
                    Order.BACK -> say(R.string.ears_say_back)
                    Order.STANDBY -> say(R.string.ears_say_standby)
                    Order.EARS -> say(R.string.ears_say_ears)
                    Order.BOTH -> say(R.string.ears_say_eyes)
                    Order.EYES -> say(R.string.ears_say_only_eyes)
                    else -> Unit
                }
            }
        }
    }

    private suspend fun report(@StringRes problem: Int) {
        _state.update { it.copy(problem = problem) }
        if (_state.value.ears) say(problem)
    }

    /** Aloud, with the voice of the voice chat, and without listening. */
    private suspend fun say(@StringRes text: Int) {
        val chat = container.assistantChat
        deaf()
        if (!canTalk(chat)) return
        try {
            chat.talk()
            if (until(READY_MS) { chat.voice.phase == VoiceChatPhase.LISTENING }) speak(chat, text)
        } finally {
            chat.hangUp()
        }
        handOver()
    }

    /** After a start of NOIR it takes a moment until this is known. */
    private suspend fun canTalk(chat: AssistantChat) = until(3_000) { chat.canTalk }

    /** The conversation gives the microphone back. If that takes longer, [run] tries again. */
    private suspend fun handOver() {
        until(3_000) { !VoiceCallService.isCallActive }
        delay(100)
    }

    private suspend fun speak(chat: AssistantChat, @StringRes text: Int) {
        chat.toggleMute()
        chat.speak(context.appLanguageResources(ActivityLanguage.readPersisted(context)).getString(text, name))
        // Some voices need a while to begin, others are done within a second.
        if (until(VOICE_MS) { chat.voice.phase == VoiceChatPhase.AI_SPEAKING }) until(20_000) { chat.voice.phase != VoiceChatPhase.AI_SPEAKING }
    }

    private fun names(): List<String> = listOf(name) + taught(preferences.settings.value).texts

    private suspend fun run() {
        val battery = EarsBattery(SystemClock::elapsedRealtime, ::reading)
        var share = 0
        var tries = 0
        // Made ready now, so that the first answer does not have to wait for it.
        container.assistantChat
        try {
            while (_state.value.on) {
                if (!_state.value.ears) {
                    writeAlong()
                    if (goesOn(battery) && !busyElsewhere()) nextOrder()
                    delay(500)
                    continue
                }
                obstacle()?.let { return stop(it) }
                val made = listensFor()
                withEars { ears ->
                    while (_state.value.on && _state.value.ears && listensFor() == made) {
                        // First of all: a voice chat in the background keeps its microphone only while this goes on.
                        if (busyElsewhere()) {
                            deaf()
                            recorder.hold(true)
                            phase(EarsState.Phase.PAUSED)
                            delay(250)
                            continue
                        }
                        if (!goesOn(battery)) return@withEars
                        if (tries == 0) phase(EarsState.Phase.LISTENING)
                        if (nextOrder()) continue
                        writeAlong()
                        val said = try {
                            withContext(Dispatchers.IO) { listen(ears) }
                        } catch (gone: SpeechRecognitionException) {
                            // Another app has it, or a headset or a car came or went. That passes.
                            deaf()
                            if (++tries > TRIES) throw gone
                            phase(EarsState.Phase.PAUSED)
                            delay((tries * 500L).coerceAtMost(5_000))
                            continue
                        }
                        tries = 0
                        share = if (ears.heard == 0L) 0 else (ears.checked * 100 / ears.heard).toInt()
                        if (said != null) { deaf(); answer(said) }
                    }
                }
            }
        } finally {
            deaf()
            battery.result(share)?.let(preferences::used)
        }
    }

    /** If this changes, the model has to be made anew. */
    private fun listensFor() = preferences.settings.value.let { listOf(name, it.model, it.strictness, taught(it)) }

    /** Begins, goes on or ends to write along, whatever is wanted now. During a recording it waits, because that is written down too. */
    private suspend fun writeAlong() {
        val wanted = _state.value.on && _state.value.notes
        if (!wanted && recorder.writing) recorder.end(keep = true)
        if (recorder.full()) {
            recorder.end(keep = true)
            _state.update { it.copy(notes = false) }
            return report(R.string.ears_no_room)
        }
        if (recorder.on || wanted && recorder.writing) return recorder.hold(false)
        if (!wanted) return
        deaf()
        try {
            written = recorder.write()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            DebugLog.w(TAG, "Could not write along", failure)
            _state.update { it.copy(notes = false) }
            report(if (failure is EarsRecorder.NoRoom) R.string.ears_no_room else R.string.ears_record_failed)
        }
    }

    /** What was said around the user, or null if nothing was written down. The newest part comes last. */
    suspend fun heard(most: Int): String? {
        val meetings = container.meetings
        val id = written ?: return null
        if (recorder.writing) {
            // While it is paused, the last words are written down too.
            recorder.hold(true)
            val now = meetings.recording.value?.ms ?: 0
            withTimeoutOrNull(CATCH_UP_MS) { while ((withContext(Dispatchers.IO) { meetings.files.progress(id) }.live ?: 0) < now - 300) delay(200) }
        }
        val meeting = meetings.files.find(id) ?: return null
        return MeetingText(meeting) { "Speaker $it" }.plain().trim().takeLast(most).ifEmpty { null }
    }

    private suspend fun nextOrder(): Boolean {
        val order = next ?: return false
        next = null
        carryOut(order)
        return true
    }

    /** Looks at the clock and the battery. A recording may take longer than the time to listen. */
    private fun goesOn(battery: EarsBattery): Boolean {
        val end = _state.value.until
        val now = SystemClock.elapsedRealtime()
        if (end != 0L && now >= if (recorder.on) end + LONGEST_RECORDING_MS else end) { stop(); return false }
        battery.look()?.let { if (!it.charging && it.percent <= LOW) { stop(R.string.ears_low_battery); return false } }
        return _state.value.on
    }

    private suspend fun withEars(use: suspend (EarsListening) -> Unit) {
        val settings = preferences.settings.value
        val spotter = withContext(Dispatchers.IO) {
            if (settings.model.isEmpty()) NameSpotter(folder, context.cacheDir, ways(settings), settings.strictness)
            else TextSpotter(names()) { samples -> runBlocking { speech.localEngine.transcribe(big(settings.model), samples) } }
        }
        val voice = try { SileroSense(context) } catch (failure: Throwable) { spotter.close(); throw failure }
        try {
            use(EarsListening(voice, spotter))
        } finally {
            spotter.close()
            voice.close()
        }
    }

    private fun big(id: String) = SpeechRecognitionConfig(name = id, type = SpeechEngineType.LOCAL, presetId = id)

    /** Returns what was said with the name, or null to look at the clock, the battery and other apps again. */
    private fun listen(ears: EarsListening): Said? {
        val beside = recorder.withSound && container.meetings.recording.value?.paused == false
        val microphone = microphone?.takeIf { it is EarsBeside == beside } ?: run {
            deaf()
            ears.forget()
            (if (beside) EarsBeside() else EarsMicrophone()).also { microphone = it }
        }
        var steps = 0
        var felt = false
        var guess: Deferred<String?>? = null
        // Never in the middle of a sentence.
        while (steps++ < STEPS || !ears.waiting) {
            if (!_state.value.on || !_state.value.ears || next != null || busyElsewhere()) return null
            ears.add(microphone.next() ?: return null)?.let { return Said(it, guess.takeIf { ears.settled }) }
            if (ears.taking && !felt) { felt = true; if (!recorder.on) tick() }
            // Written down while it waits for the end of the sentence. A service is only asked once.
            if (speech.settings.value.active?.type == SpeechEngineType.LOCAL) ears.soFar()?.let { samples -> guess = scope.async { write(samples) } }
        }
        return null
    }

    /** [text] is already being written down, or null. */
    private class Said(val samples: FloatArray, val text: Deferred<String?>?)

    /** The user feels that the name was heard. */
    private fun tick() {
        runCatching { context.getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(TICK_MS, VibrationEffect.DEFAULT_AMPLITUDE)) }
    }

    private fun busyElsewhere(): Boolean = VoiceCallService.isCallActive || MeetingsNow.recording && !recorder.withSound ||
        context.getSystemService(AudioManager::class.java).mode.let { it == AudioManager.MODE_IN_CALL || it == AudioManager.MODE_RINGTONE || it == AudioManager.MODE_IN_COMMUNICATION }

    private fun phase(next: EarsState.Phase) {
        if (_state.value.on) _state.value = _state.value.copy(phase = next)
    }

    private suspend fun write(samples: FloatArray): String? {
        val config = speech.settings.value.active?.takeIf { it.type != SpeechEngineType.SYSTEM } ?: return null
        // The user may have chosen another one while NOIR listens.
        if (online(config)?.let(preferences::agrees) == false) { stop(R.string.ears_need_online); return null }
        return runCatching { transcribeVoiceUtterance(config, speech, floatSamplesToPcm16(samples), samples) }
            .onFailure { if (it is CancellationException) throw it else DebugLog.w(TAG, "Could not write down what was said", it) }.getOrNull()
    }

    private suspend fun answer(said: Said) {
        phase(EarsState.Phase.ANSWERING)
        val text = said.text?.await() ?: write(said.samples)
        if (!_state.value.on) return
        var wish = ""
        if (text != null) {
            // A second look at the name: the small model alone is easier to fool.
            wish = EarsWords.afterName(text, names()) ?: if (preferences.settings.value.strictness == Strictness.EASY) text else return
            val order = Order.of(wish)
            if (order == Order.LOCK) return lockUp()
            // Anyone may stop a recording of themselves, but only the user may throw it away.
            if (recorder.on && order == Order.SAVE || recorder.on && order == Order.DELETE && mayAnswer()) return carryOut(order!!)
            if (recorder.on) return aside(wish)
            if (order != null && order != Order.SAVE && order != Order.DELETE && !(order == Order.BACK && container.meetings.files.thrownAway.value == 0) && mayAnswer()) return carryOut(order)
        }
        recorder.hold(true)
        // Without words nothing can be done, and a conversation would take the microphone from the recording.
        if (recorder.on) return
        val chat = container.assistantChat
        if (!canTalk(chat)) return stop(R.string.assistant_no_voice)
        val open = mayAnswer()
        if (open) prepare(chat)
        try {
            chat.talk()
            if (!until(READY_MS) { chat.voice.phase == VoiceChatPhase.LISTENING }) return
            when {
                !open -> { speak(chat, if (preferences.settings.value.locked == WhileLocked.ONCE) R.string.ears_unlock_once else R.string.ears_unlock) }
                // The tone of the voice chat says that it listens.
                wish.isBlank() -> converse(chat)
                else -> { chat.send(wish); converse(chat) }
            }
        } finally {
            chat.hangUp()
            if (open) { chat.lastUsedAt = SystemClock.elapsedRealtime(); chat.releaseModel() }
        }
        handOver()
    }

    /** During a recording the AI gets the wish as text. It can end the recording in any language, but does not talk into it. */
    private suspend fun aside(wish: String) {
        if (wish.isBlank() || !mayAnswer()) return
        val chat = container.assistantChat
        prepare(chat)
        chat.send(wish)
        chat.lastUsedAt = SystemClock.elapsedRealtime()
    }

    /** The same rules as in the assistant's panel. */
    private fun prepare(chat: AssistantChat) {
        val options = container.assistantPreferences.settings.value
        val last = chat.lastUsedAt
        chat.screen.set(null)
        if (!chat.working && (last == null || SystemClock.elapsedRealtime() - last > KEEP_MS || AssistantOption.KEEP !in options)) chat.newChat()
        chat.useModel(options.model)
    }

    /** A voice is no key: anyone can say the name. So a locked phone answers only after a fingerprint, or if the user wants that. */
    internal fun mayAnswer(): Boolean {
        val locked = phoneLocked() && context.getSystemService(KeyguardManager::class.java).isDeviceSecure
        val lock = AppLock.get(context)
        val how = preferences.settings.value.locked
        val open = !locked && (lock.settings.value.assistantFree || !lock.locked) || how == WhileLocked.ALWAYS || how == WhileLocked.ONCE && trusted
        fromLocked = open && locked
        return open
    }

    /** Until nobody has said anything for a while. */
    private suspend fun converse(chat: AssistantChat) {
        var quiet = SystemClock.elapsedRealtime()
        while (_state.value.on && _state.value.ears && chat.voice.phase != VoiceChatPhase.IDLE) {
            delay(200)
            val now = SystemClock.elapsedRealtime()
            if (next != null) return
            if (chat.working || chat.voice.phase != VoiceChatPhase.LISTENING) quiet = now
            if (now - quiet > if (chat.question != null) QUESTION_MS else FOLLOW_UP_MS) return
        }
    }

    private suspend fun until(limit: Long, done: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + limit
        while (!done()) { if (SystemClock.elapsedRealtime() > end) return false; delay(50) }
        return true
    }

    private fun reading(): EarsBattery.Reading? {
        val battery = context.getSystemService(BatteryManager::class.java) ?: return null
        val percent = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 } ?: return null
        return EarsBattery.Reading(percent, battery.getLongProperty(BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER).takeIf { it > 0 }, battery.isCharging)
    }

    /** Listens to the name [TIMES] times. [heard] counts along. False if too little was heard. */
    suspend fun teach(heard: (Int) -> Unit): Boolean {
        stop()
        val name = name
        val said = withContext(Dispatchers.IO) {
            VadSentences(context, 400).use { sentences ->
                EarsMicrophone().use { microphone ->
                    val found = ArrayList<FloatArray>()
                    val end = SystemClock.elapsedRealtime() + TEACH_MS
                    while (found.size < TIMES && SystemClock.elapsedRealtime() < end) {
                        val new = sentences.add(microphone.next())
                        if (new.isNotEmpty()) { found += new; withContext(Dispatchers.Main) { heard(found.size) } }
                    }
                    found.take(TIMES)
                }
            }
        }
        if (said.size < TIMES) return false
        val pieces = if (!speech.localModels.isInstalled(LocalSpeechModels.ears)) emptyList() else withContext(Dispatchers.Default) { NameSpotter.hear(folder, said) }
        val big = preferences.settings.value.model
        val texts = said.mapNotNull { samples ->
            if (big.isEmpty()) write(samples) else runCatching { speech.localEngine.transcribe(big(big), samples) }.getOrNull()
        }
        val taught = lesson(name, pieces, texts)
        preferences.taught(taught)
        return taught.pieces.isNotEmpty() || taught.texts.isNotEmpty()
    }

    fun forgetTeaching() = preferences.taught(Taught())

    companion object {
        private const val TAG = "Ears"
        const val TIMES = 3
        /** Long enough for a day on the road, not for good. */
        private const val TRUST_MS = 8 * 3_600_000L
        private const val LOAD_MS = 5_000L
        private const val CATCH_UP_MS = 15_000L
        private const val LEFT_MS = 20_000L
        private const val LONGEST_RECORDING_MS = 4 * 3_600_000L
        private const val TEACH_MS = 25_000L
        private const val LOW = 15
        /** About half a minute. */
        private const val STEPS = 190
        private const val KEEP_MS = 10 * 60_000L
        /** About three minutes. */
        private const val TRIES = 40
        private const val TICK_MS = 30L
        private const val VOICE_MS = 8_000L
        private const val READY_MS = 12_000L
        private const val FOLLOW_UP_MS = 8_000L
        private const val QUESTION_MS = 30_000L

        /** The service that hears what is said after the name, or null if that stays on this phone. */
        internal fun online(config: SpeechRecognitionConfig?): String? = when (config?.type) {
            SpeechEngineType.CLOUD -> runCatching { java.net.URI(config.baseUrl).host }.getOrNull() ?: config.name
            // Google's and others decide for themselves whether they ask the internet.
            SpeechEngineType.SYSTEM -> "Android"
            else -> null
        }

        /** Hearing everything is more than hearing the sentences with the name, so the user agrees to it separately. */
        internal fun everything(service: String) = "all $service"

        /** One or two sounds would fit to almost everything, so it is left out. */
        internal fun lesson(name: String, pieces: List<String>, texts: List<String>) = Taught(
            name,
            pieces.filter { it.split(' ').size >= if (name.length <= 3) 2 else 3 }.distinct(),
            texts.map { it.trim().trimEnd('.', '!', '?', ',', '。', '！', '？') }
                .filter { it.count { c -> c.isLetterOrDigit() } >= 3 && it.length <= maxOf(12, name.length * 2) }.distinct(),
        )
    }
}

/** Whether a meeting is being recorded, without starting that part of the app. */
internal object MeetingsNow {
    @Volatile
    var recording = false

    /** Hears along. Called on the thread that records. */
    @Volatile
    var tap: ((ShortArray, Int) -> Unit)? = null
}

/** What a tool needs if the AI was called by voice on a locked phone. */
internal enum class ToolNeed { NOTHING, TRUST, UNLOCKED }
