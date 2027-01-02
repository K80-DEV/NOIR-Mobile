package com.newoether.agora.sync.noir

import android.content.Context
import com.newoether.agora.data.MemoryManager
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.data.SkillManager
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.data.repository.ConversationSettingsTransferCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.IOException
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

/** What the phone knows about a chat since its last sync. [PHONE_ONLY] chats were never sent or fetched. */
internal enum class NoirChatStatus { SYNCED, WAITING, PHONE_ONLY, CHOICE }

/** The copy that replaces the other one when the user resolves a chat by hand. */
internal enum class NoirKeep { PHONE, NOIR }

/** Sync stopped without changing either copy. [chats] holds the IDs the user can resolve or unlink, [items] names account data. */
internal class NoirReviewException(
    val chats: Set<String>,
    message: String,
    val items: List<String> = emptyList(),
) : IllegalStateException(message)

internal class NoirSyncCoordinator(
    context: Context,
    repository: ConversationRepository,
    settings: SettingsManager,
    memory: MemoryManager,
    skills: SkillManager,
    transfers: ConversationSettingsTransferCoordinator,
    val secrets: NoirSecrets,
) {
    private val clocks = repository.chatDao
    private val saves = MutableStateFlow(0)
    private val archive = NoirArchiveHistory(context, repository, settings, memory, skills, transfers)
    private val transfer = NoirTransfer(context, archive)
    private val legacy = NoirLocalHistory(repository)
    private val metadata = context.getSharedPreferences("noir_sync_links", Context.MODE_PRIVATE)
    val parts = NoirSyncParts(metadata)
    private val library = NoirSyncLibrary(memory, settings, skills, syncs = parts::syncs)
    private val faceFiles by lazy { settings.foldables.let { store -> NoirFaceFiles(metadata, { store.settings.first().face }, faceParts(context, store)) } }
    private val lock = Mutex()

    /** Never asks the server, so a change that was made there shows only after the next sync. */
    fun status(account: String): Flow<Map<String, NoirChatStatus>> =
        combine(clocks.observeSharedClocks(), saves) { chats, _ ->
            val links = load(key(account)).associateBy { it.localId }
            chats.associate { chat ->
                val link = links[chat.conversationId]
                chat.conversationId to when {
                    link?.linked != true -> NoirChatStatus.PHONE_ONLY
                    link.pending == null && link.stamp == chat.sharedAt -> NoirChatStatus.SYNCED
                    else -> NoirChatStatus.WAITING
                }
            }
        }.distinctUntilChanged().flowOn(Dispatchers.IO)

    suspend fun links(account: String): List<NoirBinding> = withContext(Dispatchers.IO) {
        lock.withLock { load(key(account)) }
    }

    suspend fun syncLocal(api: NoirSyncApi, account: String, localId: String): Int =
        operate(api, account, localId = localId)

    suspend fun syncRemote(api: NoirSyncApi, account: String, remoteId: String): Int =
        operate(api, account, remoteId = remoteId)

    /** Replaces one copy of a chat with the other, even when both changed or the link was lost. */
    suspend fun resolve(api: NoirSyncApi, account: String, localId: String, keep: NoirKeep): Int =
        operate(api, account, localId = localId, keep = keep)

    /** Forgets the link and leaves both copies as they are. [id] can be the Android or the NOIR ID. */
    suspend fun unlink(account: String, id: String) = withContext(Dispatchers.IO) {
        lock.withLock {
            val key = key(account)
            save(key, load(key).filterNot { it.localId == id || it.remoteId == id })
        }
    }

    /** [keep] replaces one version of the account data that changed on both sides with the other. */
    suspend fun syncAccount(api: NoirSyncApi, account: String, keep: NoirKeep? = null): Int =
        syncLibrary(api, account, keep) + syncSecrets(api, account, keep) + syncFaceFiles(api, account)

    private suspend fun syncFaceFiles(api: NoirSyncApi, account: String): Int = withContext(Dispatchers.IO) {
        if (parts.syncs(NoirSyncPart.FACE)) lock.withLock { faceFiles.sync(api, key(account)) } else 0
    }

    suspend fun syncSecrets(api: NoirSyncApi, account: String, keep: NoirKeep? = null): Int = withContext(Dispatchers.IO) {
        lock.withLock { secrets.sync(api, account, keep) }
    }

    private suspend fun syncLibrary(api: NoirSyncApi, account: String, keep: NoirKeep? = null): Int = withContext(Dispatchers.IO) {
        lock.withLock {
            val key = "library:" + key(account)
            val baseline = metadata.getString(key, null)?.let { Json.decodeFromString<Map<String, String>>(it) }.orEmpty()
            library.sync(api, baseline, keep) { hashes ->
                check(metadata.edit().putString(key, Json.encodeToString(hashes)).commit()) {
                    "Could not save the NOIR account sync checkpoint."
                }
            }
        }
    }

    /** Before anything else, so that what was turned off on the website does not move any more. */
    suspend fun syncParts(api: NoirSyncApi, account: String) = withContext(Dispatchers.IO) { parts.sync(api, key(account)) }

    suspend fun syncAll(
        api: NoirSyncApi,
        account: String,
        localIds: List<String>,
        withLibrary: Boolean = true,
    ): Int {
        val chats = parts.syncs(NoirSyncPart.CHATS)
        val existing = links(account)
        val revisions = mutableMapOf<String, String?>()
        var cursor: String? = null
        do {
            val page = api.list(cursor)
            check(page.account == account)
            page.items.associateTo(revisions) { it.id to it.revision }
            cursor = page.next.takeIf { chats }
        } while (cursor != null)
        val failures = mutableListOf<String>()
        val review = mutableSetOf<String>()
        val items = mutableListOf<String>()
        suspend fun attempt(block: suspend () -> Int): Int = try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            if ((failure as? NoirHttpException)?.status == HTTP_SIGNED_OUT) throw failure
            // Without a connection every other chat would fail too, each after a long wait. That is nothing to review.
            if (failure is IOException && failure !is NoirHttpException) api.list()
            failures += failure.message.orEmpty()
            if (failure is NoirReviewException) {
                review += failure.chats
                items += failure.items
            }
            0
        }
        val covered = existing.filter { it.localId in localIds }.mapTo(mutableSetOf()) { it.remoteId }
        covered.addAll(localIds)
        var updated = 0
        // A chat that is unchanged on both sides needs no further request.
        val current = existing.filter { link ->
            link.revision != null && link.pending == null && link.revision == revisions[link.remoteId] &&
                link.stamp != null && runCatching { archive.change(link.localId) }.getOrNull() == link.stamp
        }.mapTo(mutableSetOf()) { it.localId }
        if (chats) for (id in localIds - current) updated += attempt { syncLocal(api, account, id) }
        if (chats) for (id in revisions.keys - covered) updated += attempt { syncRemote(api, account, id) }
        if (withLibrary) {
            updated += attempt { syncLibrary(api, account) }
            updated += attempt { syncSecrets(api, account) }
            updated += attempt { syncFaceFiles(api, account) }
        }
        if (failures.isNotEmpty()) {
            throw NoirReviewException(
                review, "$updated items synced. ${failures.size} operations need review. ${failures.first()}", items,
            )
        }
        return updated
    }

    private suspend fun operate(
        api: NoirSyncApi,
        account: String,
        localId: String? = null,
        remoteId: String? = null,
        keep: NoirKeep? = null,
    ): Int = withContext(Dispatchers.IO) {
        lock.withLock {
            val key = key(account)
            val bindings = load(key)
            val id = checkNotNull(localId ?: remoteId)
            var pair = bindings.firstOrNull { it.localId == localId || it.remoteId == remoteId }
                ?: NoirBinding(id, id)
            fun save(pair: NoirBinding) = save(key, bindings.filterNot {
                it.localId == pair.localId || it.remoteId == pair.remoteId
            } + pair)
            var pulled = false
            // A merge happens on NOIR during the upload. The second pass then fetches the result.
            repeat(3) {
                val here = archive.marker(pair.localId)
                val change = archive.change(pair.localId)
                val there = api.archiveState(pair.remoteId)
                if (pair.pending != null && pair.pending == there?.operation) {
                    pair = pair.accepted(there)
                    save(pair)
                }
                check(here != null || there != null) { "The conversation is no longer available." }
                fun requireAgreement(agreed: Boolean, message: String) {
                    if (!agreed) throw NoirReviewException(setOf(pair.localId, pair.remoteId), message)
                }
                requireAgreement(!pair.linked || (here != null && there != null),
                    "One copy was deleted. The remaining copy was kept. Unlink this chat to sync it again.")
                val choice = keep.takeUnless { pulled }
                val push = if (choice != null) {
                    check(here != null && there != null) { "This chat no longer has two copies to choose from." }
                    choice == NoirKeep.PHONE
                } else if (pair.revision == null) {
                    if (here != null && there != null) {
                        requireAgreement(
                            pair.confirmed > 0 && legacy.snapshot(pair.localId)?.messages == api.thread(pair.remoteId)?.messages,
                            "Both copies already contain history. Both copies were kept.",
                        )
                    }
                    here != null
                } else {
                    val deviceChanged = change != pair.stamp
                    if (!deviceChanged && there?.revision == pair.revision) return@withLock if (pulled) 1 else 0
                    deviceChanged
                }
                try {
                    if (push) {
                        val operation = UUID.randomUUID().toString().replace("-", "")
                        // With the last common revision as its base, NOIR can merge changes from both sides.
                        val base = if (choice != null || pair.revision == null) there?.revision else pair.revision
                        val expected = checkNotNull(change)
                        val sent = transfer.upload(api, pair.localId, pair.remoteId, checkNotNull(here), base, operation) {
                            pair = pair.copy(pending = operation, pendingStamp = expected)
                            save(pair)
                        }
                        pair = pair.accepted(sent.copy(operation = operation))
                        save(pair)
                        if (!sent.merged) return@withLock 1
                    } else {
                        val revision = try {
                            transfer.download(api, pair.remoteId, pair.localId, here)
                        } catch (failure: NoirHttpException) {
                            if (choice == null || failure.status != HTTP_CONFLICT) throw failure
                            // NOIR rewrote its history, so its version cannot carry the older branches.
                            transfer.download(api, pair.remoteId, pair.localId, here, native = true)
                        }
                        pair = pair.copy(stamp = archive.change(pair.localId), revision = revision,
                            pending = null, pendingStamp = null)
                        save(pair)
                        return@withLock 1
                    }
                } catch (failure: NoirHttpException) {
                    if (failure.status == HTTP_CONFLICT) requireAgreement(false, failure.message.orEmpty())
                    throw failure
                }
                pulled = true
            }
            error("This chat keeps changing. Sync it again later.")
        }
    }

    /** After a merge the phone holds its own upload, which NOIR remembers under the operation ID. */
    private fun NoirBinding.accepted(state: NoirArchiveRevision) = copy(
        stamp = pendingStamp, revision = if (state.merged) state.operation else state.revision,
        pending = null, pendingStamp = null,
    )

    /** The account ID is unique, so a server keeps its links when its address changes. */
    private fun key(account: String): String = "account:$account"

    private fun load(key: String): List<NoirBinding> =
        metadata.getString(key, null)?.let { Json.decodeFromString<List<NoirBinding>>(it) }.orEmpty()

    private fun save(key: String, bindings: List<NoirBinding>) {
        check(metadata.edit().putString(key, Json.encodeToString(bindings)).commit()) {
            "Could not save NOIR sync links on this device."
        }
        saves.update { it + 1 }
    }

    private companion object {
        const val HTTP_CONFLICT = 412
        const val HTTP_SIGNED_OUT = 401
    }
}
