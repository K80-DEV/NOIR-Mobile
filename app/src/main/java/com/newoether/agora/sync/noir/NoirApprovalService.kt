package com.newoether.agora.sync.noir

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.newoether.agora.AgoraApplication
import com.newoether.agora.R
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Keeps the app running so that [NoirConnection] can receive command requests while the app is
 * closed. The user turns it on and off. It stops itself once there is nothing to wait for.
 */
class NoirApprovalService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(NotificationChannel(
            CHANNEL_ID, getString(R.string.noir_connection_channel), NotificationManager.IMPORTANCE_MIN))
        val stop = PendingIntent.getService(this, NOTIFICATION_ID,
            Intent(this, NoirApprovalService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        ServiceCompat.startForeground(this, NOTIFICATION_ID,
            NotificationCompat.Builder(this, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(getString(R.string.noir_app_name))
                .setContentText(getString(R.string.noir_connection_active))
                .setOngoing(true)
                .setContentIntent(NoirApprovalNotifier.openApp(this))
                .addAction(0, getString(R.string.noir_connection_stop), stop)
                .build(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
        scope.launch {
            val noir = (application as AgoraApplication).awaitContainer()?.noir
            noir?.awaitRestored()
            if (noir != null) combine(noir.account, noir.background, noir.mayApprove, noir.pushReady) { account, on, may, push ->
                account != null && on && may && !push
            }.first { needed -> !needed }
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) scope.launch {
            (application as AgoraApplication).awaitContainer()?.noir?.setBackground(false) ?: stopSelf()
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL_ID = "noir_connection"
        private const val NOTIFICATION_ID = 7_322
        private const val ACTION_STOP = "com.newoether.agora.action.NOIR_CONNECTION_STOP"

        /** Call while the app is visible or the phone has just started. Android refuses it otherwise. */
        internal suspend fun startIfNeeded(context: Context, noir: NoirConnection) {
            noir.awaitRestored()
            if (noir.account.value == null || !noir.background.value || !noir.mayApprove.value || noir.pushReady.value) return
            runCatching { ContextCompat.startForegroundService(context, Intent(context, NoirApprovalService::class.java)) }
                .onFailure { DebugLog.w("NoirApprovalService", "Could not keep the NOIR connection open", it) }
        }
    }
}
