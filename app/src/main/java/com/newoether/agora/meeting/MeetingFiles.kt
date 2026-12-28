package com.newoether.agora.meeting

import com.newoether.agora.util.DebugLog
import com.newoether.agora.util.SecretCrypto
import java.io.File
import java.io.IOException
import java.security.SecureRandom
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable

private val ID = Regex("[0-9a-f]{32}")
private const val VIDEO = "video.mp4"
private const val THROWN = "thrown-away"
internal const val BIN_MS = 24 * 3_600_000L

internal fun newMeetingId(): String = ByteArray(16).also(SecureRandom()::nextBytes).joinToString("") { "%02x".format(it) }

/** What was found out so far, so that a stopped transcription goes on instead of starting again. */
@Serializable
internal data class Progress(
    val plan: String = "",
    /** Voices for each part of the recording. */
    val voices: List<List<VoicePiece>> = emptyList(),
    /** Texts for each part, from services that say when something was said. */
    val heard: List<List<Heard>> = emptyList(),
    /** Set while [LiveWriter] works on it: everything up to here is written down. */
    val live: Long? = null,
)

/** Each meeting has a folder with its sound, its text, and the progress while it is written down. */
internal class MeetingFiles(private val root: File) {
    private val mutable = MutableStateFlow(load())
    val meetings: StateFlow<List<Meeting>> = mutable.asStateFlow()

    fun find(id: String): Meeting? = meetings.value.find { it.id == id }

    fun folder(id: String): File {
        require(ID.matches(id))
        return File(root, id)
    }

    /** What is being recorded or was imported. Large, but any part can be read at once. */
    fun wav(id: String) = File(folder(id), "audio.wav")

    /** Without noise, only while it is written down. */
    fun cleaned(id: String) = File(folder(id), "clean.wav")

    /** What is kept, about a tenth of the size. */
    fun compressed(id: String) = File(folder(id), "audio.m4a")

    /** A video that is being recorded, without sound. */
    fun filming(id: String) = File(folder(id), "video.part.mp4")

    fun video(id: String): File? = File(folder(id), VIDEO).takeIf { it.isFile } ?: filming(id).takeIf { it.isFile && find(id)?.state != MeetingState.RECORDING }

    fun film(id: String) = File(folder(id), VIDEO)

    /** Bytes that are free for a recording. */
    fun room(): Long = (root.takeIf { it.isDirectory } ?: root.parentFile)?.usableSpace ?: 0

    private val bin = File(root.path + "-bin")

    /** Out of the list, but it can come back for a day. */
    @Synchronized
    fun throwAway(id: String, now: Long = System.currentTimeMillis()) {
        val folder = folder(id)
        val target = File(bin, id)
        target.deleteRecursively()
        bin.mkdirs()
        if (folder.isDirectory && folder.renameTo(target)) File(target, THROWN).writeText("$now")
        delete(id)
        mutableThrown.value = thrown()
    }

    private val mutableThrown = MutableStateFlow(0)
    /** How many can come back. */
    val thrownAway: StateFlow<Int> = mutableThrown.asStateFlow()

    private fun thrown() = bin.listFiles { file -> ID.matches(file.name) }.orEmpty().size

    private fun thrownAt(folder: File) = runCatching { File(folder, THROWN).readText().trim().toLong() }.getOrDefault(0L)

    /** Brings back the one that was thrown away last. */
    @Synchronized
    fun bringBack(now: Long = System.currentTimeMillis()): Meeting? {
        emptyBin(now)
        val last = bin.listFiles { file -> ID.matches(file.name) }.orEmpty().maxByOrNull(::thrownAt) ?: return null
        val folder = folder(last.name)
        root.mkdirs()
        if (folder.exists() || !last.renameTo(folder)) return null
        File(folder, THROWN).delete()
        mutableThrown.value = thrown()
        return read(folder)?.also { back -> mutable.update { all -> (all + back).sortedByDescending { it.created } } }
    }

    @Synchronized
    fun emptyBin(now: Long = System.currentTimeMillis()) {
        // A clock that was set back must not keep them forever.
        bin.listFiles().orEmpty().filter { now - thrownAt(it) !in 0 until BIN_MS }.forEach { it.deleteRecursively() }
        mutableThrown.value = thrown()
    }

    fun sound(id: String): File? = listOf(compressed(id), wav(id)).firstOrNull { it.isFile }

    fun size(id: String): Long = folder(id).listFiles().orEmpty().sumOf { it.length() }

    @Synchronized
    fun save(meeting: Meeting) {
        val folder = folder(meeting.id)
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("There is no room for the recording")
        write(File(folder, MEETING), meetingJson.encodeToString(Meeting.serializer(), meeting))
        mutable.update { all -> (all.filterNot { it.id == meeting.id } + meeting).sortedByDescending { it.created } }
    }

    /** Returns null if the meeting was deleted in the meantime, which must not bring it back. */
    @Synchronized
    fun change(id: String, how: (Meeting) -> Meeting): Meeting? {
        val old = find(id) ?: return null
        return how(old).also { if (it != old) save(it) }
    }

    @Synchronized
    fun delete(id: String) {
        folder(id).deleteRecursively()
        mutable.update { all -> all.filterNot { it.id == id } }
    }

    /** When its text was last written. */
    fun changed(id: String): Long = File(folder(id), MEETING).lastModified()

    /** Puts a meeting from a backup in place. If the backup has no sound, that of an older version can stay. */
    @Synchronized
    fun adopt(id: String, from: File, keepSound: Boolean) {
        val folder = folder(id)
        if (keepSound && from.listFiles().orEmpty().none { it.name.startsWith("audio.") }) sound(id)?.let { it.renameTo(File(from, it.name)) }
        // Backups have no videos.
        if (keepSound) video(id)?.let { it.renameTo(File(from, it.name)) }
        folder.deleteRecursively()
        root.mkdirs()
        if (!from.renameTo(folder)) throw IOException("The meeting could not be saved")
        val meeting = read(folder) ?: throw IOException("A meeting is damaged")
        mutable.update { all -> (all.filterNot { it.id == id } + meeting).sortedByDescending { it.created } }
    }

    @Synchronized
    fun progress(id: String): Progress = runCatching { meetingJson.decodeFromString<Progress>(File(folder(id), PROGRESS).readText()) }.getOrDefault(Progress())

    @Synchronized
    fun progress(id: String, progress: Progress?) {
        val file = File(folder(id), PROGRESS)
        if (progress == null) file.delete() else if (find(id) != null) write(file, meetingJson.encodeToString(Progress.serializer(), progress))
    }

    /** How the voices of a finished meeting sound, by the number of the person. Only used if the user has one remembered. */
    @Synchronized
    fun prints(id: String): Map<Int, FloatArray> = runCatching { meetingJson.decodeFromString<Map<Int, FloatArray>>(File(folder(id), PRINTS).readText()) }.getOrDefault(emptyMap())

    @Synchronized
    fun prints(id: String, prints: Map<Int, FloatArray>) {
        if (find(id) != null) write(File(folder(id), PRINTS), meetingJson.encodeToString(prints))
    }

    private fun write(file: File, text: String) {
        val next = File(file.path + ".new")
        next.writeText(text)
        if (!next.renameTo(file)) throw IOException("The meeting could not be saved")
    }

    private fun load(): List<Meeting> =
        root.listFiles { file -> file.isDirectory && ID.matches(file.name) }.orEmpty().mapNotNull(::read).sortedByDescending { it.created }

    private fun read(folder: File): Meeting? {
        val saved = runCatching { meetingJson.decodeFromString<Meeting>(File(folder, MEETING).readText()) }
            .onFailure { DebugLog.w("Meetings", "A meeting could not be read", it) }.getOrNull()?.takeIf { it.id == folder.name } ?: return null
        // The app ended in the middle. What was recorded until then is there.
        return when (saved.state) {
            MeetingState.RECORDING -> saved.copy(state = MeetingState.WAITING, durationMs = runCatching { WavAudio(File(folder, "audio.wav")).use { it.durationMs } }.getOrDefault(0))
            MeetingState.WORKING -> saved.copy(state = MeetingState.WAITING)
            else -> saved
        }
    }

    private companion object {
        const val MEETING = "meeting.json"
        const val PROGRESS = "progress.json"
        const val PRINTS = "voices.json"
    }
}

/** Voices that the user had NOIR remember. Encrypted, only on this phone, and in no backup unless the user asks for it. */
internal class VoiceBook(
    private val file: File,
    private val seal: (String) -> String? = { SecretCrypto.encrypt(it).takeIf(SecretCrypto::isEncrypted) },
    private val open: (String) -> String = SecretCrypto::decrypt,
) {
    private val mutable = MutableStateFlow(runCatching { meetingJson.decodeFromString<List<KnownVoice>>(open(file.readText())) }.getOrDefault(emptyList()))
    val voices: StateFlow<List<KnownVoice>> = mutable.asStateFlow()

    /** Someone with this name becomes better known with every meeting. */
    @Synchronized
    fun remember(name: String, print: FloatArray, heardMs: Long): KnownVoice {
        val clean = name.oneLine(Meeting.NAME_LENGTH)
        require(clean.isNotEmpty())
        val old = voices.value.find { it.name.equals(clean, ignoreCase = true) && it.print.size == print.size }
        val before = old?.let { VoicePiece(listOf(Span(0, it.heardMs.coerceIn(1, 30_000))), it.print) }
        val now = VoicePiece(listOf(Span(0, heardMs.coerceIn(1, 30_000))), print)
        val voice = KnownVoice(old?.id ?: newMeetingId(), clean, averagePrint(listOfNotNull(before, now))!!, (old?.heardMs ?: 0) + heardMs)
        store(voices.value.filterNot { it.id == voice.id } + voice)
        return voice
    }

    @Synchronized
    fun rename(id: String, name: String) = store(voices.value.map { if (it.id == id) KnownVoice(it.id, name.oneLine(Meeting.NAME_LENGTH).ifEmpty { it.name }, it.print, it.heardMs) else it })

    @Synchronized
    fun forget(id: String) = store(voices.value.filterNot { it.id == id })

    private fun store(all: List<KnownVoice>) {
        val sealed = seal(meetingJson.encodeToString(all)) ?: throw IOException("This phone could not encrypt the voices")
        file.parentFile?.mkdirs()
        val next = File(file.path + ".new")
        next.writeText(sealed)
        if (!next.renameTo(file)) throw IOException("The voice could not be saved")
        mutable.value = all.sortedBy { it.name.lowercase() }
    }
}
