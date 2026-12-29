package com.newoether.agora.helper

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/** Looks at the mailboxes from time to time, and wakes the helper when a quiet time ends. */
class HelperWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val service = HelperGate.await(applicationContext) ?: return Result.success()
        return if (service.check() || runAttemptCount >= 3) Result.success() else Result.retry()
    }

    internal companion object {
        private const val MAIL = "helper_mail"
        private const val WAKE = "helper_wake"
        private val ONLINE = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

        /** 0: there is no mailbox to look at. */
        fun schedule(context: Context, minutes: Int) {
            val work = WorkManager.getInstance(context)
            if (minutes == 0) { work.cancelUniqueWork(MAIL); return }
            work.enqueueUniquePeriodicWork(
                MAIL, ExistingPeriodicWorkPolicy.UPDATE,
                PeriodicWorkRequestBuilder<HelperWorker>(minutes.coerceAtLeast(15).toLong(), TimeUnit.MINUTES).setConstraints(ONLINE)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 2, TimeUnit.MINUTES).build(),
            )
        }

        fun wakeAt(context: Context, time: Long) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                WAKE, ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<HelperWorker>().setInitialDelay((time - System.currentTimeMillis()).coerceAtLeast(0) + 2000, TimeUnit.MILLISECONDS)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 2, TimeUnit.MINUTES).build(),
            )
        }
    }
}
