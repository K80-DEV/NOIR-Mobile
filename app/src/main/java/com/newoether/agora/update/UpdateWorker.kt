package com.newoether.agora.update

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.newoether.agora.AgoraApplication
import com.newoether.agora.R
import com.newoether.agora.service.AutomationForegroundInfo
import com.newoether.agora.util.DebugLog
import java.util.concurrent.TimeUnit

/** Looks for a version that may be installed automatically. Exists only while something of that is turned on. */
class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val updater = (applicationContext as AgoraApplication).awaitContainer()?.appUpdater ?: return Result.success()
        val info = updater.due() ?: return Result.success()
        // A download and a backup can take longer than Android allows in the background.
        runCatching {
            setForeground(
                AutomationForegroundInfo.create(
                    applicationContext, applicationContext.getString(R.string.noir_update_running),
                    AutomationForegroundInfo.notificationId("app-update"),
                ),
            )
        }.onFailure {
            if (it is kotlinx.coroutines.CancellationException) throw it
            DebugLog.w("Update", "No foreground service: ${it.message}")
        }
        return if (updater.automatic(info) || runAttemptCount >= 3) Result.success() else Result.retry()
    }

    companion object {
        private const val NAME = "app_update"

        fun schedule(context: Context, on: Boolean) {
            val work = WorkManager.getInstance(context)
            if (!on) { work.cancelUniqueWork(NAME); return }
            val request = PeriodicWorkRequestBuilder<UpdateWorker>(6, TimeUnit.HOURS)
                .setConstraints(
                    Constraints.Builder().setRequiredNetworkType(NetworkType.UNMETERED).setRequiresBatteryNotLow(true).build(),
                )
                .setBackoffCriteria(BackoffPolicy.LINEAR, 20, TimeUnit.MINUTES)
                .build()
            work.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
