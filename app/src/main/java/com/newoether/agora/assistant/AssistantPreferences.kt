package com.newoether.agora.assistant

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The switches of the phone assistant. They belong to this phone and are not part of backups. */
internal enum class AssistantOption(val key: String, val default: Boolean) {
    /** Turn the microphone on when the panel opens. */
    LISTEN("listen", true),

    /** Send the screen when the user's words are about it. */
    SCREEN("screen", true),

    /** Alarms, apps, calls and the other `device_` tools. */
    ACTIONS("actions", true),

    /** Go on with the last chat when the user comes back soon. */
    KEEP("keep", true),

    /** Keep listening for a while after the panel was closed. */
    BACKGROUND("background", false),

    /** Work while the phone is locked. */
    LOCKED("locked", false),
}

internal data class AssistantSettings(
    val options: Set<AssistantOption> = AssistantOption.entries.filterTo(mutableSetOf()) { it.default },
    /** Model for the assistant only, or null for the one the app uses. */
    val model: String? = null,
    /** False until the stored switches were read. */
    val loaded: Boolean = false,
) {
    operator fun contains(option: AssistantOption): Boolean = option in options
}

internal class AssistantPreferences(
    private val store: DataStore<Preferences>,
    private val scope: CoroutineScope,
) {
    val settings: StateFlow<AssistantSettings> = store.data.map { saved ->
        AssistantSettings(
            options = AssistantOption.entries.filterTo(mutableSetOf()) { saved[key(it)] ?: it.default },
            model = saved[MODEL]?.ifBlank { null },
            loaded = true,
        )
    }.stateIn(scope, SharingStarted.Eagerly, STARTING)

    fun set(option: AssistantOption, on: Boolean) {
        scope.launch { store.edit { it[key(option)] = on } }
    }

    fun setModel(model: String?) {
        scope.launch {
            store.edit { if (model == null) it.remove(MODEL) else it[MODEL] = model }
        }
    }

    private fun key(option: AssistantOption) = booleanPreferencesKey("assistant_${option.key}")

    private companion object {
        val MODEL = stringPreferencesKey("assistant_model")

        /** Until the stored switches are read, nothing listens, looks or acts. */
        val STARTING = AssistantSettings(options = emptySet())
    }
}
