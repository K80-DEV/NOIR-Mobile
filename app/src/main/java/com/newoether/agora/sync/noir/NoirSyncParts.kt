package com.newoether.agora.sync.noir

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.serialization.Serializable

/** What the user can leave out. API keys and the files of the sandbox have switches of their own. */
internal enum class NoirSyncPart(val key: String) {
    CHATS("chats"), MEMORIES("memories"), PROMPTS("prompts"), SKILLS("skills"), SETTINGS("settings"), PROFILE("profile"), TASKS("tasks"), FACE("face"),
    HARNESS("harness"), DEVELOPER("developer"),
}

/** The keys of the parts that do not sync. */
@Serializable
internal data class NoirPartsOff(val off: List<String> = emptyList())

/**
 * Which parts do not sync. The choice is the same on both sides. A part that is off stays as it is here and there, and
 * what both sides had in common is remembered, so that it goes on from there when it is turned on again.
 */
internal class NoirSyncParts(private val store: SharedPreferences) {
    private val _off = MutableStateFlow(store.getStringSet(OFF, null).orEmpty().toSet())
    val off: StateFlow<Set<String>> = _off.asStateFlow()

    fun syncs(part: NoirSyncPart): Boolean = part.key !in _off.value

    fun turn(part: NoirSyncPart, on: Boolean) = keep(_off.updateAndGet { if (on) it - part.key else it + part.key })

    /** Goes first in every sync. Throws if the server cannot be asked, so that nothing moves that was turned off there. */
    suspend fun sync(api: NoirSyncApi, account: String) {
        val here = _off.value
        val before = store.getStringSet("$SEEN$account", null)
        val there = try {
            api.partsOff().off.toSet()
        } catch (failure: NoirHttpException) {
            // An older server does not know of it. The choice on this phone counts alone.
            if (failure.status == 404) return else throw failure
        }
        // The first time, what is off on one of the two sides is off.
        val result = if (before == null) here + there else if (here == before) there else here
        if (result != there) api.setPartsOff(NoirPartsOff(result.sorted()))
        // A switch that was touched in the meantime counts next time.
        if (result != here && _off.compareAndSet(here, result)) keep(result)
        store.edit().putStringSet("$SEEN$account", result).apply()
    }

    private fun keep(off: Set<String>) = store.edit().putStringSet(OFF, off).apply()

    private companion object {
        const val OFF = "parts_off"
        const val SEEN = "parts_off:"
    }
}
