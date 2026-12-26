package com.newoether.agora.data

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** What a chat can contain besides words. [key] is stored and exported, so it must not change. */
enum class MediaKind(val key: String, val leftOut: Boolean = true) {
    PICTURES("pictures"),
    VIDEOS("videos"),
    /** The pages of a PDF, which are sent as pictures. */
    PAGES("pages"),
    /** Screenshots of Phone Use and other pictures that a tool returned. */
    TOOLS("tools"),
    /** The text of attached files. It is often what a chat is about, so it stays unless the user says so. */
    FILES("files", false),
}

/**
 * What the model that compacts a chat gets a short note for, instead of the thing itself.
 * [preserved] is about Preserve Context, where the provider can still have the media in its cache.
 */
@Serializable
data class CompactMedia(val switches: Map<String, Boolean> = emptyMap(), val preserved: Boolean = true) {
    fun leavesOut(kind: MediaKind): Boolean = switches[kind.key] ?: kind.leftOut

    fun with(kind: MediaKind, leftOut: Boolean): CompactMedia =
        copy(switches = if (leftOut == kind.leftOut) switches - kind.key else switches + (kind.key to leftOut))

    fun leftOut(preservesContext: Boolean): Set<MediaKind> =
        if (preservesContext && !preserved) emptySet() else MediaKind.entries.filterTo(mutableSetOf(), ::leavesOut)
}

internal val COMPACT_MEDIA = stringPreferencesKey("context_compact_media")

class CompactMediaStore(private val store: DataStore<Preferences>) {
    val settings: Flow<CompactMedia> = store.data.map(::read)

    suspend fun change(change: (CompactMedia) -> CompactMedia) {
        store.edit { it[COMPACT_MEDIA] = json.encodeToString(change(read(it))) }
    }

    private fun read(stored: Preferences): CompactMedia =
        stored[COMPACT_MEDIA]?.let { runCatching { json.decodeFromString<CompactMedia>(it) }.getOrNull() } ?: CompactMedia()

    private companion object { val json = Json { ignoreUnknownKeys = true } }
}
