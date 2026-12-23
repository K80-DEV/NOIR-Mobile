package com.newoether.agora.data

import com.newoether.agora.util.DebugLog
import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * Remembers what the memories, skills and system prompts of the last backup looked like. So a merge can tell whether
 * something was changed here, in the backup or in both. If this file is lost, a merge only becomes more careful.
 */
internal class ImportedLibrary(private val file: File) {
    /** For a system prompt also the prompt that holds it here, with both titles. */
    @Serializable
    data class Known(val sha: String, val target: String = "", val title: String = "", val sourceTitle: String = "")

    fun read(): Map<String, Known> = try {
        if (file.isFile) Json.decodeFromString(file.readText()) else emptyMap()
    } catch (e: Exception) {
        DebugLog.w("ImportedLibrary", "Could not read what was imported before", e)
        emptyMap()
    }

    fun add(entries: Map<String, Known>) {
        if (entries.isEmpty()) return
        try {
            val next = File(file.path + ".tmp")
            next.writeText(Json.encodeToString(read() + entries))
            if (!next.renameTo(file)) next.delete()
        } catch (e: Exception) {
            DebugLog.w("ImportedLibrary", "Could not remember what was imported", e)
        }
    }

    companion object {
        fun sha(text: String): String =
            MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).joinToString("") { "%02x".format(it) }
    }
}
