package com.newoether.agora.service

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import androidx.work.WorkerParameters
import com.newoether.agora.NoirApplication
import com.newoether.agora.R
import com.newoether.agora.data.cloud.CloudProblem
import com.newoether.agora.data.cloud.ServerProblem
import com.newoether.agora.ui.settings.datacontrol.cloudProblemText
import com.newoether.agora.ui.settings.datacontrol.serverProblemText
import com.newoether.agora.util.DebugLog
import java.util.concurrent.TimeUnit

/** Sends the newest automatic backup to Nextcloud or to the NOIR server. When Android stops it, the next run goes on with the parts that are missing. */
class CloudBackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val manager = (applicationContext as NoirApplication).awaitContainer()?.autoBackupManager ?: return Result.failure()
        try {
            setForeground(AutomationForegroundInfo.forAutoBackup(applicationContext))
        } catch (refused: IllegalStateException) {
            // Android does not always allow it from the background. Then there are ten minutes for each run.
            DebugLog.w("CloudBackup", "Without a foreground service: ${refused.javaClass.simpleName}")
        }
        if (inputData.getString(TARGET) == SERVER) {
            val problem = manager.sendToServer() ?: return Result.success()
            val lasting = problem !in setOf(ServerProblem.UNREACHABLE, ServerProblem.OTHER)
            if (lasting || runAttemptCount == TELL_AFTER) {
                manager.sendNotification(applicationContext.getString(R.string.server_backup_failed), applicationContext.getString(serverProblemText(problem)))
            }
            return if (lasting) Result.failure() else Result.retry()
        }
        val problem = manager.sendToCloud() ?: return Result.success()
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
        private const val TARGET = "target"
        const val NEXTCLOUD = "cloud_backup"
        const val SERVER = "server_backup"

        fun schedule(context: Context, wifiOnly: Boolean, target: String) {
            WorkManager.getInstance(context).enqueueUniqueWork(
                target, ExistingWorkPolicy.REPLACE,
                OneTimeWorkRequestBuilder<CloudBackupWorker>()
                    .setInputData(workDataOf(TARGET to target))
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED).build())
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
                    .build(),
            )
        }
    }
}
