package com.newoether.agora.sync.noir

import android.content.Context
import com.newoether.agora.data.MemoryManager
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.data.SkillManager
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.data.repository.ConversationSettingsTransferCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

@Serializable
internal data class NoirBinding(
    val localId: String,
    val remoteId: String,
    val confirmed: Int = 0,
    val revision: String? = null,
    val stamp: Long? = null,
    val pending: String? = null,
    val pendingStamp: Long? = null,
) {
    val linked: Boolean get() = revision != null || confirmed > 0
}

internal class NoirSyncCoordinator(
    context: Context,
    repository: ConversationRepository,
    settings: SettingsManager,
    memory: MemoryManager,
    skills: SkillManager,
    transfers: ConversationSettingsTransferCoordinator,
) {
    private val archive = NoirArchiveHistory(context, repository, settings, memory, skills, transfers)
    private val legacy = NoirLocalHistory(repository)
    private val library = NoirSyncLibrary(memory, settings)
    private val metadata = context.getSharedPreferences("noir_sync_links", Context.MODE_PRIVATE)
    private val lock = Mutex()

    suspend fun links(api: NoirSyncApi, account: String): List<NoirBinding> = withContext(Dispatchers.IO) {
        lock.withLock { load(key(api, account)) }
    }

    suspend fun syncLocal(api: NoirSyncApi, account: String, localId: String): Int =
        operate(api, account, localId = localId)

    suspend fun syncRemote(api: NoirSyncApi, account: String, remoteId: String): Int =
        operate(api, account, remoteId = remoteId)

    suspend fun syncLibrary(api: NoirSyncApi, account: String): Int = withContext(Dispatchers.IO) {
        lock.withLock {
            val key = "library:" + key(api, account)
            val baseline = metadata.getString(key, null)?.let { Json.decodeFromString<Map<String, String>>(it) }.orEmpty()
            library.sync(api, baseline) { hashes ->
                check(metadata.edit().putString(key, Json.encodeToString(hashes)).commit()) {
                    "Could not save the NOIR account sync checkpoint."
                }
            }
        }
    }

    suspend fun syncAll(api: NoirSyncApi, account: String, localIds: List<String>): Int {
        val existing = links(api, account)
        val remoteIds = mutableSetOf<String>()
        var cursor: String? = null
        do {
            val page = api.list(cursor)
            check(page.account == account)
            remoteIds.addAll(page.items.map { it.id })
            cursor = page.next
        } while (cursor != null)
        val failures = mutableListOf<String>()
        suspend fun attempt(block: suspend () -> Int): Int = try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            failures += failure.message.orEmpty()
            0
        }
        val covered = existing.filter { it.localId in localIds }.mapTo(mutableSetOf()) { it.remoteId }
        covered.addAll(localIds)
        var updated = 0
        for (id in localIds) updated += attempt { syncLocal(api, account, id) }
        for (id in remoteIds - covered) updated += attempt { syncRemote(api, account, id) }
        updated += attempt { syncLibrary(api, account) }
        check(failures.isEmpty()) { "$updated items synced. ${failures.size} operations need review. ${failures.first()}" }
        return updated
    }

    private suspend fun operate(
        api: NoirSyncApi,
        account: String,
        localId: String? = null,
        remoteId: String? = null,
    ): Int = withContext(Dispatchers.IO) {
        lock.withLock {
            val key = key(api, account)
            val bindings = load(key)
            val id = checkNotNull(localId ?: remoteId)
            var pair = bindings.firstOrNull { it.localId == localId || it.remoteId == remoteId }
                ?: NoirBinding(id, id)
            fun save(pair: NoirBinding) = save(key, bindings.filterNot {
                it.localId == pair.localId || it.remoteId == pair.remoteId
            } + pair)
            var here = archive.marker(pair.localId)
            val there = api.archiveState(pair.remoteId)
            if (pair.pending != null && pair.pending == there?.operation) {
                pair = pair.copy(stamp = pair.pendingStamp, revision = checkNotNull(there).revision, pending = null, pendingStamp = null)
                save(pair)
            }
            check(here != null || there != null) { "The conversation is no longer available." }
            check(!pair.linked || (here != null && there != null)) {
                "One copy was deleted. The remaining copy was kept."
            }
            val push = if (pair.revision == null) {
                if (here != null && there != null) {
                    check(pair.confirmed > 0 && legacy.snapshot(pair.localId)?.messages == api.thread(pair.remoteId)?.messages) {
                        "Both copies already contain history. Both copies were kept."
                    }
                }
                here != null
            } else {
                val deviceChanged = here != pair.stamp
                val serverChanged = there?.revision != pair.revision
                check(!(deviceChanged && serverChanged)) {
                    "This chat changed on both Android and NOIR. Both copies were kept."
                }
                if (!deviceChanged && !serverChanged) return@withLock 0
                deviceChanged
            }
            val file = archive.temp()
            try {
                val revision = if (push) {
                    val expected = checkNotNull(here)
                    archive.export(pair.localId, pair.remoteId, file, expected)
                    val operation = UUID.randomUUID().toString().replace("-", "")
                    save(pair.copy(pending = operation, pendingStamp = expected))
                    api.upload(pair.remoteId, there?.revision, operation, file).revision
                } else {
                    val downloaded = api.download(pair.remoteId, file)
                    archive.restore(pair.remoteId, pair.localId, file, here)
                    here = archive.marker(pair.localId)
                    downloaded
                }
                save(pair.copy(stamp = here, revision = revision, pending = null, pendingStamp = null))
                1
            } finally {
                file.delete()
            }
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
}
