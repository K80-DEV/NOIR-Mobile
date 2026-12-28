package com.newoether.agora.data

import android.content.Context
import com.newoether.agora.NoirApplication
import com.newoether.agora.meeting.Meeting
import com.newoether.agora.meeting.MeetingFiles
import com.newoether.agora.meeting.MeetingState
import com.newoether.agora.meeting.Meetings
import com.newoether.agora.meeting.meetingJson
import java.io.File
import java.io.IOException
import kotlinx.serialization.Serializable
import org.apache.commons.compress.archivers.zip.ZipArchiveEntry
import org.apache.commons.compress.archivers.zip.ZipArchiveOutputStream

@Serializable
internal data class MeetingsIndex(val version: Int = 1, val meetings: List<Item> = emptyList()) {
    /** [changed] decides which version stays in a merge. [sound] is a file name, or null if the recording was deleted. */
    @Serializable
    data class Item(val id: String, val changed: Long, val sound: String? = null, val bytes: Long = 0)
}

/** The meetings in a backup: text and sound. How voices sound is never in it, because the user agreed to that only for this phone. */
internal class MeetingsBackup(private val context: Context, private val live: Meetings? = (context.applicationContext as? NoirApplication)?.requireContainer()?.meetings) {
    private val files = live?.files ?: MeetingFiles(File(context.filesDir, Meetings.FOLDER))
    private val workDir = File(context.filesDir, "meetings-restore")

    private fun finished() = files.meetings.value.filter { it.state != MeetingState.RECORDING }

    fun count(): Int = finished().size
    fun bytes(): Long = finished().sumOf { files.sound(it.id)?.length() ?: 0L }

    fun export(zip: ZipArchiveOutputStream, onProgress: (Float) -> Unit) = BlockZip(zip, context.cacheDir).use { blocks ->
        val total = bytes().coerceAtLeast(1)
        var done = 0L
        val items = finished().map { meeting ->
            val sound = files.sound(meeting.id)
            val changed = files.changed(meeting.id)
            zip.putArchiveEntry(ZipArchiveEntry(entry(meeting.id, TEXT)))
            zip.write(meetingJson.encodeToString(Meeting.serializer(), meeting).toByteArray())
            zip.closeArchiveEntry()
            sound?.inputStream()?.use { input ->
                val output = blocks.entry(entry(meeting.id, sound.name))
                val buffer = ByteArray(256 * 1024)
                while (true) {
                    val count = input.read(buffer).takeIf { it > 0 } ?: break
                    output.write(buffer, 0, count)
                    done += count
                    onProgress((done.toFloat() / total).coerceAtMost(1f))
                }
                output.close()
            }
            MeetingsIndex.Item(meeting.id, changed, sound?.name, sound?.length() ?: 0L)
        }
        zip.putArchiveEntry(ZipArchiveEntry(NativeBackupFormat.MEETINGS_INDEX_ENTRY))
        zip.write(meetingJson.encodeToString(MeetingsIndex(meetings = items)).toByteArray())
        zip.closeArchiveEntry()
    }

    /** A merge takes what is not here yet, and what was changed later than here. */
    fun wanted(index: MeetingsIndex, replace: Boolean) =
        if (replace) index.meetings else index.meetings.filter { files.find(it.id) == null || it.changed > files.changed(it.id) }

    /** Copies and checks everything first. The meetings here do not change before [Staged.commit]. */
    fun stage(archive: NativeBackupArchive, index: MeetingsIndex, replace: Boolean, onProgress: (Float) -> Unit = {}): Staged {
        workDir.deleteRecursively()
        try {
            val wanted = wanted(index, replace)
            val total = wanted.sumOf { it.bytes }.coerceAtLeast(1)
            var done = 0L
            for (item in wanted) {
                val folder = File(workDir, item.id).apply { if (!mkdirs()) throw IOException("There is no room for the meetings") }
                val text = File(folder, TEXT)
                archive.copyTo(entry(item.id, TEXT), text, maxBytes = MAX_TEXT) ?: throw IOException("A meeting is missing")
                if (meetingJson.decodeFromString<Meeting>(text.readText()).id != item.id) throw IOException("A meeting is damaged")
                text.setLastModified(item.changed)
                item.sound?.let { name ->
                    archive.copyTo(entry(item.id, name), File(folder, name)) { count ->
                        done += count
                        onProgress((done.toFloat() / total).coerceAtMost(1f))
                    } ?: throw IOException("A recording is missing")
                }
            }
            return Staged(wanted, index.meetings.map { it.id }.toSet(), replace)
        } catch (error: Throwable) {
            workDir.deleteRecursively()
            throw error
        }
    }

    inner class Staged(private val items: List<MeetingsIndex.Item>, private val all: Set<String>, private val replace: Boolean) {
        fun discard() { workDir.deleteRecursively() }

        /** Returns how many meetings are new or changed. */
        fun commit(): Int = try {
            if (live?.busy == true) throw IOException("A meeting is being recorded or written down. Wait until it is done, then import the meetings again.")
            items.forEach { files.adopt(it.id, File(workDir, it.id), keepSound = !replace) }
            if (replace) files.meetings.value.filter { it.id !in all }.forEach { files.delete(it.id) }
            items.size
        } finally {
            discard()
        }
    }

    companion object {
        private const val TEXT = "meeting.json"
        private const val MAX_TEXT = 64L * 1024 * 1024
        private val ID = Regex("[0-9a-f]{32}")
        private val SOUNDS = setOf("audio.m4a", "audio.wav")

        private fun entry(id: String, name: String) = "${NativeBackupFormat.MEETINGS_PREFIX}$id/$name"

        /** Null if the backup has no meetings. Names come from the backup, so only those that NOIR writes are accepted. */
        fun index(archive: NativeBackupArchive): MeetingsIndex? = archive[NativeBackupFormat.MEETINGS_INDEX_ENTRY]
            ?.let { bytes -> runCatching { meetingJson.decodeFromString<MeetingsIndex>(bytes.decodeToString()) }.getOrNull() }
            ?.takeIf { it.version == 1 && it.meetings.isNotEmpty() }
            ?.let { index -> index.copy(meetings = index.meetings.filter { ID.matches(it.id) && it.bytes >= 0 && (it.sound == null || it.sound in SOUNDS) }.distinctBy { it.id }) }
    }
}
