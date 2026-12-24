package com.newoether.agora.update

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import com.newoether.agora.MainActivity
import com.newoether.agora.R
import com.newoether.agora.util.DebugLog
import com.newoether.agora.util.UpdateInfo
import java.io.File

/** Tells about updates that ended, or wait, while NOIR was not open. */
internal class UpdateNotifier(private val context: Context) {
    // Survives the end of the process, which is how a successful update looks from here.
    private val marker = File(context.noBackupFilesDir, "update/installing")

    fun installing(version: String) {
        runCatching { marker.parentFile?.mkdirs(); marker.writeText(version) }
    }

    fun notInstalled() { marker.delete() }

    /** Called by the new version. Silent if somebody else installed it. */
    fun updated() {
        val version = runCatching { marker.readText() }.getOrNull() ?: return
        marker.delete()
        UpdateFile(context).clear()
        show(context.getString(R.string.noir_update_done, version.take(40)), context.getString(R.string.noir_update_done_desc), open())
    }

    fun failed(reason: String) = show(context.getString(R.string.noir_update_failed), reason, open())

    fun security(info: UpdateInfo) = show(
        context.getString(R.string.noir_update_security_out, info.version.take(40)), context.getString(R.string.noir_update_security_out_desc),
        PendingIntent.getActivity(
            context, ID + 2, Intent(Intent.ACTION_VIEW, Uri.parse(info.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        ),
    )

    fun ready(question: Intent) = show(
        context.getString(R.string.noir_update_ready), context.getString(R.string.noir_update_ready_desc),
        PendingIntent.getActivity(context, ID, question, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
    )

    private fun open() = PendingIntent.getActivity(
        context, ID + 1,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun show(title: String, text: String, tap: PendingIntent) {
        try {
            val manager = context.getSystemService(NotificationManager::class.java)
            if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
                NotificationChannel(CHANNEL, context.getString(R.string.noir_updates), NotificationManager.IMPORTANCE_DEFAULT),
            )
            manager.notify(
                ID,
                NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(title).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
                    .setAutoCancel(true).setContentIntent(tap).build(),
            )
        } catch (error: Exception) { DebugLog.e("Update", "Notification failed", error) }
    }

    private companion object {
        const val CHANNEL = "app_updates"
        const val ID = 7411
    }
}
