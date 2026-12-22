package com.newoether.agora.sync.noir

import android.content.Context
import com.newoether.agora.data.repository.ConversationRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

@Serializable
internal data class NoirBinding(val localId: String, val remoteId: String, val confirmed: Int = 0)

internal class NoirSyncCoordinator(context: Context, repository: ConversationRepository) {
    private val local = NoirLocalHistory(repository)
    private val metadata = context.getSharedPreferences("noir_sync_links", Context.MODE_PRIVATE)
    private val lock = Mutex()

    suspend fun links(api: NoirSyncApi, account: String): List<NoirBinding> = withContext(Dispatchers.IO) {
        lock.withLock { load(key(api, account)) }
    }

    suspend fun syncLocal(api: NoirSyncApi, account: String, localId: String): Int =
        operate(api, account, localId = localId)

    suspend fun syncRemote(api: NoirSyncApi, account: String, remoteId: String): Int =
        operate(api, account, remoteId = remoteId)

    private suspend fun operate(
        api: NoirSyncApi,
        account: String,
        localId: String? = null,
        remoteId: String? = null,
    ): Int = withContext(Dispatchers.IO) {
        lock.withLock {
            val key = key(api, account)
            val bindings = load(key)
            val saved = bindings.firstOrNull { it.localId == localId || it.remoteId == remoteId }
            val link = saved ?: NoirBinding(localId ?: uuid(), remoteId ?: uuid())
            val here = local.snapshot(link.localId)
            val there = api.thread(link.remoteId)
            check(there == null || there.id == link.remoteId) { "NOIR returned the wrong conversation." }
            check(here != null || there != null) { "The conversation is no longer available." }
            check(link.confirmed == 0 || (here != null && there != null)) {
                "One copy was deleted. Sync left the other copy intact."
            }
            val deviceText = here?.messages.orEmpty()
            val serverText = there?.messages.orEmpty()
            val overlap = minOf(deviceText.size, serverText.size)
            check(overlap >= link.confirmed && deviceText.take(overlap) == serverText.take(overlap)) {
                "The histories changed on both sides or an earlier turn was edited. Both copies were kept."
            }
            check(here != null && there != null || maxOf(deviceText.size, serverText.size) > 0) {
                "Send a message and let it finish before linking this conversation."
            }
            // Persist the pairing before any I/O that can succeed after the response is lost.
            // A retry reads both copies using the same IDs and sends only missing turns.
            if (saved == null) save(key, bindings + link)
            when {
                deviceText.size > overlap -> {
                    val title = checkNotNull(here).chat.title.take(199).trimEnd().trimEnd { it.isHighSurrogate() }
                        .ifBlank { "New Chat" }
                    val total = api.append(link.remoteId, there?.revision, title, deviceText.drop(overlap))
                    check(total == deviceText.size) { "NOIR did not confirm the expected number of messages." }
                }
                serverText.size > overlap -> local.append(link.localId, here, checkNotNull(there))
            }
            val confirmed = maxOf(deviceText.size, serverText.size)
            save(key, bindings.filterNot { it.localId == link.localId } + link.copy(confirmed = confirmed))
            confirmed - overlap
        }
    }

    private fun key(api: NoirSyncApi, account: String): String =
        Json.encodeToString(listOf(api.address, account))

    private fun load(key: String): List<NoirBinding> =
        metadata.getString(key, null)?.let { Json.decodeFromString<List<NoirBinding>>(it) }.orEmpty()

    private fun save(key: String, bindings: List<NoirBinding>) {
        check(metadata.edit().putString(key, Json.encodeToString(bindings)).commit()) {
            "Could not save NOIR sync links on this device."
        }
    }

    private fun uuid() = UUID.randomUUID().toString()
}
