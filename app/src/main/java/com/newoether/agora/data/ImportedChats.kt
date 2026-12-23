package com.newoether.agora.data

import com.newoether.agora.util.DebugLog
import java.io.File
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Remembers which chats came from a backup, so that merging a newer backup of the same phone reads only what is new.
 * A chat is left out only if it changed neither in the backup nor here since it was imported. If this file is lost or
 * anything is unclear, the chat is imported as usual.
 */
internal class ImportedChats(private val file: File) {
    private val json = Json { ignoreUnknownKeys = true }

    @Serializable
    private data class Entry(val source: String, val changedAt: Long)

    /** What can stay unread: chats, and the media that only these chats use. */
    class Unchanged(val chats: Set<String> = emptySet(), val media: Set<String> = emptySet())

    fun unchanged(archive: NativeBackupArchive, tracked: Boolean, changedAt: Map<String, Long>): Unchanged {
        val known = read()
        if (known.isEmpty()) return Unchanged()
        val index = index(archive)
        val (same, other) = index.partition { item ->
            known[item.id]?.let { it.source == fingerprint(archive, item, tracked) && it.changedAt == changedAt[item.id] } == true
        }
        return Unchanged(
            chats = same.mapTo(mutableSetOf()) { it.id },
            media = same.flatMapTo(mutableSetOf()) { it.mediaEntries } - other.flatMapTo(mutableSetOf()) { it.mediaEntries },
        )
    }

    /**
     * For chats that are in the backup and here: true if the backup has the newer version, false if this phone does.
     * A chat is missing in the result if that is unknown.
     */
    fun newer(archive: NativeBackupArchive, tracked: Boolean, changedAt: Map<String, Long>): Map<String, Boolean> {
        if (!tracked) return emptyMap()
        val known = read()
        return index(archive).mapNotNull { item ->
            val here = changedAt[item.id]?.takeIf { it > 0L } ?: return@mapNotNull null
            val there = item.dataChangedAt.takeIf { it > 0L } ?: return@mapNotNull null
            // Untouched here since an import, so the time that the chat had in that backup is what counts.
            val before = known[item.id]?.takeIf { it.changedAt == here }?.source?.substringBefore(' ')?.toLongOrNull()
            if (there == before) null else item.id to (there > (before ?: here))
        }.toMap()
    }

    /** [changedAt] is the time of change that each chat has here right after the import. */
    fun remember(archive: NativeBackupArchive, tracked: Boolean, changedAt: Map<String, Long>) {
        val known = read().toMutableMap()
        index(archive).forEach { item ->
            val at = changedAt[item.id] ?: return@forEach
            val source = fingerprint(archive, item, tracked)
            if (source == null) known.remove(item.id) else known[item.id] = Entry(source, at)
        }
        val next = File(file.path + ".tmp")
        next.writeText(Json.encodeToString(known.toMap()))
        if (!next.renameTo(file)) next.delete()
    }

    private fun read(): Map<String, Entry> = try {
        if (file.isFile) Json.decodeFromString(file.readText()) else emptyMap()
    } catch (e: Exception) {
        DebugLog.w("ImportedChats", "Could not read the list of imported chats", e)
        emptyMap()
    }

    private fun index(archive: NativeBackupArchive): List<NativeConversationIndexEntry> =
        archive.bytes(NativeBackupFormat.CONVERSATION_INDEX_ENTRY)
            ?.let { json.decodeFromString<NativeConversationIndex>(it.decodeToString()).conversations }
            .orEmpty()

    /**
     * Media gets a new random name of the same length in every backup. So a chat with media has the same size but not
     * the same checksum, and the time of its last change has to be reliable ([tracked]) to tell that it is the same.
     */
    private fun fingerprint(archive: NativeBackupArchive, item: NativeConversationIndexEntry, tracked: Boolean): String? {
        if (item.missingMedia || !archive.has(item.entry) || !item.mediaEntries.all(archive::has)) return null
        val parts = mutableListOf(item.dataChangedAt.toString(), item.settingsDigest.orEmpty(), archive.size(item.entry).toString())
        if (item.mediaEntries.isEmpty()) {
            parts += archive.crc(item.entry).toString()
        } else {
            if (!tracked || item.dataChangedAt <= 0L) return null
            parts += item.mediaEntries.map { "${archive.crc(it)}:${archive.size(it)}" }.sorted()
        }
        return parts.joinToString(" ")
    }
}
