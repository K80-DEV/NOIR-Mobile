package com.newoether.agora.sync.noir

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import com.newoether.agora.NoirApplication
import com.newoether.agora.MainActivity
import com.newoether.agora.R
import com.newoether.agora.service.AppForegroundTracker
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Shows command requests of the NOIR server as notifications while the app is not visible. */
internal object NoirApprovalNotifier {
    const val ACTION_APPROVE = "com.newoether.agora.action.NOIR_COMMAND_APPROVE"
    const val ACTION_DENY = "com.newoether.agora.action.NOIR_COMMAND_DENY"
    private const val TAG = "NoirApprovalNotifier"
    private const val CHANNEL_ID = "noir_command_approvals"
    private const val NOTIFICATION_ID = 7_321
    private const val SESSION_TAG = "noir-session"
    private const val SANDBOX_TAG = "noir-sandbox"
    private const val TEST_TAG = "noir-push"
    private const val FULL_CHARS = 240
    private const val FULL_LINES = 6

    fun start(scope: CoroutineScope, context: Context, connection: NoirConnection) {
        val app = context.applicationContext
        scope.launch {
            var shown = emptySet<String>()
            combine(connection.approvals, AppForegroundTracker.foreground) { waiting, visible ->
                if (visible) emptyList() else waiting
            }.collect { waiting ->
                val ids = waiting.mapTo(mutableSetOf()) { it.id }
                (shown - ids).forEach { cancel(app, it) }
                waiting.filter { it.id !in shown }.forEach { post(app, it) }
                shown = ids
            }
        }
        scope.launch {
            combine(connection.expired, AppForegroundTracker.foreground) { expired, visible -> expired && !visible }
                .collect { if (it) postExpired(app) else cancel(app, SESSION_TAG) }
        }
    }

    /** Whether a notification can show every character of the command. Otherwise the app must show it. */
    fun showsAll(preview: String): Boolean = preview.isNotEmpty() && preview.length <= FULL_CHARS && preview.lines().size <= FULL_LINES

    fun post(context: Context, request: NoirApproval, failed: Boolean = false) {
        val whole = showsAll(request.preview)
        val text = when {
            failed -> context.getString(R.string.noir_command_failed)
            whole -> request.preview
            else -> context.getString(R.string.noir_command_open)
        }
        val locked = builder(context).setContentText(context.getString(R.string.noir_command_open)).build()
        val builder = builder(context)
            .setContentText(text.lineSequence().first())
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            // The lock screen shows that something waits, but not what it is.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setPublicVersion(locked)
            .setContentTitle(context.getString(if (request.isLink) R.string.noir_link_title else R.string.noir_command_title))
            .setTimeoutAfter(request.left * 1000L)
        if (!failed) {
            // Before Android 12 a locked phone would send the answer without asking for the unlock.
            if (whole && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                builder.addAction(action(context, request.id, ACTION_APPROVE,
                    if (request.isLink) R.string.link_open_once else R.string.noir_command_approve))
            }
            builder.addAction(action(context, request.id, ACTION_DENY, R.string.noir_command_deny))
        }
        notify(context, request.id, builder)
    }

    /** Many files were deleted in the sandbox on one side. Nothing happens on the other until the user says so. */
    fun deletions(context: Context, count: Int) = if (count == 0) cancel(context, SANDBOX_TAG) else notify(context, SANDBOX_TAG,
        builder(context).setContentTitle(context.getString(R.string.sandbox_sync_many, count))
            .setContentText(context.getString(R.string.sandbox_sync_many_where)))

    /** The server sent this message only to show that push works. */
    fun postTest(context: Context) = notify(context, TEST_TAG,
        builder(context).setContentTitle(context.getString(R.string.noir_app_name))
            .setContentText(context.getString(R.string.noir_push_test_arrived)))

    fun postPushStopped(context: Context) {
        val text = context.getString(R.string.noir_push_stopped)
        notify(context, TEST_TAG, builder(context).setContentTitle(context.getString(R.string.noir_app_name))
            .setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text)))
    }

    private fun postExpired(context: Context) = notify(context, SESSION_TAG,
        builder(context).setContentTitle(context.getString(R.string.noir_app_name))
            .setContentText(context.getString(R.string.noir_signed_out)))

    fun cancel(context: Context, tag: String) =
        context.getSystemService(NotificationManager::class.java).cancel(tag, NOTIFICATION_ID)

    private fun builder(context: Context) = NotificationCompat.Builder(context, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(context.getString(R.string.noir_command_title))
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        .setAutoCancel(true)
        // A push message and the app itself may both show the same request.
        .setOnlyAlertOnce(true)
        .setContentIntent(openApp(context))

    private fun notify(context: Context, tag: String, builder: NotificationCompat.Builder) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID,
            context.getString(R.string.noir_command_channel), NotificationManager.IMPORTANCE_HIGH))
        try {
            manager.notify(tag, NOTIFICATION_ID, builder.build())
        } catch (failure: RuntimeException) {
            DebugLog.w(TAG, "Could not show a NOIR command request", failure)
        }
    }

    fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(context, NOTIFICATION_ID,
        Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** The request ID is part of the address, so a button can never answer a different request. */
    private fun action(context: Context, id: String, action: String, label: Int): NotificationCompat.Action =
        NotificationCompat.Action.Builder(0, context.getString(label), PendingIntent.getBroadcast(context, 0,
            Intent(action, Uri.Builder().scheme("noir-command").authority("request").appendPath(id).build(),
                context, NoirApprovalReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .setAuthenticationRequired(action == ACTION_APPROVE)
            .build()
}

/** Sends the answer given on a notification. Only this app can start it. */
class NoirApprovalReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val approve = when (intent.action) {
            NoirApprovalNotifier.ACTION_APPROVE -> true
            NoirApprovalNotifier.ACTION_DENY -> false
            else -> return
        }
        val id = intent.data?.lastPathSegment ?: return
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val answer = withTimeoutOrNull(ANSWER_MS) {
                    (context.applicationContext as? NoirApplication)?.awaitContainer()?.noir?.answer(id, approve)
                }
                if (answer == null || answer == NoirAnswer.FAILED) {
                    NoirApprovalNotifier.post(context, NoirApproval(id, "", "", ""), failed = true)
                } else {
                    NoirApprovalNotifier.cancel(context, id)
                }
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val ANSWER_MS = 8_000L
    }
}
