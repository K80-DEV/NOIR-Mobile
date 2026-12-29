package com.newoether.agora.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.net.toUri
import com.newoether.agora.MainActivity
import com.newoether.agora.R
import com.newoether.agora.automation.LongTask
import com.newoether.agora.automation.LongTaskWait
import com.newoether.agora.util.DebugLog

/** Tells the user that a long task is finished or waits, on this phone or on the NOIR server. */
internal object LongTaskNotifier {
    private const val CHANNEL_ID = "noir_long_tasks"
    private const val NOTIFICATION_ID = 7_340
    private const val TEXT_CHARS = 1000

    fun post(context: Context, task: LongTask, done: Boolean) {
        // The open chat shows it by itself.
        if (AppForegroundTracker.isInForeground) return
        val text = if (done) task.why.ifBlank { task.goal } else waitText(context, task)
        show(context, task.conversationId, done, null, text, "agora://conversation/${task.conversationId}")
    }

    /** From a push message. The chat is on the server, so a tap only opens the app. */
    fun postFromServer(context: Context, chat: String, done: Boolean, title: String, text: String) =
        show(context, "server-$chat", done, title.takeIf { it.isNotBlank() }, text, null)

    fun waitText(context: Context, task: LongTask): String = when (task.waits) {
        null -> ""
        LongTaskWait.BLOCKED -> task.why
        LongTaskWait.IDLE -> context.getString(R.string.long_task_why_idle)
        LongTaskWait.STEPS -> context.getString(R.string.long_task_why_steps)
        LongTaskWait.HOURS -> context.getString(R.string.long_task_why_hours)
        LongTaskWait.MODEL -> context.getString(R.string.long_task_why_model, task.why).trim().trimEnd(':', '\uff1a')
        LongTaskWait.STOPPED -> context.getString(R.string.long_task_why_stopped)
    }

    private fun show(context: Context, tag: String, done: Boolean, chat: String?, text: String, link: String?) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, context.getString(R.string.long_task_channel), NotificationManager.IMPORTANCE_HIGH),
        )
        val open = Intent(context, MainActivity::class.java).apply {
            if (link != null) {
                action = Intent.ACTION_VIEW
                data = link.toUri()
                putExtra(MainActivity.EXTRA_CONVERSATION_ID, tag)
            }
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val body = text.take(TEXT_CHARS)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(context.getString(if (done) R.string.long_task_done_title else R.string.long_task_waits_title))
            .setSubText(chat)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setSilent(com.newoether.agora.helper.HelperGate.allQuiet())
            .setContentIntent(
                PendingIntent.getActivity(
                    context, tag.hashCode(), open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()
        try {
            manager.notify(tag, NOTIFICATION_ID, notification)
        } catch (error: RuntimeException) {
            DebugLog.w("LongTaskNotifier", "Cannot show the notification", error)
        }
    }
}
