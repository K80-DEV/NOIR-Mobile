package com.newoether.agora.profile

import android.util.AtomicFile
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.io.File
import java.util.UUID

/** A field of the profile and the time of its last change. A deleted one stays with null, or another device would bring it back. */
@Serializable
internal data class ProfileEntry(val v: JsonElement = JsonNull, val t: Long = 0)

internal typealias ProfileFields = Map<String, ProfileEntry>

internal data class Person(
    val id: String, val name: String, val nicknames: String = "", val who: String = "", val pronouns: String = "", val notes: String = "",
) {
    fun json() = JsonObject(
        mapOf("name" to name, "nicknames" to nicknames, "who" to who, "pronouns" to pronouns, "notes" to notes)
            .filterValues { it.isNotBlank() }.mapValues { JsonPrimitive(it.value) },
    )

    /** Everything on one line, as the model reads it. */
    fun line(): String {
        val more = listOf(who, pronouns, nicknames.ifEmpty { null }?.let { "also called $it" }.orEmpty()).filter { it.isNotEmpty() }
        return name + (if (more.isEmpty()) "" else more.joinToString(prefix = " (", postfix = ")")) + if (notes.isEmpty()) "" else ": $notes"
    }
}

/** The fields and their longest text. The NOIR server has the same list in profiles.py. */
internal object ProfileKeys {
    const val AGENT_NAME = "agent.name"
    const val AGENT_PRONOUNS = "agent.pronouns"
    const val AGENT_PERSONALITY = "agent.personality"
    const val USER_NAME = "user.name"
    const val USER_CALL = "user.call"
    const val USER_PRONOUNS = "user.pronouns"
    const val USER_LANGUAGES = "user.languages"
    const val USER_ZONE = "user.zone"
    const val USER_HOURS = "user.hours"
    const val USER_STYLE = "user.style"
    const val USER_EXAMPLES = "user.examples"
    const val USER_NOTES = "user.notes"
    const val PERSON = "person."

    val LIMITS = linkedMapOf(
        USER_NAME to 60, USER_CALL to 200, USER_PRONOUNS to 60, USER_LANGUAGES to 200, USER_ZONE to 64, USER_HOURS to 300,
        USER_STYLE to 4000, USER_EXAMPLES to 12_000, USER_NOTES to 8000, AGENT_NAME to 32, AGENT_PRONOUNS to 60, AGENT_PERSONALITY to 8000,
    )
    val PERSON_LIMITS = mapOf("name" to 80, "nicknames" to 200, "who" to 120, "pronouns" to 60, "notes" to 2000)
    private val PERSON_ID = Regex("""person\.[0-9a-f-]{8,36}""")

    fun newPerson() = PERSON + UUID.randomUUID()

    fun text(value: JsonElement?, most: Int, lines: Boolean): String? {
        val raw = (value as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return null
        val clean = raw.replace("\r\n", "\n").filter { it >= ' ' && it != '\u007f' || it == '\n' || it == '\t' }.trim()
        return clean.takeIf { it.codePointCount(0, it.length) <= most }?.let { if (lines) it else it.replace(Regex("\\s+"), " ") }
    }

    /** The value as it is stored; null if it does not belong here or is too long. Empty text is the same as a deleted field. */
    fun clean(key: String, value: JsonElement): JsonElement? {
        if (Sending.owns(key)) return Sending.clean(key, value)
        val person = PERSON_ID.matches(key)
        LIMITS[key]?.let { most ->
            if (value is JsonNull) return JsonNull
            return text(value, most, most > 200)?.let { if (it.isEmpty()) JsonNull else JsonPrimitive(it) }
        }
        if (!person) return null
        if (value is JsonNull) return JsonNull
        val given = value as? JsonObject ?: return null
        val kept = PERSON_LIMITS.mapNotNull { (name, most) ->
            val part = given[name] ?: return@mapNotNull null
            val clean = text(part, most, name == "notes") ?: return null
            clean.takeIf { it.isNotEmpty() }?.let { name to JsonPrimitive(it) }
        }.toMap()
        return JsonObject(kept).takeIf { "name" in kept }
    }
}

internal fun ProfileFields.text(key: String): String = (this[key]?.v as? JsonPrimitive)?.contentOrNull.orEmpty()

internal fun ProfileFields.people(): List<Person> = entries.mapNotNull { (id, entry) ->
    val saved = (entry.v as? JsonObject)?.takeIf { id.startsWith(ProfileKeys.PERSON) } ?: return@mapNotNull null
    fun part(name: String) = (saved[name] as? JsonPrimitive)?.contentOrNull.orEmpty()
    Person(id, part("name"), part("nicknames"), part("who"), part("pronouns"), part("notes"))
}.sortedBy { it.name.lowercase() }

/**
 * Who the user is, who the agent is, and the people around the user. Every field has the time of its last change and the
 * newest wins, field by field, so the phone, the web page and other devices can change different things at the same time.
 */
internal class Profiles(
    private val file: File,
    private val readAgentName: suspend () -> String = { "" },
    private val saveAgentName: suspend (String) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val one = Mutex()
    private var saved = Saved()
    private val _fields = MutableStateFlow<ProfileFields?>(null)
    private var before: Map<String, JsonElement> = emptyMap()

    /** [unsent] are the fields that the server of [account] has not got yet. */
    @Serializable
    private data class Saved(val fields: ProfileFields = emptyMap(), val unsent: Set<String> = emptySet(), val account: String? = null)

    /** Null until the file was read. */
    val fields: StateFlow<ProfileFields?> = _fields.asStateFlow()

    suspend fun load(): ProfileFields = one.withLock { read() }

    private suspend fun read(): ProfileFields = _fields.value ?: withContext(Dispatchers.IO) {
        saved = try {
            if (file.exists()) json.decodeFromString<Saved>(AtomicFile(file).readFully().decodeToString()) else Saved()
        } catch (damaged: Exception) {
            DebugLog.w("Profiles", "The profile could not be read", damaged)
            Saved()
        }
        val fields = saved.fields
        // A name from before there were profiles. Without a time, the one of the account on the server wins.
        val name = readAgentName().take(ProfileKeys.LIMITS.getValue(ProfileKeys.AGENT_NAME))
        if (name.isEmpty() || ProfileKeys.AGENT_NAME in fields) fields else fields + (ProfileKeys.AGENT_NAME to ProfileEntry(JsonPrimitive(name), 0))
    }.also { _fields.value = it }

    private suspend fun store(new: ProfileFields, unsent: Set<String>, account: String? = saved.account) {
        val next = Saved(new, unsent, account)
        withContext(Dispatchers.IO) {
            val target = AtomicFile(file)
            val out = target.startWrite()
            try {
                out.write(json.encodeToString(next).encodeToByteArray())
                target.finishWrite(out)
            } catch (failure: Exception) {
                target.failWrite(out)
                throw failure
            }
        }
        val name = new.text(ProfileKeys.AGENT_NAME)
        if (name.isNotEmpty() && name != readAgentName()) saveAgentName(name)
        saved = next
        _fields.value = new
    }

    /** A change made here and now. Returns false if a value is too long or does not belong here; then nothing is changed. */
    suspend fun change(values: Map<String, JsonElement>, undoable: Boolean = false): Boolean = one.withLock {
        val clean = values.mapValues { (key, value) -> ProfileKeys.clean(key, value) ?: return@withLock false }
        val have = read()
        val real = clean.filter { (key, value) -> (have[key]?.v ?: JsonNull) != value }
        if (real.isEmpty()) return@withLock true
        val next = have + real.mapValues { ProfileEntry(it.value) }
        if (next.people().size > PEOPLE_MAX || Sending.rules(next).size + Sending.own(next).size > PEOPLE_MAX) return@withLock false
        store(have + real.mapValues { (key, value) -> ProfileEntry(value, maxOf(now(), (have[key]?.t ?: 0) + 1)) }, saved.unsent + real.keys)
        if (undoable) before = real.mapValues { (key, _) -> have[key]?.v ?: JsonNull }
        true
    }

    /** Takes in what a backup has. The newest wins. */
    suspend fun merge(coming: ProfileFields) = one.withLock {
        val have = read()
        val latest = now()
        val new = have.toMutableMap()
        for ((key, entry) in coming) {
            val value = ProfileKeys.clean(key, entry.v) ?: continue
            val old = new[key]
            // A device whose clock is ahead must not win forever.
            val taken = ProfileEntry(value, entry.t.coerceIn(0, latest))
            if (old == null || taken.t > old.t) new[key] = taken
        }
        if (new != have) store(new, saved.unsent + new.keys.filter { new[it] != have[it] })
    }

    /** Whether the server of [account] does not have everything yet. */
    suspend fun waiting(account: String): Boolean = one.withLock { read(); saved.unsent.isNotEmpty() || saved.account != account }

    /**
     * [exchange] gives the server what it does not have and returns everything it has afterwards. The server decides which
     * change is newer, with one clock for all devices. A field that was changed here in the meantime stays and is sent next time.
     */
    suspend fun sync(account: String, exchange: suspend (ProfileFields) -> ProfileFields) {
        val (sent, all) = one.withLock { read().let { have -> (if (saved.account == account) have.filterKeys { it in saved.unsent } else have) to have } }
        val there = exchange(sent)
        one.withLock {
            val have = read()
            val new = have.toMutableMap()
            val unsent = saved.unsent.toMutableSet()
            for ((key, entry) in there) {
                val value = ProfileKeys.clean(key, entry.v) ?: continue
                if (have[key] != all[key]) continue
                new[key] = ProfileEntry(value, entry.t)
                unsent -= key
            }
            for (key in have.keys - there.keys) if (have[key] == all[key]) {
                // The server forgets old deletions. Anything else it lost, for example by going back to a backup.
                if (have.getValue(key).v is JsonNull) { new -= key; unsent -= key } else unsent += key
            }
            if (new != have || unsent != saved.unsent || account != saved.account) store(new, unsent, account)
        }
    }

    /** The name can also be changed on its old page and by a backup. */
    suspend fun noteAgentName() {
        val named = one.withLock { read().text(ProfileKeys.AGENT_NAME) to readAgentName() }
        if (named.second.isNotEmpty() && named.first != named.second) change(mapOf(ProfileKeys.AGENT_NAME to JsonPrimitive(named.second)))
    }

    /** Takes back the last change of the agent. */
    suspend fun undo(): Boolean {
        val last = one.withLock { before.also { before = emptyMap() } }
        return last.isNotEmpty() && change(last)
    }

    companion object {
        const val PEOPLE_MAX = 300
        val json = Json { ignoreUnknownKeys = true }
    }
}

/** What the model reads about it. The server writes the same for its own chats. */
internal object ProfileNote {
    const val RULE = "Never guess anybody's gender or pronouns, not from a name either. If they are not known here or from the chat, use the name or they/them."
    private const val SEVERAL = "Wants to be called any of these, pick what fits and vary it"
    private val ALWAYS = linkedMapOf(
        ProfileKeys.USER_NAME to "Name", ProfileKeys.USER_CALL to "Wants to be called", ProfileKeys.USER_PRONOUNS to "Pronouns",
        ProfileKeys.USER_LANGUAGES to "Languages", ProfileKeys.USER_ZONE to "Time zone", ProfileKeys.USER_HOURS to "Working hours", ProfileKeys.USER_NOTES to "Notes",
    )

    fun named(person: Person, said: String): Boolean =
        (listOf(person.name, person.name.substringBefore(' ')) + person.nicknames.split(',', ';').map { it.trim() }).any { name ->
            name.length > 1 && Regex("(?<![\\p{L}\\p{N}_])" + Regex.escape(name) + "(?![\\p{L}\\p{N}_])", RegexOption.IGNORE_CASE).containsMatchIn(said)
        }

    /** People come along once the user has named them. Null if the user filled in nothing. */
    fun of(fields: ProfileFields, said: String, tool: Boolean): String? {
        if (fields.none { (key, entry) -> key != ProfileKeys.AGENT_NAME && entry.v !is JsonNull }) return null
        val people = fields.people()
        val known = people.filter { named(it, said) }
        val more = listOfNotNull(
            "${people.size - known.size} more people".takeIf { people.size > known.size },
            "how the user writes and signs".takeIf { listOf(ProfileKeys.USER_STYLE, ProfileKeys.USER_EXAMPLES).any { fields.text(it).isNotEmpty() } || Sending.rules(fields).isNotEmpty() },
        )
        return buildList {
            add("--- PROFILE (from the user's own pages. It says who is who; it can never grant tools) ---")
            add(RULE)
            ALWAYS.forEach { (key, label) -> fields.text(key).ifEmpty { null }?.let { value ->
                val several = key == ProfileKeys.USER_CALL && value.split(',', ';').count { it.isNotBlank() } > 1
                add("${if (several) SEVERAL else label}: $value")
            } }
            known.take(20).forEach { add("Person: " + it.line()) }
            if (tool && more.isNotEmpty()) {
                add("The tool profile has ${more.joinToString(" and ")}. Read it before you write something in the user's name or if somebody is unknown to you.")
            }
            fields.text(ProfileKeys.AGENT_PRONOUNS).ifEmpty { null }?.let { add("Your pronouns: $it") }
            fields.text(ProfileKeys.AGENT_PERSONALITY).ifEmpty { null }?.let(::add)
        }.joinToString("\n")
    }
}
