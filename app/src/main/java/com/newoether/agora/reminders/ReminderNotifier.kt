package com.newoether.agora.reminders

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import com.newoether.agora.R
import com.newoether.agora.util.DebugLog
import com.newoether.agora.planner.Planner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

internal class ReminderNotifier(private val context: Context) {
    private val alarms get() = context.getSystemService(AlarmManager::class.java)
    private val manager get() = context.getSystemService(NotificationManager::class.java)

    fun arm(time: Long?) {
        val intent = press("next", DUE)
        if (time == null) { alarms.cancel(intent); return }
        try {
            if (exact(context)) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, intent) else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, intent)
        } catch (taken: SecurityException) {
            DebugLog.w("Reminders", "Android allows no exact alarm any more", taken)
            alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, time, intent)
        }
    }

    fun show(reminder: Reminder) = show(reminder, quiet = false)

    fun show(reminder: Reminder, quiet: Boolean) {
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, ReminderActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_notification).setContentTitle(reminder.text)
            .setContentText(reminder.from.ifEmpty { context.getString(R.string.reminders_title) }).setStyle(NotificationCompat.BigTextStyle().setBigContentTitle(reminder.text).bigText(reminder.from))
            .setContentIntent(open).setAutoCancel(false).setCategory(NotificationCompat.CATEGORY_REMINDER).setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setSilent(quiet)
            .addAction(0, context.getString(R.string.reminders_done), press(reminder.id, DONE))
            .addAction(0, context.getString(R.string.reminders_hour), press(reminder.id, HOUR))
            .addAction(0, context.getString(R.string.reminders_tomorrow), press(reminder.id, TOMORROW))
        try {
            manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.reminders_title), NotificationManager.IMPORTANCE_HIGH))
            manager.notify(reminder.id, ID, builder.build())
        } catch (refused: RuntimeException) {
            DebugLog.w("Reminders", "The notification was not shown", refused)
        }
    }

    fun hide(id: String) = manager.cancel(id, ID)

    private fun press(id: String, what: String) = PendingIntent.getBroadcast(
        context, 0, Intent(context, ReminderReceiver::class.java).setAction(what).setData(Uri.fromParts("noir-reminder", id, null)), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    internal companion object {
        private const val CHANNEL = "noir_reminders"
        private const val ID = 7422
        const val DUE = "com.newoether.agora.reminders.DUE"
        const val DONE = "com.newoether.agora.reminders.DONE"
        const val HOUR = "com.newoether.agora.reminders.HOUR"
        const val TOMORROW = "com.newoether.agora.reminders.TOMORROW"

        /** Without it, Android may bring them some minutes late. */
        fun exact(context: Context) = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
    }
}

/** The alarm, and the buttons in the notification. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.data?.schemeSpecificPart ?: return
        val result = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                val reminders = Reminders.of(context)
                when (intent.action) {
                    ReminderNotifier.DUE -> { reminders.due(); Planner.of(context).plan() }
                    ReminderNotifier.DONE -> Planner.of(context).run { answered(reminders.done(id)); plan() }
                    ReminderNotifier.HOUR -> reminders.later(id, reminders.here().plusHours(1))
                    ReminderNotifier.TOMORROW -> reminders.later(id, Reminders.morning(reminders.here().toLocalDate().plusDays(1)))
                }
            } catch (failure: Exception) {
                DebugLog.w("Reminders", "A reminder did not work", failure)
            } finally {
                result.finish()
            }
        }
    }
}
