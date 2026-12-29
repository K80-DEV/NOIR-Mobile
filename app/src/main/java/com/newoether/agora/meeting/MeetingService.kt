package com.newoether.agora.meeting

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.newoether.agora.data.AgentName
import com.newoether.agora.NoirApplication
import com.newoether.agora.R
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Keeps the app running while it records or writes down a meeting, with the screen off or another app open. */
class MeetingService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching: Job? = null
    private var awake: PowerManager.WakeLock? = null

    private var last = 0

    private data class Shown(val recording: Boolean, val paused: Boolean, val stage: Stage?, val percent: Int, val waiting: Int, val notes: Boolean = false)

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        last = startId
        val meetings = source(this)
        if (meetings == null || !meetings.busy) {
            // Android wants to see a notification first, even from a service that has nothing to do.
            if (intent?.action == null) show(Shown(false, false, null, 0, 0))
            if (watching?.isActive != true) stopSelf(startId)
            return START_NOT_STICKY
        }
        when (intent?.action) {
            PAUSE -> meetings.pause()
            GO_ON -> runCatching { meetings.goOn() }.onFailure { DebugLog.w("MeetingService", "Could not go on recording", it) }
            MARK -> meetings.mark()
            STOP -> meetings.stop()
        }
        if (watching?.isActive != true) watch(meetings)
        return START_NOT_STICKY
    }

    private fun watch(meetings: Meetings) {
        if (awake == null) awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "noir:meeting").apply { acquire(LONGEST_MS) }
        show(shown(meetings.recording.value, meetings.working.value))
        watching = scope.launch {
            combine(meetings.recording, meetings.working, ::shown).distinctUntilChanged().collect { now ->
                if (!now.recording && now.stage == null) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    // Not if the next one has begun in the meantime.
                    stopSelf(last)
                } else show(now)
            }
        }
    }

    private fun shown(recording: Recording?, working: Map<String, Working>): Shown {
        val now = working.values.maxByOrNull { it.stage.ordinal + it.done }
        return Shown(recording != null, recording?.paused == true, now?.stage, ((now?.done ?: 0f) * 100).toInt(), working.size, recording?.notes == true)
    }

    private fun show(now: Shown) {
        var type = 0
        if (Build.VERSION.SDK_INT >= 34) type = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        if (Build.VERSION.SDK_INT >= 30 && now.recording && ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
        }
        try {
            try {
                ServiceCompat.startForeground(this, ID, notification(now), type)
            } catch (refused: SecurityException) {
                // In the background only the ears may have the microphone, and they have it. This still has to show itself.
                if (type and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE == 0) throw refused
                ServiceCompat.startForeground(this, ID, notification(now), type and ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE.inv())
            }
        } catch (failure: RuntimeException) {
            DebugLog.w("MeetingService", "Android refused the notification", failure)
            stopSelf()
        }
    }

    private fun notification(now: Shown): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.meeting_title), NotificationManager.IMPORTANCE_LOW),
        )
        val open = Intent(this, MeetingActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val builder = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(PendingIntent.getActivity(this, ID, open, PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true).setSilent(true).setOnlyAlertOnce(true).setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (now.recording) {
            builder.setContentTitle(if (now.notes && !now.paused) getString(R.string.ears_on_notes, AgentName.current ?: "Noir") else getString(if (now.paused) R.string.meeting_paused else R.string.meeting_recording)).setContentText(getString(R.string.meeting_title))
            builder.addAction(0, getString(if (now.paused) R.string.meeting_go_on else R.string.meeting_pause), action(if (now.paused) GO_ON else PAUSE))
            if (!now.paused) builder.addAction(0, getString(R.string.meeting_mark), action(MARK))
            builder.addAction(0, getString(R.string.meeting_stop), action(STOP))
        } else {
            builder.setContentTitle(getString(R.string.meeting_writing)).setProgress(100, now.percent, now.stage == Stage.PREPARING || now.stage == Stage.FINISHING)
            now.stage?.let { builder.setContentText(getString(it.label)) }
        }
        return builder.build()
    }

    private fun action(name: String) = PendingIntent.getService(this, 0, Intent(this, MeetingService::class.java).setAction(name), PendingIntent.FLAG_IMMUTABLE)

    override fun onDestroy() {
        awake?.let { if (it.isHeld) it.release() }
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        internal var source: (Context) -> Meetings? = { runCatching { (it.applicationContext as NoirApplication).requireContainer().meetings }.getOrNull() }
        private const val ID = 7_353
        private const val CHANNEL = "meetings"
        private const val LONGEST_MS = 16 * 3_600_000L
        private const val PAUSE = "com.newoether.agora.action.MEETING_PAUSE"
        private const val GO_ON = "com.newoether.agora.action.MEETING_GO_ON"
        private const val MARK = "com.newoether.agora.action.MEETING_MARK"
        private const val STOP = "com.newoether.agora.action.MEETING_STOP"

        /** Without it everything still works as long as the app stays open. */
        internal fun start(context: Context) {
            runCatching { ContextCompat.startForegroundService(context, Intent(context, MeetingService::class.java)) }
                .onFailure { DebugLog.w("MeetingService", "Could not keep running in the background", it) }
        }
    }
}

internal val Stage.label: Int
    get() = when (this) {
        Stage.PREPARING -> R.string.meeting_stage_preparing
        Stage.CLEANING -> R.string.meeting_stage_cleaning
        Stage.VOICES -> R.string.meeting_stage_voices
        Stage.TEXT -> R.string.meeting_stage_text
        Stage.FINISHING -> R.string.meeting_stage_finishing
    }
