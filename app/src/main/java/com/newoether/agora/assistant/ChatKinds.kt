package com.newoether.agora.assistant

import com.newoether.agora.data.local.ChatEntity
import com.newoether.agora.data.local.ChatKind
import com.newoether.agora.data.local.ChatKindDao
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import java.util.concurrent.TimeUnit

/** How long assistant chats are kept, 0 for ever, and when that was chosen. */
@Serializable
internal data class KeepDays(val days: Int = 0, val at: Long = 0, val unsent: Boolean = false, val account: String? = null)

/** What the app and the NOIR server tell each other: chat to [assistant, time], [days, time], and chat to [no second look, time]. */
@Serializable
internal data class NoirKinds(val kinds: Map<String, JsonArray> = emptyMap(), val days: List<Long>? = null, val reviews: Map<String, JsonArray>? = null)

/**
 * The chats with the phone's assistant, apart from the others: many short questions that would fill the list and every search.
 * A chat becomes an ordinary one as soon as the user writes in it in the app.
 */
internal class ChatKinds(
    private val dao: ChatKindDao,
    private val scope: CoroutineScope,
    private val readKeep: () -> String? = { null },
    private val writeKeep: (String) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val one = Mutex()

    /** Which chats belong to the assistant. */
    val assistant: StateFlow<Set<String>> by lazy {
        dao.observeAssistant().distinctUntilChanged().map { it.toSet() }.stateIn(scope, SharingStarted.WhileSubscribed(5_000), emptySet())
    }

    /** The system prompt of the assistant's chats, or null for the one the app uses. */
    var prompt: suspend () -> String? = { null }

    private val _keep = MutableStateFlow(
        try { readKeep()?.let { Json.decodeFromString<KeepDays>(it) } } catch (damaged: Exception) {
            DebugLog.w(TAG, "The setting could not be read", damaged)
            null
        } ?: KeepDays(),
    )
    val keep: StateFlow<KeepDays> get() = _keep

    suspend fun isAssistant(id: String): Boolean = dao.isAssistant(id)

    suspend fun any(): Boolean = dao.hasAssistant()

    suspend fun promptFor(id: String): String? = if (dao.isAssistant(id)) prompt() else null

    suspend fun move(ids: Collection<String>, assistant: Boolean) = one.withLock {
        for (part in ids.distinct().chunked(PART)) {
            val before = dao.get(part).associate { it.conversationId to it.changedAt }
            dao.put(part.map { ChatKind(it, assistant, maxOf(now(), (before[it] ?: 0) + 1)) })
        }
    }

    /** Called before a message goes out: [byAssistant] from the panel or by voice, otherwise written in the app. */
    suspend fun sending(id: String, isNew: Boolean, byAssistant: Boolean) {
        if (byAssistant) {
            if (isNew) move(listOf(id), true)
        } else if (!isNew && dao.isAssistant(id)) {
            move(listOf(id), false)
        }
    }

    suspend fun saved() = NoirKinds(dao.all().associate { it.conversationId to entry(it) })

    /** Takes in what a backup has. The newest wins. */
    suspend fun restore(from: NoirKinds) = one.withLock {
        val have = dao.all().associate { it.conversationId to it.changedAt }
        dao.put(from.kinds.mapNotNull { (id, value) ->
            val (on, at) = parse(value) ?: return@mapNotNull null
            ChatKind(id, on, at.coerceIn(0, now())).takeIf { it.changedAt > (have[id] ?: -1) }
        })
    }

    fun setKeep(days: Int) = storeKeep(_keep.value.let { it.copy(days = days, at = maxOf(now(), it.at + 1), unsent = true) })

    private fun storeKeep(new: KeepDays) {
        _keep.value = new
        writeKeep(Json.encodeToString(new))
    }

    /** Whoever pins a chat wants to keep it. The server does not know about pins, so such a chat becomes an ordinary one. */
    private suspend fun keepPinned() {
        if (_keep.value.days > 0) move(dao.assistantBefore(Long.MAX_VALUE).filter { it.isPinned }.map { it.id }, false)
    }

    /** The assistant's chats that are due. */
    suspend fun old(connected: Boolean): List<ChatEntity> {
        val days = _keep.value.days.takeIf { it > 0 } ?: return emptyList()
        // The server goes first. A chat that is gone here but not there would come back or ask what to do.
        val before = now() - TimeUnit.DAYS.toMillis(days + if (connected) 1L else 0L)
        keepPinned()
        return dao.assistantBefore(before)
    }

    /**
     * [exchange] gives the server of [account] what is new here and returns everything it has. The server decides which change
     * is newer, with one clock for all devices. What changed here in the meantime stays and is sent next time.
     * [remote] has the chats whose name on the server is another one.
     */
    suspend fun sync(account: String, remote: Map<String, String>, exchange: suspend (NoirKinds) -> NoirKinds) {
        keepPinned()
        val all = dao.all()
        val keep = _keep.value
        val first = keep.account != account
        val sent = all.filter { it.unsent || first }
        val answer = exchange(
            NoirKinds(sent.associate { (remote[it.conversationId] ?: it.conversationId) to entry(it) }, listOf(keep.days.toLong(), keep.at).takeIf { keep.unsent || first && keep.at > 0 }),
        )
        val local = remote.entries.associate { it.value to it.key }
        one.withLock {
            val before = all.associateBy { it.conversationId }
            val current = dao.all().associateBy { it.conversationId }
            dao.put(answer.kinds.mapNotNull { (name, value) ->
                val id = local[name] ?: name
                val (on, at) = parse(value) ?: return@mapNotNull null
                if (current[id] != before[id]) null else ChatKind(id, on, at, unsent = false).takeIf { it != current[id] }
            })
        }
        val days = answer.days?.takeIf { it.size == 2 && it[0] in 0..MOST_DAYS }
        storeKeep(
            if (_keep.value != keep) _keep.value.copy(account = account)
            else keep.copy(days = days?.get(0)?.toInt() ?: keep.days, at = days?.get(1) ?: keep.at, unsent = false, account = account),
        )
    }

    private companion object {
        const val TAG = "ChatKinds"
        const val PART = 500
        const val MOST_DAYS = 3650L

        fun entry(row: ChatKind) = JsonArray(listOf(JsonPrimitive(row.assistant), JsonPrimitive(row.changedAt)))

        fun parse(value: JsonArray): Pair<Boolean, Long>? {
            val on = (value.getOrNull(0) as? JsonPrimitive)?.booleanOrNull ?: return null
            return on to ((value.getOrNull(1) as? JsonPrimitive)?.longOrNull ?: return null)
        }
    }
}
