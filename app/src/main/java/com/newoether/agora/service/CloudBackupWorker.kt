package com.newoether.agora.service

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.newoether.agora.AgoraApplication
import com.newoether.agora.R
import com.newoether.agora.data.cloud.CloudProblem
import com.newoether.agora.ui.settings.datacontrol.cloudProblemText
import com.newoether.agora.util.DebugLog
import java.util.concurrent.TimeUnit

/** Sends the newest automatic backup to Nextcloud. When Android stops it, the next run goes on with the parts that are missing. */
class CloudBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val manager = (applicationContext as AgoraApplication).awaitContainer()?.autoBackupManager ?: return Result.failure()
        try {
            setForeground(AutomationForegroundInfo.forAutoBackup(applicationContext))
        } catch (refused: IllegalStateException) {
            // Android does not always allow it from the background. Then there are ten minutes for each run.
            DebugLog.w("CloudBackup", "Without a foreground service: ${refused.javaClass.simpleName}")
        }
        val problem = manager.cloud.sendNewest() ?: return Result.success()
        // These do not get better by themselves. The next backup tries again.
        val lasting = problem in setOf(CloudProblem.LOGIN, CloudProblem.SPACE, CloudProblem.NOT_ENCRYPTED)
        if (lasting || runAttemptCount == TELL_AFTER) {
            manager.sendNotification(
                applicationContext.getString(R.string.cloud_failed),
                cloudProblemText(applicationContext, manager.cloud.state.value).orEmpty(),
            )
        }
        return if (lasting) Result.failure() else Result.retry()
    }

    companion object {
        /** With the growing pauses, that is after about an hour. */
        private const val TELL_AFTER = 6

        fun schedule(context: Context, wifiOnly: Boolean) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                "cloud_backup", ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<CloudBackupWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                    .build(),
            )
        }
    }
}
