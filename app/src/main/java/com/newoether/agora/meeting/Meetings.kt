package com.newoether.agora.meeting

import android.content.Context
import android.net.Uri
import androidx.core.content.edit
import com.newoether.agora.R
import com.newoether.agora.data.SpeechEngineType
import com.newoether.agora.data.SpeechRecognitionConfig
import com.newoether.agora.data.SpeechRecognitionSettings
import com.newoether.agora.service.WorkInProgress
import com.newoether.agora.speech.LocalSpeechEngine
import com.newoether.agora.speech.LocalSpeechModelStore
import com.newoether.agora.speech.LocalSpeechModels
import com.newoether.agora.speech.PcmSpeechRecorder
import com.newoether.agora.speech.SpeechRecognitionException
import com.newoether.agora.util.DebugLog
import com.newoether.agora.util.FileValidator
import java.io.File
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class Recording(val id: String, val ms: Long = 0, val paused: Boolean = false, val level: Float = 0f, val marks: Int = 0,
    /** Only the text is wanted: the assistant writes along. */
    val notes: Boolean = false,
)

internal data class MeetingOptions(
    /** The id of a recognizer from the settings for voice input. */
    val recognizer: String? = null,
    val voices: VoicesBy = VoicesBy.AUTO,
    /** Take noise out before the text is written. The recording itself stays as it is. */
    val clean: Boolean = false,
    val keepSound: Boolean = true,
    /** Write it down as soon as the recording ends. */
    val atOnce: Boolean = true,
    /** Write along while recording. */
    val live: Boolean = true,
    /** Learn words from corrections. */
    val learn: Boolean = true,
    val cleanup: Cleanup = Cleanup(),
    /** The user has read that everyone in the room has to agree. */
    val told: Boolean = false,
)

/** Records meetings and has them written down. Lives as long as the app, so no screen has to stay open. */
internal class Meetings(
    private val context: Context,
    private val scope: CoroutineScope,
    private val speech: StateFlow<SpeechRecognitionSettings>,
    val models: LocalSpeechModelStore,
    val engine: LocalSpeechEngine,
    private val wake: (Context) -> Unit = MeetingService::start,
) {
    val files = MeetingFiles(File(context.filesDir, FOLDER))
    val book = VoiceBook(File(context.noBackupFilesDir, "voices.sealed"))
    private val prefs = context.getSharedPreferences("meetings", Context.MODE_PRIVATE)

    private val mutableOptions = MutableStateFlow(MeetingOptions(
        prefs.getString("recognizer", null), VoicesBy.entries.find { it.name == prefs.getString("voices", null) } ?: VoicesBy.AUTO,
        prefs.getBoolean("clean", false), prefs.getBoolean("keep", true), prefs.getBoolean("at_once", true), prefs.getBoolean("live", true), prefs.getBoolean("learn", true),
        Cleanup(prefs.getInt("newest", 0), prefs.getInt("days", 0), prefs.getBoolean("texts", false)), prefs.getBoolean("told", false),
    ))
    val options: StateFlow<MeetingOptions> = mutableOptions.asStateFlow()

    private val mutableRecording = MutableStateFlow<Recording?>(null)
    val recording: StateFlow<Recording?> = mutableRecording.asStateFlow()

    /** What is being written down, and what waits for its turn. */
    private val mutableWorking = MutableStateFlow<Map<String, Working>>(emptyMap())
    val working: StateFlow<Map<String, Working>> = mutableWorking.asStateFlow()

    val busy: Boolean get() = recording.value != null || working.value.isNotEmpty()

    fun change(how: (MeetingOptions) -> MeetingOptions) {
        mutableOptions.update(how)
        val now = options.value
        prefs.edit {
            putString("recognizer", now.recognizer); putString("voices", now.voices.name)
            putBoolean("clean", now.clean); putBoolean("keep", now.keepSound); putBoolean("at_once", now.atOnce); putBoolean("told", now.told)
            putBoolean("live", now.live); putBoolean("learn", now.learn)
            putInt("newest", now.cleanup.newest); putInt("days", now.cleanup.days); putBoolean("texts", now.cleanup.texts)
        }
    }

    /** What writes meetings down now. Voice input of Android itself only listens to the microphone, so it is left out. */
    fun recognizer(options: MeetingOptions = this.options.value, settings: SpeechRecognitionSettings = speech.value): SpeechRecognitionConfig? =
        settings.configs.filter { it.type != SpeechEngineType.SYSTEM }.let { usable ->
            usable.find { it.id == options.recognizer } ?: settings.active?.takeIf { it in usable } ?: usable.firstOrNull()
        }

    fun ready(config: SpeechRecognitionConfig?): Boolean = when (config?.type) {
        SpeechEngineType.CLOUD -> config.baseUrl.isNotBlank()
        SpeechEngineType.LOCAL -> LocalSpeechModels.byId(config.presetId)?.let(models::isInstalled) == true
        else -> false
    }

    val canSeparate: Boolean get() = models.isInstalled(LocalSpeechModels.voices)

    // Words

    private val mutableWords = MutableStateFlow(runCatching { meetingJson.decodeFromString<List<Fix>>(prefs.getString("words", null)!!) }.getOrDefault(emptyList()))
    /** What the user corrected, newest last. */
    val words: StateFlow<List<Fix>> = mutableWords.asStateFlow()

    private fun words(how: (List<Fix>) -> List<Fix>) {
        mutableWords.update(how)
        prefs.edit { putString("words", meetingJson.encodeToString(words.value)) }
    }

    fun forgetWord(word: Fix) = words { it - word }

    private fun corrected(text: String) = if (options.value.learn) words.value.applyTo(text) else text

    /** Corrects one passage, and the same mistake in the rest of the text and in what comes later. */
    fun rewrite(id: String, start: Long, before: String, text: String) {
        val fixes = if (options.value.learn) fixesIn(before, text) else emptyList()
        if (fixes.isNotEmpty()) words { learned(it, fixes) }
        files.change(id) { meeting ->
            meeting.copy(turns = meeting.turns.map { 
                // More may have been said while the user was typing.
                if (it.start == start) it.copy(text = (text.trim() + it.text.orEmpty().takeIf { now -> now.startsWith(before) }?.removePrefix(before).orEmpty()).trim()) else it.copy(text = it.text?.let(fixes::applyTo)) })
        }
    }

    /** The right words also help a model to hear them, if it takes such hints. */
    private fun SpeechRecognitionConfig.withWords(): SpeechRecognitionConfig {
        if (!options.value.learn) return this
        // Who the user knows is nobody's business but this phone's.
        val names = if (type == SpeechEngineType.LOCAL) book.voices.value.map { it.name } else emptyList()
        val more = (words.value.map { it.right } + names).distinct().takeLast(MOST_HINTS)
        return if (more.isEmpty()) this else copy(vocabulary = (listOf(vocabulary) + more).filter { it.isNotBlank() }.joinToString(", "))
    }

    // Recording

    private var live: Job? = null

    /** Writes along as long as this recording runs. If that fails, the text is written afterwards. */
    private fun follow(id: String, always: Boolean) {
        if (!options.value.live && !always || !ready(recognizer())) return
        live = scope.launch(Dispatchers.IO) {
            var failed = 0
            while (true) try {
                liveWriter(id).use { writer ->
                    while (true) if (!writer.step(last = recording.value?.paused == true)) delay(1_000) else if (failed > 0) {
                        failed = 0
                        files.change(id) { it.copy(problem = null) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DebugLog.w("Meetings", "Writing along stopped", e)
                files.change(id) { it.copy(problem = e.message?.take(300)) }
                if (!always) return@launch
                // The user asks about it while it runs, and a car is often without internet for a while.
                delay((++failed * RETRY_MS).coerceAtMost(5 * 60_000L))
            } catch (e: OutOfMemoryError) {
                files.change(id) { it.copy(problem = context.getString(R.string.meeting_no_memory)) }
                return@launch
            }
        }
    }

    /** What writes along was agreed to when that began. Nothing else gets to hear it, even if the settings change. */
    private val agreed = ConcurrentHashMap<String, String>()

    internal fun agree(id: String, recognizer: String) { agreed[id] = recognizer }

    internal fun recognizerFor(id: String): SpeechRecognitionConfig? {
        val wanted = agreed[id] ?: return recognizer()
        return speech.value.configs.find { it.id == wanted } ?: recognizer()?.takeIf { it.type == SpeechEngineType.LOCAL }
    }

    private fun ear(id: String): Ear {
        val config = recognizerFor(id) ?: throw SpeechRecognitionException(context.getString(R.string.meeting_no_model))
        if (!ready(config)) throw SpeechRecognitionException(context.getString(R.string.meeting_not_ready, config.name))
        return if (config.type == SpeechEngineType.LOCAL) LocalEar(engine, config.withWords()) else CloudEar(config.withWords())
    }

    private fun liveWriter(id: String): LiveWriter {
        // Skips silence, so that nothing is computed or sent while nobody speaks.
        val voice = if (files.find(id)?.textOnly == true) com.newoether.agora.ears.SileroSense(context) else null
        val now = options.value
        val ear = ear(id)
        val tools = if (now.voices != VoicesBy.NOBODY && canSeparate) VoiceSeparator(context, models) else null
        return LiveWriter(
            files, id, ear, now.voices, tools, if (now.clean && models.isInstalled(LocalSpeechModels.noise)) NoiseFilter(models) else null,
            { book.voices.value }, ::corrected, MeetingSound::encode,
            voice,
        )
    }

    private var recorder: PcmSpeechRecorder? = null
    private var writer: WavWriter? = null

    /** The caller has the permission for the microphone. */
    @Synchronized
    fun record(textOnly: Boolean = false) {
        if (recording.value != null) return
        val now = System.currentTimeMillis()
        val meeting = Meeting(newMeetingId(), titleAt(now), now, state = MeetingState.RECORDING, textOnly = textOnly)
        files.save(meeting)
        try {
            writer = WavWriter(files.wav(meeting.id))
            capture(meeting.id)
        } catch (e: IOException) {
            close()
            files.delete(meeting.id)
            throw e
        }
        if (textOnly) recognizer()?.let { agree(meeting.id, it.id) }
        mutableRecording.value = Recording(meeting.id, notes = textOnly)
        com.newoether.agora.ears.MeetingsNow.recording = true
        wake(context)
        follow(meeting.id, always = textOnly)
        scope.launch { WorkInProgress.during { recording.first { it == null } } }
    }

    private fun capture(id: String) {
        val target = writer ?: return
        recorder = PcmSpeechRecorder(
            context, speech.value.inputDevice,
            sink = { samples, count ->
                target.write(samples, count)
                com.newoether.agora.ears.MeetingsNow.tap?.invoke(samples, count)
                mutableRecording.update { it?.copy(ms = target.samples / PER_MS) }
            },
            onLost = { scope.launch { DebugLog.w("Meetings", "The microphone stopped by itself"); lost(id) } },
            onLevel = { level -> mutableRecording.update { it?.copy(level = level) } },
        ).also { it.start() }
    }

    /** What is recorded so far is safe. The user can go on or stop. */
    private fun lost(id: String) { if (recording.value?.id == id) { pause(); lostMicrophone = true } }

    /** It pauses because the microphone was taken away, not because the user wanted that. */
    @Volatile
    var lostMicrophone = false
        private set

    @Synchronized
    fun pause() {
        lostMicrophone = false
        val now = recording.value?.takeIf { !it.paused } ?: return
        recorder?.cancel()
        recorder = null
        mutableRecording.value = now.copy(paused = true, level = 0f, ms = (writer?.samples ?: 0) / PER_MS)
    }

    @Synchronized
    fun goOn() {
        val now = recording.value?.takeIf { it.paused } ?: return
        capture(now.id)
        lostMicrophone = false
        mutableRecording.value = now.copy(paused = false)
    }

    /** Remembers this moment, to find it again in the text. */
    fun mark() {
        val now = recording.value ?: return
        files.change(now.id) { it.copy(marks = it.marks + now.ms) }
        mutableRecording.update { it?.copy(marks = it.marks + 1) }
    }

    /** A video without sound gets a place in the list. There is nothing to write down. */
    fun silent(): String {
        val now = System.currentTimeMillis()
        return Meeting(newMeetingId(), titleAt(now), now, state = MeetingState.RECORDING).also(files::save).id
    }

    /** The video is complete. [offset] says where in the sound it begins, or null if there is no sound. */
    fun finish(id: String, offset: Long?) {
        if (offset != null) scope.launch {
            // It may be written down right now, and that ends with throwing the large sound away.
            jobs[id]?.join()
            val before = files.find(id)?.state ?: return@launch
            work(id) { join(id, offset); files.change(id) { it.copy(state = before) } }
        } else files.change(id) {
            files.filming(id).renameTo(files.film(id))
            it.copy(state = MeetingState.DONE, durationMs = maxOf(0, files.film(id).lastModified() - it.created))
        }
    }

    /** If this fails, the video stays without sound, and the sound is there too. */
    private suspend fun join(id: String, offset: Long) = withContext(Dispatchers.IO) {
        val caller = currentCoroutineContext()
        val film = files.filming(id)
        val part = File(files.folder(id), "joining.m4a")
        try {
            val sound = files.compressed(id).takeIf { it.isFile } ?: part.also { out -> WavAudio(files.wav(id)).use { MeetingSound.encode(it, out, alive = { caller.ensureActive() }) } }
            MeetingVideo.join(film, sound, offset, files.film(id)) { caller.ensureActive() }
            film.delete()
        } catch (e: IOException) {
            DebugLog.w("Meetings", "The video stays without sound", e)
        } finally {
            part.delete()
        }
    }

    /** With [discard] it goes to the bin. [video] says where in the sound a video begins, if there is one. */
    @Synchronized
    fun stop(discard: Boolean = false, video: Long? = null) {
        val now = recording.value ?: return
        val length = (writer?.samples ?: 0) / PER_MS
        close()
        if (length < 500) files.delete(now.id) else files.change(now.id) { it.copy(state = MeetingState.WAITING, durationMs = length) }
        val following = live
        live = null
        following?.cancel()
        if (discard) {
            if (length >= 500) scope.launch { following?.join(); files.throwAway(now.id); laterEmpty() }
        } else if (video != null && length >= 500) work(now.id) {
            following?.join()
            join(now.id, video)
            if ((following != null || options.value.atOnce) && ready(recognizer())) writeNow(now.id)
        } else if (length >= 500 && (following != null || options.value.atOnce) && ready(recognizer())) work(now.id) {
            // Two must never write the same text at the same time.
            following?.join()
            writeNow(now.id)
        }
        mutableRecording.value = null
        com.newoether.agora.ears.MeetingsNow.recording = false
    }

    /** While the app runs. Otherwise it happens at the next start. */
    private fun laterEmpty() { scope.launch { delay(BIN_MS + 1_000); files.emptyBin() } }

    init { scope.launch(Dispatchers.IO) { files.emptyBin(); if (files.thrownAway.value > 0) laterEmpty() } }

    private fun titleAt(now: Long) = context.getString(R.string.meeting_default_title, DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(now)))

    private fun close() {
        recorder?.cancel()
        recorder = null
        runCatching { writer?.close() }.onFailure { DebugLog.w("Meetings", "The end of the recording could not be saved", it) }
        writer = null
    }

    // Writing down

    private val turn = Mutex()
    private val jobs = ConcurrentHashMap<String, Job>()

    /** A recording from somewhere else. */
    fun add(uri: Uri): String {
        val name = FileValidator.resolveFileName(context, uri) ?: uri.lastPathSegment.orEmpty()
        val meeting = Meeting(newMeetingId(), name.substringBeforeLast('.').oneLine(Meeting.TITLE_LENGTH).ifEmpty { "Audio" }, System.currentTimeMillis())
        files.save(meeting)
        work(meeting.id) {
            try {
                val caller = currentCoroutineContext()
                withContext(Dispatchers.IO) { MeetingSound.decode(context, uri, files.wav(meeting.id)) { caller.ensureActive() } }
                val length = WavAudio(files.wav(meeting.id)).use { it.durationMs }
                if (length < 500) throw IOException("There is no sound in this file")
                files.change(meeting.id) { it.copy(durationMs = length) }
                if (options.value.atOnce && ready(recognizer())) writeNow(meeting.id)
            } catch (e: CancellationException) {
                files.delete(meeting.id)
                throw e
            }
        }
        return meeting.id
    }

    /** Goes on where it stopped, or starts again if something else writes it down now. */
    fun write(id: String) = work(id) { writeNow(id) }

    private suspend fun writeNow(id: String) {
        val ear = ear(id)
        val caller = currentCoroutineContext()
        withContext(Dispatchers.IO) {
            // Only the small copy is kept once a text exists.
            if (!files.wav(id).isFile) MeetingSound.decode(files.compressed(id), files.wav(id)) { caller.ensureActive() }
            if (files.progress(id).live != null) {
                // Most of it exists already, with what the user corrected in the meantime.
                val length = maxOf(1, files.find(id)?.durationMs ?: 1)
                liveWriter(id).use { live -> do report(id, Working(Stage.TEXT, live.done.toFloat() / length)) while (live.step(last = true)) }
                files.change(id) { it.copy(state = MeetingState.DONE, problem = null) }
                files.progress(id, null)
                shrink(id) { caller.ensureActive() }
                return@withContext
            }
            val writer = MeetingWriter(
                files, encode = MeetingSound::encode, voiceTools = { if (canSeparate) VoiceSeparator(context, models) else null },
                noiseTool = { NoiseFilter(models) },
                fix = ::corrected, report = { now -> report(id, now) },
            )
            writer.write(id, ear, options.value.voices, book.voices.value, clean = options.value.clean && models.isInstalled(LocalSpeechModels.noise))
            shrink(id) { caller.ensureActive() }
        }
    }

    private fun report(id: String, now: Working) = mutableWorking.update { all -> if (id in all) all + (id to now) else all }

    private fun shrink(id: String, alive: () -> Unit) {
        val meeting = files.find(id)
        if (meeting?.textOnly == true) {
            if (meeting.spoken.isEmpty()) return files.delete(id)
            files.compressed(id).delete()
            files.wav(id).delete()
            return
        }
        if (!options.value.keepSound) {
            files.compressed(id).delete()
        } else if (!files.compressed(id).isFile) {
            try {
                WavAudio(files.wav(id)).use { MeetingSound.encode(it, files.compressed(id), alive = alive) }
            } catch (e: IOException) {
                DebugLog.w("Meetings", "The large recording stays, because it could not be compressed", e)
                return
            }
        }
        files.wav(id).delete()
    }

    private fun work(id: String, what: suspend () -> Unit) {
        if (jobs[id]?.isActive == true) return
        mutableWorking.update { it + (id to Working(Stage.PREPARING)) }
        files.change(id) { it.copy(state = MeetingState.WORKING, problem = null) }
        wake(context)
        jobs[id] = scope.launch {
            WorkInProgress.during {
                try {
                    turn.withLock { what() }
                    files.change(id) { if (it.state == MeetingState.WORKING) it.copy(state = MeetingState.WAITING) else it }
                } catch (e: CancellationException) {
                    files.change(id) { if (it.state == MeetingState.WORKING) it.copy(state = if (it.turns.isEmpty()) MeetingState.WAITING else MeetingState.DONE) else it }
                    throw e
                } catch (e: Exception) {
                    DebugLog.w("Meetings", "Writing down failed", e)
                    files.change(id) { it.copy(state = MeetingState.FAILED, problem = e.message?.take(300) ?: e.javaClass.simpleName) }
                } catch (e: OutOfMemoryError) {
                    files.change(id) { it.copy(state = MeetingState.FAILED, problem = context.getString(R.string.meeting_no_memory)) }
                } finally {
                    mutableWorking.update { it - id }
                    if (working.value.isEmpty()) cleanUp()
                }
            }
        }
    }

    /** What is done is kept, and [write] goes on from there. */
    fun cancel(id: String) { jobs.remove(id)?.cancel() }

    fun delete(id: String) {
        if (recording.value?.id == id) return
        val job = jobs.remove(id)
        scope.launch {
            job?.cancel()
            job?.join()
            files.delete(id)
        }
    }

    fun deleteSound(id: String) {
        if (id in working.value || recording.value?.id == id) return
        files.wav(id).delete()
        files.compressed(id).delete()
        files.film(id).delete()
        files.filming(id).delete()
    }

    fun overdue(rule: Cleanup): List<Meeting> = overdue(files.meetings.value, rule, System.currentTimeMillis()) { (files.sound(it.id) ?: files.video(it.id)) != null }

    /** Runs when the list is opened and after every new recording. */
    fun cleanUp() {
        val rule = options.value.cleanup
        for (meeting in overdue(rule)) {
            if (meeting.id in working.value) continue
            if (rule.texts) files.delete(meeting.id) else deleteSound(meeting.id)
        }
    }

    /** Two are the same person. */
    fun same(id: String, from: Int, into: Int) {
        val prints = files.prints(id)
        val alike = prints[from]?.let { one -> prints[into]?.let { likeness(one, it) } }
        files.change(id) { it.merged(from, into).copy(corrections = it.corrections + Correction(true, from, into, alike = alike)) }
        val both = listOfNotNull(prints[from], prints[into]).map { VoicePiece(listOf(Span(0, 1_000)), it) }
        averagePrint(both)?.let { files.prints(id, prints - from + (into to it)) }
    }

    /** This passage was somebody else. Null is somebody new. */
    fun other(id: String, start: Long, person: Int?) {
        files.change(id) { meeting ->
            val index = meeting.turns.indexOfFirst { it.start == start }
            val turn = meeting.turns.getOrNull(index) ?: return@change meeting
            val changed = meeting.reassigned(index, person)
            val to = changed.turns[index].person!!
            if (turn.person == null || turn.person == to) changed else changed.copy(corrections = meeting.corrections + Correction(false, turn.person, to, turn.start, turn.end))
        }
    }

    /** Someone gets a name. With [remember], NOIR knows the voice in later recordings. */
    fun name(id: String, person: Int, name: String, remember: Boolean): Boolean {
        val meeting = files.find(id) ?: return false
        val print = files.prints(id)[person]
        val clean = name.oneLine(Meeting.NAME_LENGTH)
        val voice = if (remember && print != null && clean.isNotEmpty()) {
            book.remember(clean, print, meeting.turns.filter { it.person == person }.sumOf { it.end - it.start })
        } else null
        files.change(id) { it.renamed(person, clean, voice?.id) }
        return !remember || voice != null
    }

    /** A name for someone and the number of people are only corrections. This hears everything once more. */
    fun again(id: String, expected: Int?) {
        if (files.sound(id) == null || id in working.value) return
        files.change(id) { it.copy(expected = expected) }
        files.progress(id, null)
        files.cleaned(id).delete()
        write(id)
    }

    companion object {
        const val FOLDER = "meetings"
        /** Services allow about a hundred. */
        private const val MOST_HINTS = 80
        private const val RETRY_MS = 30_000L
    }
}
