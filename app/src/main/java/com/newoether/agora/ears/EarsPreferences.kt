package com.newoether.agora.ears

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** How sure the model has to be. */
internal enum class Strictness(val threshold: Float, val score: Float) { EASY(0.03f, 2.5f), NORMAL(0.05f, 2f), STRICT(0.1f, 1f) }

/** When the phone is locked. A voice is no key, so without a fingerprint nobody gets an answer unless the user wants that. */
internal enum class WhileLocked { NEVER, ONCE, ALWAYS }

/** How a name sounded when the user said it. It counts only for this name. */
@Serializable
internal data class Taught(val name: String = "", val pieces: List<String> = emptyList(), val texts: List<String> = emptyList())

/** What the whole phone used while NOIR listened. */
@Serializable
internal data class EarsUse(val minutes: Int, val percent: Float, val speechShare: Int)

internal data class EarsSettings(
    /** Id of a bigger speech model on this phone, or empty for the small one. */
    val model: String = "",
    val strictness: Strictness = Strictness.NORMAL,
    /** After this many minutes listening ends. 0 means only when the user ends it. */
    val minutes: Int = 60,
    val locked: WhileLocked = WhileLocked.ONCE,
    val taught: Taught = Taught(),
    val lastUse: EarsUse? = null,
    /** Bluetooth devices that start it, by address. */
    val cars: Map<String, String> = emptyMap(),
    /** Online services that may hear what is said after the name. The user has read what that means. */
    val agreed: Set<String> = emptySet(),
    /** False until the stored settings were read. */
    val loaded: Boolean = false,
)

/** They belong to this phone and are not part of backups. */
internal class EarsPreferences(private val store: DataStore<Preferences>, private val scope: CoroutineScope) {
    val settings: StateFlow<EarsSettings> = store.data.map { saved ->
        EarsSettings(
            saved[MODEL].orEmpty(), Strictness.entries.firstOrNull { it.name == saved[STRICT] } ?: Strictness.NORMAL,
            saved[MINUTES]?.takeIf { it in CHOICES } ?: 60, WhileLocked.entries.firstOrNull { it.name == saved[LOCKED] } ?: WhileLocked.ONCE, read(saved[TAUGHT]) ?: Taught(), read(saved[USE]),
            read(saved[CARS]) ?: emptyMap(), saved[AGREED].orEmpty(), loaded = true,
        )
    }.stateIn(scope, SharingStarted.Eagerly, EarsSettings())

    fun model(id: String) = change { it[MODEL] = id }
    fun strictness(value: Strictness) = change { it[STRICT] = value.name }
    fun minutes(value: Int) = change { it[MINUTES] = value }
    fun locked(value: WhileLocked) = change { it[LOCKED] = value.name }
    /** Counts at once, before it is stored. */
    private val fresh = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    fun agrees(service: String) = service in fresh || service in settings.value.agreed
    fun agree(service: String) { fresh += service; change { it[AGREED] = it[AGREED].orEmpty() + service } }
    fun car(address: String, name: String?) = change {
        val cars = read<Map<String, String>>(it[CARS]).orEmpty()
        it[CARS] = Json.encodeToString(if (name == null) cars - address else cars + (address to name))
    }
    fun taught(value: Taught) = change { it[TAUGHT] = Json.encodeToString(Taught.serializer(), value) }
    fun used(value: EarsUse) = change { it[USE] = Json.encodeToString(EarsUse.serializer(), value) }

    private fun change(what: (MutablePreferences) -> Unit) { scope.launch { store.edit(what) } }

    private inline fun <reified T> read(text: String?): T? = text?.let { runCatching { Json.decodeFromString<T>(it) }.getOrNull() }

    companion object {
        val CHOICES = listOf(30, 60, 120, 240, 0)
        private val MODEL = stringPreferencesKey("ears_model")
        private val STRICT = stringPreferencesKey("ears_strictness")
        private val MINUTES = intPreferencesKey("ears_minutes")
        private val LOCKED = stringPreferencesKey("ears_while_locked")
        private val CARS = stringPreferencesKey("ears_cars")
        private val AGREED = stringSetPreferencesKey("ears_agreed")
        private val TAUGHT = stringPreferencesKey("ears_taught")
        private val USE = stringPreferencesKey("ears_use")
    }
}

/** Measures what listening costs. Only counts if the phone was never on the charger. */
internal class EarsBattery(private val now: () -> Long, private val read: () -> Reading?) {
    /** [charge] in microampere hours, or null if the phone does not say. */
    data class Reading(val percent: Int, val charge: Long?, val charging: Boolean)

    private val first = read()
    private val since = now()
    private var spoiled = first == null || first.charging

    fun look(): Reading? = read().also { if (it == null || it.charging) spoiled = true }

    fun result(speechShare: Int): EarsUse? {
        val last = look()
        val minutes = ((now() - since) / 60_000).toInt()
        if (spoiled || first == null || last == null || minutes < 10) return null
        val used = if (first.charge != null && last.charge != null && first.charge > 0 && first.percent > 0) {
            (first.charge - last.charge) * first.percent / first.charge.toFloat()
        } else (first.percent - last.percent).toFloat()
        return EarsUse(minutes, used.coerceAtLeast(0f), speechShare)
    }
}
