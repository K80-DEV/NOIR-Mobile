package com.newoether.agora.service

import android.content.BroadcastReceiver
import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import com.newoether.agora.NoirApplication
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Re-arms task alarms after a reboot or app update. AlarmManager alarms do not survive either,
 * so on BOOT_COMPLETED / MY_PACKAGE_REPLACED we touch the scheduler — accessing the container
 * starts it, and it re-schedules from each task's persisted nextRunAt.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> {
                DebugLog.d("BootReceiver", "re-arming automation alarms after ${intent.action}")
                val pendingResult = goAsync()
                CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
                    try {
                        // First, because these need nothing else.
                        runCatching {
                            val reminders = com.newoether.agora.reminders.Reminders.of(context)
                            // Before the new ones, which make a sound.
                            if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) reminders.again()
                            reminders.due()
                            com.newoether.agora.planner.Planner.of(context).plan()
                        }.onFailure { DebugLog.w("BootReceiver", "The reminders were not set", it) }
                        val container = (context.applicationContext as NoirApplication)
                            .awaitContainer()
                        if (container == null) {
                            DebugLog.w(
                                "BootReceiver",
                                "Skipping alarm re-arm while database startup is blocked",
                            )
                            return@launch
                        }
                        val scheduler = container.automationScheduler
                        scheduler.start()
                        scheduler.refreshAndAwait(
                            recalculateForClockChange = intent.action == Intent.ACTION_TIME_CHANGED ||
                                intent.action == Intent.ACTION_TIMEZONE_CHANGED,
                        )
                        container.afterUpdate.goOn()
                        com.newoether.agora.sync.noir.NoirApprovalService.startIfNeeded(context, container.noir)
                    } catch (e: Exception) {
                        DebugLog.e("BootReceiver", "Failed to re-arm automation alarms", e)
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
        }
    }
}
