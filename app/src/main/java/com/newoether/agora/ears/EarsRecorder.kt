package com.newoether.agora.ears

import com.newoether.agora.meeting.Meetings
import com.newoether.agora.meeting.Recording
import com.newoether.agora.util.DebugLog
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * What the assistant records: sound, video, or both. Everything goes to the meetings, where sound is also written down.
 * The sound comes from the recorder of the meetings, so the ears can go on hearing the name in it.
 */
internal class EarsRecorder(private val meetings: () -> Meetings, private val eyes: Eyes, private val scope: CoroutineScope, private val onEnd: (notes: Boolean) -> Unit) {
    private class Now(val id: String, val sound: Boolean, val video: File?, val notes: Boolean = false) {
        /** Where in the sound the video begins. */
        var offset: Long = 0
        var follow: Job? = null
    }

    private var now: Now? = null
    /** A recording that the user asked for. */
    val on: Boolean get() = now?.notes == false

    /** Writes down what is said, without keeping the sound. */
    val writing: Boolean get() = now?.notes == true

    /** Paused here, for a conversation or a call. */
    private var held = false
    val withSound: Boolean get() = now?.sound == true

    /** Returns the id of what is being written. */
    fun write(): String {
        val meetings = meetings()
        if (meetings.files.room() < ROOM_SOUND) throw NoRoom()
        meetings.record(textOnly = true)
        val next = Now(meetings.recording.value?.id ?: throw IOException("Writing along did not start"), sound = true, video = null, notes = true)
        now = next
        held = false
        next.follow = scope.launch { meetings.recording.collect { if (it == null) ended(next) } }
        return next.id
    }

    /** While somebody else needs the microphone. What the user paused stays paused. */
    fun hold(on: Boolean) {
        val meetings = meetings()
        // A recording that the user asked for goes on through a conversation, but not without a microphone.
        if (!writing && (on || !this.on || !meetings.lostMicrophone)) return
        val paused = meetings.recording.value?.paused ?: return
        if (on && !paused) { meetings.pause(); held = true }
        if (!on && paused && (held || meetings.lostMicrophone)) {
            // Tried again a moment later if it is still taken.
            runCatching { meetings.goOn() }.onSuccess { held = false }.onFailure { DebugLog.w("EarsRecorder", "The microphone is still taken", it) }
        }
    }

    suspend fun begin(sound: Boolean, video: Boolean) {
        if (on) return
        if (writing) end(keep = true)
        val meetings = meetings()
        val room = meetings.files.room()
        if (room < if (video) ROOM_VIDEO else ROOM_SOUND) throw NoRoom()
        val id = if (sound) { meetings.record(); meetings.recording.value?.id ?: throw IOException("The recording did not start") } else meetings.silent()
        val file = if (video) meetings.files.filming(id) else null
        val next = Now(id, sound, file)
        now = next
        if (file == null) {
            next.follow = scope.launch { meetings.recording.collect { if (it == null) ended(next) } }
            return
        }
        try {
            // Putting sound and video together needs the same room once more.
            eyes.film(file, (room - ROOM_SOUND) / 2, begun = { next.offset = meetings.recording.value?.ms ?: 0 }, ended = { if (now === next) scope.launch { end(keep = true); onEnd(false) } })
        } catch (failure: Throwable) {
            now = null
            if (sound) meetings.stop(discard = true) else meetings.files.delete(id)
            throw failure
        }
        if (sound) next.follow = scope.launch {
            meetings.recording.map { recording: Recording? -> recording?.paused }.distinctUntilChanged().collect { paused ->
                if (paused == null) ended(next) else eyes.pause(paused)
            }
        }
    }

    /** The user stopped it on the page or in the notification of the meetings. */
    private suspend fun ended(which: Now) {
        if (now !== which) return
        now = null
        if (which.video != null) { eyes.cut(); meetings().finish(which.id, which.offset) }
        onEnd(which.notes)
    }

    /** Returns false if nothing was recorded. */
    suspend fun end(keep: Boolean): Boolean {
        val which = now ?: return false
        now = null
        which.follow?.cancel()
        if (which.video != null) eyes.cut()
        val meetings = meetings()
        when {
            which.sound -> meetings.stop(discard = !keep, video = which.offset.takeIf { which.video != null })
            keep -> meetings.finish(which.id, null)
            else -> meetings.files.throwAway(which.id)
        }
        DebugLog.d("EarsRecorder", "Recording ended")
        return true
    }

    /** Writing along keeps the sound until the text is complete, and that may be hours. */
    fun full(): Boolean = writing && meetings().files.room() < ROOM_LEFT

    class NoRoom : IOException("There is not enough room")

    private companion object {
        const val ROOM_SOUND = 300L * 1024 * 1024
        const val ROOM_LEFT = 150L * 1024 * 1024
        const val ROOM_VIDEO = 1_500L * 1024 * 1024
    }
}
