package com.newoether.agora.assistant

import com.newoether.agora.data.BackupPart
import com.newoether.agora.data.BackupParts
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.sync.noir.NoirConnection
import com.newoether.agora.sync.noir.NoirHttpException
import com.newoether.agora.sync.noir.NoirSyncPart
import com.newoether.agora.util.DebugLog
import com.newoether.agora.viewmodel.ChatRuntime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement

/** The kinds of the chats in [repository], or null in tests without a database. */
internal fun chatKindsOf(repository: ConversationRepository): ChatKinds? = repository.database?.let { database ->
    val saved = repository.snapshotContext?.getSharedPreferences("chat_kinds", android.content.Context.MODE_PRIVATE)
    ChatKinds(
        database.chatKindDao(), CoroutineScope(SupervisorJob() + Dispatchers.Default),
        readKeep = { saved?.getString("keep", null) }, writeKeep = { saved?.edit()?.putString("keep", it)?.apply() },
    )
}

/** The way of the kinds to the NOIR server, and the deleting of old assistant chats. */
internal class ChatKindsService(
    private val kinds: ChatKinds,
    private val preferences: () -> AssistantPreferences,
    private val connection: () -> NoirConnection,
    private val runtime: () -> ChatRuntime,
    private val backups: BackupParts,
    private val reviews: ChatReviews,
) {
    private val one = Mutex()

    fun start(scope: CoroutineScope) {
        backups.add("chatKinds", BackupPart({ Json.encodeToJsonElement(kinds.saved()) }) { kinds.restore(Json.decodeFromJsonElement<NoirKinds>(it)) })
        kinds.prompt = { preferences().settings.first { it.loaded }.prompt }
        scope.launch(Dispatchers.IO) {
            kinds.keep.collectLatest {
                while (it.days > 0) {
                    clean()
                    delay(CLEAN_MS)
                }
            }
        }
    }

    private suspend fun clean() {
        val (kept, old) = kinds.old(connected = connection().account.value != null).partition { chat ->
            // Open, or still at work: another day is early enough.
            runtime().clients.isConversationOpen(chat.id) || chat.id in runtime().registry.activeConversationIds.value
        }
        val gone = old.count { runtime().conversationLifecycle.deleteIdleSubagent(it.id, null) }
        if (gone > 0) DebugLog.d("ChatKinds", "Deleted $gone old assistant chats, ${kept.size} are in use")
    }

    /** Never throws: without a connection both sides keep what they have. */
    suspend fun sync() = one.withLock {
        val connection = connection()
        val account = connection.account.value ?: return@withLock
        try {
            kinds.sync(account.id, connection.names(account)) { new ->
                if (connection.leavesOut(NoirSyncPart.HARNESS)) account.api.kinds(new)
                else reviews.sync(account.id, connection.names(account)) { account.api.kinds(new.copy(reviews = it)) }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if (connection.checkSession(account, failure)) return@withLock
            // An older server has no kinds yet.
            if ((failure as? NoirHttpException)?.status != 404) DebugLog.w("ChatKinds", "The kinds were not synced", failure)
        }
    }

    private companion object { const val CLEAN_MS = 6 * 60 * 60 * 1000L }
}
