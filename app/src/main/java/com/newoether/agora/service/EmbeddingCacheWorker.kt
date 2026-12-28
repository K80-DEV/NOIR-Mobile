package com.newoether.agora.service

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import com.newoether.agora.NoirApplication
import com.newoether.agora.api.EmbeddingClient
import com.newoether.agora.api.LlamaEngine
import com.newoether.agora.api.ProviderDefaults
import com.newoether.agora.data.EmbeddingIndexer
import com.newoether.agora.data.providerReference
import com.newoether.agora.data.EmbeddingModelConfig
import com.newoether.agora.data.EmbeddingModelType
import com.newoether.agora.data.SettingsManager
import com.newoether.agora.data.local.ChatDatabase
import com.newoether.agora.data.local.EmbeddingEntity
import com.newoether.agora.data.local.IndexableMessage
import com.newoether.agora.data.local.ReconcileIndexableMessage
import com.newoether.agora.data.local.SEMANTIC_SOURCE_PREFIX_BYTES
import com.newoether.agora.data.local.SemanticConversationEntity
import com.newoether.agora.data.local.SemanticIndexLedgerEntity
import com.newoether.agora.data.local.commitSemanticEmbedding
import com.newoether.agora.data.local.semanticSourceFingerprint
import com.newoether.agora.data.replaceCustomProviderIdsForDisplay
import com.newoether.agora.util.Constants
import com.newoether.agora.util.DebugLog
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield

internal enum class EmbeddingCacheScheduleDecision {
    KEEP_NEW,
    APPEND_FOLLOWER,
    REPLACE_LEGACY_CHAIN,
    NO_OP,
}

internal fun shouldReuseReconciledEmbedding(
    embeddingId: Long?,
    dimension: Int?,
    embeddingBytes: Int?,
    existingFingerprint: String?,
    expectedFingerprint: String,
): Boolean {
    val validShape =
        dimension != null && dimension > 0 && dimension.toLong() * Float.SIZE_BYTES == embeddingBytes?.toLong()
    return embeddingId != null && validShape &&
        (existingFingerprint == null || existingFingerprint == expectedFingerprint)
}

internal fun embeddingCacheScheduleDecision(
    states: List<WorkInfo.State>,
): EmbeddingCacheScheduleDecision {
    val unfinished = states.filterNot(WorkInfo.State::isFinished)
    val runningCount = unfinished.count { it == WorkInfo.State.RUNNING }
    return when {
        unfinished.size > 2 || runningCount > 1 ->
            EmbeddingCacheScheduleDecision.REPLACE_LEGACY_CHAIN
        unfinished.any { it == WorkInfo.State.ENQUEUED || it == WorkInfo.State.BLOCKED } ->
            EmbeddingCacheScheduleDecision.NO_OP
        runningCount == 1 -> EmbeddingCacheScheduleDecision.APPEND_FOLLOWER
        else -> EmbeddingCacheScheduleDecision.KEEP_NEW
    }
}

private data class EmbeddingCandidate(
    val workRevision: Long?,
    val fingerprint: String,
    val message: IndexableMessage,
    val existingEmbeddingId: Long? = null,
)

/** The single durable consumer for one embedding model's semantic ledger work. */
class EmbeddingCacheWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    /** Vectors written by this run across both work kinds, so the projected count never regresses. */
    private var runEmbedded = 0
    private val progressLock = Mutex()
    private val repeated = RepeatedTexts()

    /** How many requests a provider gets at the same time. The phone itself works on one after the other. */
    internal var remoteRequests = 4
    private val pace by lazy { EmbeddingPace(remoteRequests) }

    // Tests replace these, because the native engine only loads on a phone.
    internal var embedLocally: suspend (List<String>, String) -> List<FloatArray?> = { texts, path -> LlamaEngine.computeEmbeddings(texts, path) }
    internal var localModelReady: (String) -> Boolean = { LlamaEngine.isModelReady(it) }

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        // Leave room for the current inference batch and the durable WorkManager handoff.
        val deadline = android.os.SystemClock.elapsedRealtime() + TimeUnit.MINUTES.toMillis(7)
        val modelId = inputData.getString(KEY_MODEL_ID)
        if (modelId.isNullOrBlank()) {
            DebugLog.w(TAG, "No model_id in input data")
            return@withContext Result.failure()
        }
        val container = (applicationContext as NoirApplication).awaitContainer()
            ?: return@withContext Result.retry()

        if (EmbeddingCacheGate.stopped(applicationContext, modelId)) return@withContext Result.success()
        cacheModel(
            modelId, container.database, container.settingsManager,
            sliceExpired = { android.os.SystemClock.elapsedRealtime() >= deadline },
        ) {
            // A newer revision or an exhausted work slice needs a fresh pass without backoff.
            EmbeddingCacheGate.admit(applicationContext, modelId) {
                schedule(modelId, WorkManager.getInstance(applicationContext))
            }
        }
    }

    internal suspend fun cacheModel(
        modelId: String,
        database: ChatDatabase,
        settingsManager: SettingsManager,
        sliceExpired: () -> Boolean = { false },
        continueWork: (suspend () -> Unit)? = null,
    ): Result {
        val model = settingsManager.embeddingModels.first().find { it.id == modelId }
            ?: return Result.success()
        val semanticDao = database.semanticIndexDao()

        val sliceEnded = sliceExpired
        // The model that search uses goes first: any other local model makes way for it.
        val active = model.type == EmbeddingModelType.LOCAL && settingsManager.activeEmbeddingModelId.first() == model.id
        val sliceExpired = { sliceEnded() || (!active && model.type == EmbeddingModelType.LOCAL && activeWaits) }

        return try {
            val ledger = semanticDao.getLedger(modelId) ?: return Result.success()
            if (!database.semanticMetadataDao().ensureMetadataState().complete) return Result.retry()
            val completed = if (ledger.state == SemanticIndexLedgerEntity.STATE_CURRENT) {
                true
            } else inTurn(model, active, sliceEnded) {
                val exactWorkCompleted = consumeExactWork(
                    sliceExpired = sliceExpired,
                    model = model,
                    settingsManager = settingsManager,
                    admittedRevision = ledger.sourceRevision,
                    expectedReconcileRevision = ledger.reconcileRevision,
                    database = database,
                )
                exactWorkCompleted && reconcileModel(
                    sliceExpired = sliceExpired,
                    model = model,
                    settingsManager = settingsManager,
                    admittedRevision = ledger.sourceRevision,
                    expectedReconcileRevision = ledger.reconcileRevision,
                    database = database,
                )
            }
            if (completed) {
                Result.success(workDataOf(KEY_FAILED to 0))
            } else {
                val latest = semanticDao.getLedger(modelId)
                val generationWasSuperseded = latest == null ||
                    latest.reconcileRevision != ledger.reconcileRevision
                if (latest?.state == SemanticIndexLedgerEntity.STATE_CURRENT || generationWasSuperseded) {
                    Result.success(workDataOf(KEY_FAILED to 0))
                } else if (continueWork != null &&
                    (sliceExpired() || latest?.sourceRevision != ledger.sourceRevision)
                ) {
                    continueWork()
                    Result.success(workDataOf(KEY_FAILED to 0))
                } else {
                    Result.retry()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            DebugLog.e(TAG, "Cache worker failed", error)
            val displayError = replaceCustomProviderIdsForDisplay(
                error.localizedMessage ?: "Unknown error",
                settingsManager.customProviders.first(),
            )
            Result.failure(workDataOf(KEY_ERROR to displayError))
        }
    }

    /**
     * Only one local model fits in memory. If two took turns batch by batch, each batch would load a whole model again,
     * so one keeps its turn until it is done or its time is up. False when the turn never came.
     */
    private suspend fun inTurn(
        model: EmbeddingModelConfig,
        active: Boolean,
        sliceExpired: () -> Boolean,
        work: suspend () -> Boolean,
    ): Boolean {
        if (model.type != EmbeddingModelType.LOCAL) return work()
        try {
            while ((!active && activeWaits) || !localTurn.tryLock()) {
                if (sliceExpired()) return false
                if (active) activeWaits = true
                delay(TURN_CHECK_MS)
            }
        } finally {
            if (active) activeWaits = false
        }
        try {
            return work()
        } finally {
            localTurn.unlock()
        }
    }

    private suspend fun consumeExactWork(
        sliceExpired: () -> Boolean,
        model: EmbeddingModelConfig,
        settingsManager: SettingsManager,
        admittedRevision: Long,
        expectedReconcileRevision: Long,
        database: ChatDatabase,
    ): Boolean {
        val semanticDao = database.semanticIndexDao()
        val workTotal = semanticDao.getWorkCountThroughRevision(model.id, admittedRevision)
        var processed = 0
        var afterRevision = 0L
        var afterMessageId = ""
        var embeddingConfigResolved = false
        var remoteConfig: Pair<String, String>? = null
        var complete = true
        if (workTotal > 0) {
            publishProgress(
                EmbeddingCacheProgress(
                    generationRevision = admittedRevision,
                    kind = EmbeddingCacheWorkKind.EXACT,
                    processed = runEmbedded,
                    total = workTotal,
                ),
            )
        }
        while (processed < workTotal) {
            currentCoroutineContext().ensureActive()
            if (sliceExpired()) return false
            if (semanticDao.getLedger(model.id)?.reconcileRevision != expectedReconcileRevision) {
                return false
            }
            val page = semanticDao.getWorkPage(
                modelId = model.id,
                maxSourceRevision = admittedRevision,
                afterSourceRevision = afterRevision,
                afterMessageId = afterMessageId,
                limit = model.batchSize.coerceIn(1, MAX_BATCH_SIZE) * parallel(model),
            )
            if (page.isEmpty()) break
            afterRevision = page.last().sourceRevision
            afterMessageId = page.last().messageId
            val candidates = mutableListOf<EmbeddingCandidate>()
            page.forEach { work ->
                currentCoroutineContext().ensureActive()
                val sourceFingerprint = work.sourceFingerprint
                if (sourceFingerprint == null) {
                    semanticDao.completeExactWork(work, System.currentTimeMillis())
                } else {
                    val text = semanticDao.getSearchableMessageText(work.messageId)
                    if (text != null && semanticSourceFingerprint(text) == sourceFingerprint) {
                        candidates += EmbeddingCandidate(
                            workRevision = work.sourceRevision,
                            fingerprint = sourceFingerprint,
                            message = IndexableMessage(work.messageId, text),
                        )
                    } else {
                        // A newer mutation either replaced this work row or made the source
                        // ineligible. Complete only the exact row we actually observed.
                        semanticDao.completeExactWork(work, System.currentTimeMillis())
                    }
                }
            }
            if (candidates.isNotEmpty() && !embeddingConfigResolved) {
                remoteConfig = resolveEmbeddingConfig(model, settingsManager)
                embeddingConfigResolved = true
            }
            val embedded = together(model, candidates.chunked(model.batchSize.coerceIn(1, MAX_BATCH_SIZE))) { batch ->
                if (
                    !embedCandidates(
                        model = model,
                        remoteConfig = remoteConfig,
                        candidates = batch,
                        database = database,
                        sliceExpired = sliceExpired,
                        expectedReconcileRevision = expectedReconcileRevision,
                    )
                ) 0 else batch.size
            }.sum()
            if (embedded < candidates.size) complete = false
            runEmbedded += embedded
            processed += page.size
            publishProgress(
                EmbeddingCacheProgress(
                    generationRevision = admittedRevision,
                    kind = EmbeddingCacheWorkKind.EXACT,
                    processed = runEmbedded.coerceAtMost(workTotal),
                    total = workTotal,
                ),
            )
            yield()
        }
        val latest = semanticDao.getLedger(model.id) ?: return true
        if (latest.reconcileRevision != expectedReconcileRevision) return false
        if (latest.state == SemanticIndexLedgerEntity.STATE_PENDING) {
            semanticDao.markCurrentAfterExactWork(
                modelId = model.id,
                sourceRevision = latest.sourceRevision,
                updatedAt = System.currentTimeMillis(),
            )
        }
        return complete && processed == workTotal
    }

    private suspend fun reconcileModel(
        sliceExpired: () -> Boolean,
        model: EmbeddingModelConfig,
        settingsManager: SettingsManager,
        admittedRevision: Long,
        expectedReconcileRevision: Long,
        database: ChatDatabase,
    ): Boolean {
        val semanticDao = database.semanticIndexDao()
        val metadataDao = database.semanticMetadataDao()
        val newest = ArrayDeque(metadataDao.getNewestConversationIds(NEWEST_CONVERSATIONS).chunked(NEWEST_PAGE_SIZE))
        val unfinished = hashSetOf<String>()
        var afterConversationId: String? = null
        while (true) {
            currentCoroutineContext().ensureActive()
            if (semanticDao.getLedger(model.id)?.reconcileRevision != expectedReconcileRevision) {
                return false
            }
            val conversationCursor = afterConversationId
            // Newest chats first, so that search is soon useful. Then whatever else is left, by ID.
            val ids = newest.removeFirstOrNull()
            val conversations = if (ids != null) {
                metadataDao.getDirtyConversationsByIds(model.id, ids).sortedBy { ids.indexOf(it.conversationId) }
            } else metadataDao.getDirtyConversations(
                modelId = model.id,
                afterConversationId = conversationCursor,
                limit = RECONCILE_CONVERSATION_PAGE_SIZE,
            )
            // The work-revision filter can hide newer exact rows. Admit these conversation
            // snapshots only before such work exists; later source changes fail their own fence.
            val pageLedger = semanticDao.getLedger(model.id) ?: return false
            if (pageLedger.reconcileRevision != expectedReconcileRevision ||
                pageLedger.sourceRevision != admittedRevision
            ) {
                return false
            }
            if (ids == null) {
                if (conversations.isEmpty()) break
                check((conversationCursor == null ||
                    conversations.first().conversationId.isAfterSqliteId(conversationCursor)) &&
                    conversations.zipWithNext().all { (previous, next) ->
                        next.conversationId.isAfterSqliteId(previous.conversationId)
                    }) {
                    "Semantic conversation reconciliation cursor did not advance"
                }
                afterConversationId = conversations.last().conversationId
            }
            val outcomes = together(model, conversations.filterNot { it.conversationId in unfinished }) { conversation ->
                val complete = reconcileConversation(
                    conversation, sliceExpired, model, settingsManager, admittedRevision, expectedReconcileRevision, database,
                )
                if (complete == false) synchronized(unfinished) { unfinished += conversation.conversationId }
                complete
            }
            if (outcomes.any { it == null }) return false
        }
        if (unfinished.isNotEmpty()) return false
        if (
            !semanticDao.completeReconcile(
                modelId = model.id,
                expectedReconcileRevision = expectedReconcileRevision,
                updatedAt = System.currentTimeMillis(),
            )
        ) {
            return false
        }
        val latest = semanticDao.getLedger(model.id) ?: return true
        return latest.state == SemanticIndexLedgerEntity.STATE_CURRENT &&
            latest.reconcileRevision == expectedReconcileRevision
    }

    /** True: indexed. False: something is missing. Null: stop, the time is up or newer work replaces this. */
    private suspend fun reconcileConversation(
        conversation: SemanticConversationEntity,
        sliceExpired: () -> Boolean,
        model: EmbeddingModelConfig,
        settingsManager: SettingsManager,
        admittedRevision: Long,
        expectedReconcileRevision: Long,
        database: ChatDatabase,
    ): Boolean? {
        val semanticDao = database.semanticIndexDao()
        val metadataDao = database.semanticMetadataDao()
        currentCoroutineContext().ensureActive()
        if (sliceExpired()) return null
        if (semanticDao.getLedger(model.id)?.reconcileRevision != expectedReconcileRevision) return null
        var embeddingConfigResolved = false
        var remoteConfig: Pair<String, String>? = null
        var afterMessageId: String? = null
        var conversationComplete = true
        while (conversation.cacheEligible && conversation.eligibleCount > 0) {
            currentCoroutineContext().ensureActive()
            if (semanticDao.getLedger(model.id)?.reconcileRevision != expectedReconcileRevision) {
                return null
            }
            val messageCursor = afterMessageId
            val messageIds = metadataDao.getConversationSourceIds(
                conversationId = conversation.conversationId,
                afterMessageId = messageCursor,
                limit = RECONCILE_SCAN_PAGE_SIZE,
            )
            if (messageIds.isEmpty()) break
            check((messageCursor == null || messageIds.first().isAfterSqliteId(messageCursor)) &&
                messageIds.zipWithNext().all { (previous, next) -> next.isAfterSqliteId(previous) }) {
                "Semantic reconciliation cursor did not advance"
            }
            afterMessageId = messageIds.last()
            val page = semanticDao.getReconcileMessagesByIds(
                modelId = model.id,
                maxWorkRevision = admittedRevision,
                messageIds = messageIds,
                sourcePrefixBytes = SEMANTIC_SOURCE_PREFIX_BYTES,
            )
            val candidates = mutableListOf<EmbeddingCandidate>()
            page.forEach { row ->
                currentCoroutineContext().ensureActive()
                val text = row.text
                val fingerprint = semanticSourceFingerprint(text)
                // Source mutations remove old embeddings transactionally. Reusing a valid
                // legacy row avoids rewriting its BLOB just to fill a nullable fingerprint.
                val reusable = shouldReuseReconciledEmbedding(
                    embeddingId = row.embeddingId,
                    dimension = row.dimension,
                    embeddingBytes = row.embeddingBytes,
                    existingFingerprint = row.embeddingFingerprint,
                    expectedFingerprint = fingerprint,
                )
                if (!reusable) candidates += row.toCandidate(fingerprint, text)
            }
            if (candidates.isNotEmpty() && !embeddingConfigResolved) {
                remoteConfig = resolveEmbeddingConfig(model, settingsManager)
                embeddingConfigResolved = true
            }
            val embeddingBatchSize = model.batchSize.coerceIn(1, MAX_BATCH_SIZE)
            val batches = together(model, candidates.chunked(embeddingBatchSize)) { batch ->
                currentCoroutineContext().ensureActive()
                if (sliceExpired() ||
                    semanticDao.getLedger(model.id)?.reconcileRevision != expectedReconcileRevision
                ) return@together null
                val embedded = embedCandidates(
                    model = model,
                    remoteConfig = remoteConfig,
                    candidates = batch,
                    database = database,
                    sliceExpired = sliceExpired,
                    expectedReconcileRevision = expectedReconcileRevision,
                )
                progressLock.withLock {
                    if (embedded) runEmbedded += batch.size
                    publishProgress(
                        EmbeddingCacheProgress(
                            generationRevision = admittedRevision,
                            kind = EmbeddingCacheWorkKind.RECONCILE,
                            processed = runEmbedded,
                            total = runEmbedded.coerceAtLeast(1),
                        ),
                    )
                }
                embedded
            }
            if (batches.any { it == null }) return null
            if (batches.any { it == false }) conversationComplete = false
            yield()
        }
        if (conversationComplete) {
            // Persist each completed conversation before advancing. A retry then reads only
            // dirty owners; concurrent mutations and re-cache requests fail this atomic fence.
            conversationComplete = metadataDao.markConversationIndexed(
                modelId = model.id,
                conversationId = conversation.conversationId,
                sourceRevision = conversation.sourceRevision,
                expectedReconcileRevision = expectedReconcileRevision,
            )
        }
        yield()
        return conversationComplete
    }

    private fun parallel(model: EmbeddingModelConfig) = if (model.type == EmbeddingModelType.LOCAL) 1 else remoteRequests

    /** Runs [work] for all items, for remote models several at a time. Null stops the rest. */
    private suspend fun <T, R> together(model: EmbeddingModelConfig, items: List<T>, work: suspend (T) -> R): List<R> {
        val most = parallel(model)
        val results = java.util.Collections.synchronizedList(ArrayList<R>(items.size))
        val waiting = java.util.concurrent.ConcurrentLinkedQueue(items.map { listOf(it) })
        val run: suspend () -> Unit = run@{
            while (true) {
                val result = work((waiting.poll() ?: return@run).single())
                results += result
                if (result == null) waiting.clear()
            }
        }
        if (most == 1 || items.size < 2) run() else coroutineScope { repeat(minOf(most, items.size)) { launch { run() } } }
        return results
    }

    // SQLite's BINARY text collation compares unsigned UTF-8 bytes, not UTF-16 chars.
    private fun String.isAfterSqliteId(previous: String): Boolean {
        val nextBytes = toByteArray(Charsets.UTF_8)
        val previousBytes = previous.toByteArray(Charsets.UTF_8)
        for (index in 0 until minOf(nextBytes.size, previousBytes.size)) {
            val comparison = (nextBytes[index].toInt() and 0xff)
                .compareTo(previousBytes[index].toInt() and 0xff)
            if (comparison != 0) return comparison > 0
        }
        return nextBytes.size > previousBytes.size
    }

    private suspend fun embedCandidates(
        model: EmbeddingModelConfig,
        remoteConfig: Pair<String, String>?,
        candidates: List<EmbeddingCandidate>,
        database: ChatDatabase,
        sliceExpired: () -> Boolean,
        expectedReconcileRevision: Long? = null,
    ): Boolean {
        if (candidates.isEmpty()) return true
        val texts = candidates.map { candidate ->
            candidate.message.text.take(Constants.MAX_EMBEDDING_TEXT_LENGTH)
        }
        val embeddings = repeated.embed(texts) { open ->
            if (model.type == EmbeddingModelType.LOCAL) embedLocally(open, model.localFilePath)
            else pace.send(sliceExpired) {
                val (apiKey, baseUrl) = requireNotNull(remoteConfig)
                EmbeddingClient.computeEmbeddings(
                    texts = open,
                    apiKey = apiKey,
                    model = model.remoteModelName,
                    baseUrl = baseUrl,
                )
            }
        } ?: return false
        if (embeddings.size != candidates.size) return false
        var complete = true
        candidates.forEachIndexed { index, candidate ->
            currentCoroutineContext().ensureActive()
            val embedding = embeddings[index]
            if (embedding == null || embedding.isEmpty() || embedding.any { !it.isFinite() }) {
                complete = false
                return@forEachIndexed
            }
            database.commitSemanticEmbedding(
                embedding = EmbeddingEntity(
                    id = candidate.existingEmbeddingId ?: 0L,
                    messageId = candidate.message.id,
                    modelId = model.id,
                    embedding = EmbeddingIndexer.floatsToBytes(embedding),
                    chunkText = candidate.message.text.take(Constants.MAX_CHUNK_TEXT_LENGTH),
                    dimension = embedding.size,
                    sourceFingerprint = candidate.fingerprint,
                ),
                expectedFingerprint = candidate.fingerprint,
                expectedWorkRevision = candidate.workRevision,
                expectedReconcileRevision = expectedReconcileRevision,
                completePendingWork = candidate.workRevision != null,
                updatedAt = System.currentTimeMillis(),
            )
            // A false commit means the source/work/reconcile generation was superseded. It is not
            // an embedding failure; the ledger already owns the newer work and this worker loops.
        }
        return complete
    }

    private fun ReconcileIndexableMessage.toCandidate(
        fingerprint: String,
        text: String,
    ): EmbeddingCandidate = EmbeddingCandidate(
        workRevision = null,
        fingerprint = fingerprint,
        message = IndexableMessage(id, text),
        existingEmbeddingId = embeddingId,
    )

    private suspend fun publishProgress(progress: EmbeddingCacheProgress) {
        setProgress(
            workDataOf(
                KEY_GENERATION_REVISION to progress.generationRevision,
                KEY_GENERATION_KIND to progress.kind.name,
                KEY_PROCESSED to progress.processed,
                KEY_WORK_TOTAL to progress.total,
                KEY_REMAINING to progress.remaining,
                KEY_PROGRESS_PERMILLE to progress.progressPermille,
            ),
        )
    }

    private suspend fun resolveEmbeddingConfig(
        model: EmbeddingModelConfig,
        settingsManager: SettingsManager,
    ): Pair<String, String>? {
        if (model.type == EmbeddingModelType.LOCAL) {
            check(localModelReady(model.localFilePath)) { "Local model file not found" }
            return null
        }
        val apiKey = model.remoteApiKey.ifBlank { resolveApiKey(settingsManager) ?: "" }
        check(apiKey.isNotBlank()) { "No API key configured" }
        return apiKey to model.remoteBaseUrl.ifBlank { resolveBaseUrl(settingsManager) }
    }

    private suspend fun resolveApiKey(settingsManager: SettingsManager): String? {
        val off = settingsManager.providerListStore.providersOff.first()
        val customs = settingsManager.customProviders.first()
        val keys = settingsManager.apiKeys.first().filter { providerReference(it.provider, customs) !in off }
        return keys.firstOrNull { ProviderDefaults.isOpenAiCompatibleEmbedding(it.provider) }?.key
            ?: keys.firstOrNull()?.key
    }

    private suspend fun resolveBaseUrl(settingsManager: SettingsManager): String =
        ProviderDefaults.openAiCompatibleBaseUrl(settingsManager.providerBaseUrls.first())

    companion object {
        const val KEY_MODEL_ID = "model_id"
        const val KEY_GENERATION_REVISION = "generation_revision"
        const val KEY_GENERATION_KIND = "generation_kind"
        const val KEY_PROCESSED = "processed"
        const val KEY_WORK_TOTAL = "work_total"
        const val KEY_REMAINING = "remaining"
        const val KEY_PROGRESS_PERMILLE = "progress_permille"
        const val KEY_FAILED = "failed"
        const val KEY_ERROR = "error"
        const val TAG = "EmbeddingCache"
        private const val MAX_BATCH_SIZE = 32
        private const val RECONCILE_CONVERSATION_PAGE_SIZE = 16
        /** Enough for nearly everyone; chats beyond that follow in any order. */
        private const val NEWEST_CONVERSATIONS = 10_000
        private const val NEWEST_PAGE_SIZE = 64
        private const val RECONCILE_SCAN_PAGE_SIZE = 128
        private const val RETRY_BACKOFF_SECONDS = 10L
        private const val LINEAR_RETRY_TAG = "embedding-cache-linear-v1"
        private const val TURN_CHECK_MS = 250L
        private val schedulingLock = Mutex()
        private val localTurn = Mutex()
        @Volatile private var activeWaits = false

        fun workNameFor(modelId: String) = "embedding_cache_$modelId"

        suspend fun schedule(
            modelId: String,
            workManager: WorkManager,
            onScheduled: (java.util.UUID) -> Unit = {},
        ) {
            require(modelId.isNotBlank())
            schedulingLock.withLock {
                val infos = workManager.getWorkInfosForUniqueWorkFlow(workNameFor(modelId)).first()
                infos.firstOrNull { !it.state.isFinished }?.id?.let(onScheduled)
                enqueueForDecision(
                    modelId = modelId,
                    workManager = workManager,
                    decision = embeddingCacheScheduleDecision(infos.map { it.state }),
                    onScheduled = onScheduled,
                )
            }
        }

        /** Collapses pre-v30 APPEND chains without creating work for an otherwise idle model. */
        suspend fun repairLegacyChain(
            modelId: String,
            workManager: WorkManager,
        ) {
            require(modelId.isNotBlank())
            schedulingLock.withLock {
                val infos = workManager.getWorkInfosForUniqueWorkFlow(workNameFor(modelId)).first()
                val delayedLegacyRetry = infos.none { it.state == WorkInfo.State.RUNNING } &&
                    infos.any { it.state == WorkInfo.State.ENQUEUED && it.runAttemptCount > 0 &&
                        LINEAR_RETRY_TAG !in it.tags }
                if (delayedLegacyRetry ||
                    embeddingCacheScheduleDecision(infos.map { it.state }) ==
                    EmbeddingCacheScheduleDecision.REPLACE_LEGACY_CHAIN
                ) {
                    enqueueForDecision(
                        modelId = modelId,
                        workManager = workManager,
                        decision = EmbeddingCacheScheduleDecision.REPLACE_LEGACY_CHAIN,
                    )
                }
            }
        }

        private suspend fun enqueueForDecision(
            modelId: String,
            workManager: WorkManager,
            decision: EmbeddingCacheScheduleDecision,
            onScheduled: (java.util.UUID) -> Unit = {},
        ) {
            if (decision == EmbeddingCacheScheduleDecision.NO_OP) return
            val request = OneTimeWorkRequestBuilder<EmbeddingCacheWorker>()
                .setInputData(workDataOf(KEY_MODEL_ID to modelId))
                .setBackoffCriteria(BackoffPolicy.LINEAR, RETRY_BACKOFF_SECONDS, TimeUnit.SECONDS)
                .addTag(TAG)
                .addTag(LINEAR_RETRY_TAG)
                .build()
            val policy = when (decision) {
                EmbeddingCacheScheduleDecision.KEEP_NEW -> ExistingWorkPolicy.KEEP
                EmbeddingCacheScheduleDecision.APPEND_FOLLOWER ->
                    ExistingWorkPolicy.APPEND_OR_REPLACE
                EmbeddingCacheScheduleDecision.REPLACE_LEGACY_CHAIN ->
                    ExistingWorkPolicy.REPLACE
                EmbeddingCacheScheduleDecision.NO_OP -> return
            }
            onScheduled(request.id)
            workManager.enqueueUniqueWork(workNameFor(modelId), policy, request).await()
        }
    }
}
