package com.newoether.agora.service

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.newoether.agora.NoirApplication
import com.newoether.agora.service.AutomationForegroundInfo.keepRunning
import com.newoether.agora.data.CustomProviderConfig
import com.newoether.agora.data.replaceCustomProviderIdsForDisplay
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.util.concurrent.TimeUnit

/** Runs one persisted Loop cycle under WorkManager foreground execution. */
class LoopWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    // Expedited work on API 26–30 asks for the notification before entering doWork.
    override suspend fun getForegroundInfo(): ForegroundInfo = AutomationForegroundInfo.forLoop(
        applicationContext, inputData.getString(KEY_CONVERSATION_ID).orEmpty(), id,
    )

    override suspend fun doWork(): Result {
        val conversationId = inputData.getString(KEY_CONVERSATION_ID)
            ?.takeIf { it.isNotBlank() }
            ?: return Result.failure()
        val scheduledAt = inputData.getLong(KEY_SCHEDULED_AT, 0L)
        var customProviders = emptyList<CustomProviderConfig>()

        return try {
            keepRunning(getForegroundInfo())
            val container = (applicationContext as NoirApplication)
                .awaitContainer()
                ?: return Result.failure(workDataOf(KEY_ERROR to "Database unavailable"))
            customProviders = container.settingsRepository.customProviders.value
            // A model-level Failure is a completed attempt: LoopManager counts it and schedules
            // the next cycle. Retrying it here could append a duplicate turn to the conversation.
            // Android stopped this worker in the middle of a step, for example because the connection was lost: the next step
            // of the long task begins now and not only when the timer set for that case rings.
            val again = runAttemptCount > 0 && container.loopManager.hurryLong(conversationId)
            var outcome = container.loopManager.executeByConversationId(conversationId, if (again) 0L else scheduledAt)
            // The steps of a long task follow on each other here. Between two alarms Android may wait for minutes.
            while (true) {
                val finished = outcome as? com.newoether.agora.automation.LoopManager.ExecutionResult.Finished ?: break
                val wait = finished.loop.nextFireAt - System.currentTimeMillis()
                if (!finished.loop.active || wait > STAY_MS || container.longTasks.working(conversationId) == null) break
                delay(wait.coerceAtLeast(0))
                outcome = container.loopManager.executeByConversationId(conversationId)
            }
            when (outcome) {
                is com.newoether.agora.automation.LoopManager.ExecutionResult.NotDue -> {
                    // An alarm should not normally fire early, but wall-clock changes can make it
                    // happen. The old one-shot has been consumed, so force a fresh arm.
                    container.automationScheduler.cancelLoop(conversationId)
                    container.automationScheduler.refreshAndAwait()
                }
                else -> Unit
            }
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            DebugLog.e(
                "LoopWorker",
                "Infrastructure failure for loop=$conversationId attempt=$runAttemptCount",
                e,
            )
            if (shouldRetry(runAttemptCount)) {
                Result.retry()
            } else {
                runCatching {
                    val container = (applicationContext as NoirApplication).awaitContainer()
                        ?: return@runCatching
                    customProviders = container.settingsRepository.customProviders.value
                    container.loopManager.deferAfterInfrastructureFailure(conversationId)
                }.onFailure { repairError ->
                    DebugLog.e("LoopWorker", "Failed to defer loop=$conversationId", repairError)
                }
                Result.failure(
                    workDataOf(
                        KEY_ERROR to replaceCustomProviderIdsForDisplay(
                            e.localizedMessage ?: e.javaClass.simpleName,
                            customProviders,
                        )
                    )
                )
            }
        }
    }

    companion object {
        private const val KEY_CONVERSATION_ID = "conversation_id"
        private const val KEY_SCHEDULED_AT = "scheduled_at"
        private const val KEY_ERROR = "error"
        internal const val MAX_RETRIES = 2
        private const val STAY_MS = 2 * 60_000L

        internal fun shouldRetry(runAttemptCount: Int): Boolean = runAttemptCount < MAX_RETRIES

        fun enqueue(context: Context, conversationId: String, scheduledAt: Long = 0L) {
            val appContext = context.applicationContext
            WorkManager.getInstance(appContext).enqueueUniqueWork(
                uniqueName(conversationId, scheduledAt),
                ExistingWorkPolicy.KEEP,
                request(conversationId, scheduledAt),
            )
        }

        fun cancel(context: Context, conversationId: String) {
            WorkManager.getInstance(context.applicationContext)
                .cancelAllWorkByTag(tag(conversationId))
        }

        private fun request(conversationId: String, scheduledAt: Long) =
            OneTimeWorkRequestBuilder<LoopWorker>()
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .setConstraints(AutomationForegroundInfo.executionConstraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30L, TimeUnit.SECONDS)
                .setInputData(
                    workDataOf(
                        KEY_CONVERSATION_ID to conversationId,
                        KEY_SCHEDULED_AT to scheduledAt,
                    )
                )
                .addTag(tag(conversationId))
                .build()

        private fun uniqueName(conversationId: String, scheduledAt: Long): String =
            "loop_${conversationId}_$scheduledAt"

        private fun tag(conversationId: String): String = "loop_$conversationId"
    }
}
