package com.newoether.agora.assistant

import android.content.ComponentName
import android.content.Context
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationManagerCompat

/**
 * Lets the assistant look at open message notifications when the user asks. Android only starts it
 * after the user allowed it on Android's own page. Nothing is noted when notifications arrive.
 */
class NoirNotificationService : NotificationListenerService() {
    override fun onListenerConnected() {
        connected = this
    }

    override fun onListenerDisconnected() = leave()

    override fun onDestroy() {
        leave()
        super.onDestroy()
    }

    private fun leave() {
        if (connected === this) connected = null
    }

    internal companion object {
        @Volatile private var connected: NoirNotificationService? = null

        fun isAllowed(context: Context) = context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)

        /** What is open now, or null while Android has not connected the service. */
        fun open(context: Context): List<StatusBarNotification>? {
            if (!isAllowed(context)) return null
            val service = connected
            if (service == null) requestRebind(ComponentName(context, NoirNotificationService::class.java))
            return try {
                service?.activeNotifications?.toList()
            } catch (_: SecurityException) {
                null
            }
        }
    }
}
