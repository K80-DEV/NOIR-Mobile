package com.newoether.agora.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.newoether.agora.R
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

/** Keeps the phone awake and the app alive while [ImportSession] works, and shows how far it is. */
class ImportService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var awake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val session = ImportSession.get(this)
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(
            CHANNEL_ID, getString(R.string.import_channel), NotificationManager.IMPORTANCE_LOW))
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(session.running.value ?: ImportSession.Running()),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
        awake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "NOIR:import")
            .apply { setReferenceCounted(false); acquire(MAX_AWAKE_MS) }
        scope.launch {
            session.running.takeWhile { it != null }
                .map { it!!.copy(progress = (it.progress * 100).toInt() / 100f, models = it.models?.copy(bytes = it.models.bytes shr 20 shl 20)) }
                .distinctUntilChanged().conflate()
                .collect {
                    manager.notify(NOTIFICATION_ID, notification(it))
                    delay(UPDATE_MS)
                }
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CANCEL) ImportSession.get(this).cancel()
        return START_NOT_STICKY
    }

    /** Android 15 allows such a service only for some hours a day. The import goes on as long as the app is alive. */
    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        scope.cancel()
        awake?.takeIf { it.isHeld }?.release()
        super.onDestroy()
    }

    private fun notification(state: ImportSession.Running): Notification {
        val models = state.models
        val percent = (state.shown.coerceIn(0f, 1f) * 100).toInt()
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(
                if (models == null) getString(if (state.exporting) R.string.exporting_label else R.string.importing_label)
                else getString(R.string.import_models_progress, models.name, models.number, models.count),
            )
            .setContentText("$percent%")
            .setProgress(100, percent, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .setContentIntent(ImportSession.openApp(this))
            .apply {
                if (state.canCancel) addAction(0, getString(R.string.cancel), PendingIntent.getService(
                    this@ImportService, NOTIFICATION_ID,
                    Intent(this@ImportService, ImportService::class.java).setAction(ACTION_CANCEL),
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ))
            }
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "noir_import"
        private const val NOTIFICATION_ID = 0x4e4f_4951
        private const val ACTION_CANCEL = "dev.k80.noir.CANCEL_IMPORT"
        private const val UPDATE_MS = 500L
        private const val MAX_AWAKE_MS = 6 * 60 * 60 * 1000L

        /** Without it the import still runs, but Android may end it when the user leaves the app. */
        internal fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, ImportService::class.java))
            } catch (e: RuntimeException) {
                DebugLog.w("ImportService", "Android did not allow the import service", e)
            }
        }
    }
}
