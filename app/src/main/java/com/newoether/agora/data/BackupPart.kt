package com.newoether.agora.data

import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.ConcurrentHashMap

/** Something with a store of its own that belongs into the settings of a backup. */
internal class BackupPart(val save: suspend () -> JsonElement, val restore: suspend (JsonElement) -> Unit)

internal class BackupParts {
    private val parts = ConcurrentHashMap<String, BackupPart>()

    fun add(name: String, part: BackupPart) {
        parts[name] = part
    }

    suspend fun save(): Map<String, JsonElement> = parts.toSortedMap().mapValues { it.value.save() }

    /** Returns what could not be restored. One damaged part does not stop the others. */
    suspend fun restore(from: JsonObject): List<String> = parts.toSortedMap().mapNotNull { (name, part) ->
        val saved = from[name] ?: return@mapNotNull null
        try {
            part.restore(saved)
            null
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (damaged: Exception) {
            DebugLog.w("Backup", "$name was not restored", damaged)
            "$name could not be restored"
        }
    }
}
