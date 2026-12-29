package com.newoether.agora.ears

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.newoether.agora.MainActivity
import com.newoether.agora.NoirApplication
import com.newoether.agora.R
import com.newoether.agora.applock.AppLock
import com.newoether.agora.data.AgentName
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/** Keeps the microphone while NOIR waits for the name, and shows that it does the whole time. */
class EarsService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching: Job? = null
    private var awake: PowerManager.WakeLock? = null
    private var shown = false
    private var last = 0

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        last = startId
        if (intent?.action == START) {
            // A tap on the notification for the car. NOIR itself may not run yet, and Android does not wait.
            show(EarsState(EarsState.Phase.LISTENING), AgentName.current ?: "Noir")
            scope.launch {
                val ears = (application as NoirApplication).awaitContainer()?.ears
                if (ears?.began() != true) end()
            }
            return START_NOT_STICKY
        }
        val ears = source(this)
        when (intent?.action) {
            STOP -> ears?.stop()
            SAVE -> scope.launch { ears?.order(Order.SAVE) }
        }
        val state = ears?.state?.value ?: EarsState()
        if (!state.on) {
            // Android wants to see a notification first, even from a service that has nothing to do.
            if (intent?.action == null) show(state, ears?.name.orEmpty())
            end()
            return START_NOT_STICKY
        }
        if (watching?.isActive == true) return START_NOT_STICKY
        if (!see(ears!!, state)) { ears.stop(R.string.ears_refused); end(); return START_NOT_STICKY }
        awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "noir:ears").apply { acquire(LONGEST_MS) }
        watching = scope.launch {
            ears.state.map { it.copy(until = 0, problem = null) }.distinctUntilChanged().collect { if (!it.on) end() else see(ears, it) }
        }
        return START_NOT_STICKY
    }

    /** The ears go on if Android only refuses the camera. */
    private fun see(ears: Ears, state: EarsState): Boolean {
        if (show(state, ears.name)) return true
        if (!state.eyes || !state.ears || !show(state.copy(eyes = false), ears.name)) return false
        ears.blinded()
        return true
    }

    private fun end() {
        // Android ends apps whose service was refused the microphone and never showed a notification.
        if (!shown) runCatching {
            ServiceCompat.startForeground(this, ID, notification(EarsState(), ""), if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0)
        }.onFailure { DebugLog.w("EarsService", "Not even a notification", it) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        // Not if it was started again in the meantime.
        stopSelf(last)
    }

    private fun show(state: EarsState, name: String): Boolean {
        var type = 0
        if (Build.VERSION.SDK_INT >= 30) {
            if (state.ears) type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            if (state.eyes) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        }
        return try {
            ServiceCompat.startForeground(this, ID, notification(state, name), type)
            running = state.on && state.ears
            shown = true
            true
        } catch (failure: RuntimeException) {
            DebugLog.w("EarsService", "Android refused the microphone or the camera", failure)
            false
        }
    }

    private fun notification(state: EarsState, name: String): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, getString(R.string.ears_title), NotificationManager.IMPORTANCE_LOW),
        )
        val open = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        fun action(what: String) = PendingIntent.getService(this, 0, Intent(this, EarsService::class.java).setAction(what), PendingIntent.FLAG_IMMUTABLE)
        val builder = NotificationCompat.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(title(state), name))
            .setContentText(getString(if (state.ears) R.string.ears_on_desc else R.string.ears_eyes_note, name))
            .setContentIntent(PendingIntent.getActivity(this, ID, open, PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true).setSilent(true).setOnlyAlertOnce(true).setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(0, getString(R.string.ears_stop), action(STOP))
        if (state.recording) builder.addAction(0, getString(R.string.ears_save), action(SAVE))
        if (state.on && state.ears && !state.trusted && source(this)?.preferences?.settings?.value?.locked == WhileLocked.ONCE && AppLock.available(this)) {
            builder.addAction(0, getString(R.string.ears_trust), PendingIntent.getActivity(this, 1, EarsTrustActivity.intent(this), PendingIntent.FLAG_IMMUTABLE))
        }
        return builder.build()
    }

    private fun title(state: EarsState) = when {
        state.recording -> R.string.ears_recording
        state.phase == EarsState.Phase.PAUSED -> R.string.ears_paused
        !state.ears -> R.string.ears_only_eyes
        state.notes -> R.string.ears_on_notes
        state.eyes -> R.string.ears_on_eyes
        else -> R.string.ears_on
    }

    override fun onDestroy() {
        running = false
        awake?.let { if (it.isHeld) it.release() }
        scope.cancel()
        // Android or the user ended the service: without it the microphone would only bring silence.
        source(this)?.stop()
        super.onDestroy()
    }

    companion object {
        internal var source: (Context) -> Ears? = { runCatching { (it.applicationContext as NoirApplication).requireContainer().ears }.getOrNull() }

        /** While it runs, a voice chat needs no service of its own, which Android would refuse in the background. */
        @Volatile
        var running = false
            private set
        private const val ID = 7_361
        private const val CHANNEL = "ears"
        private const val STOP = "com.newoether.agora.action.EARS_STOP"
        private const val SAVE = "com.newoether.agora.action.EARS_SAVE"
        internal const val START = "com.newoether.agora.action.EARS_START"
        private const val LONGEST_MS = 24 * 3_600_000L

        internal fun start(context: Context): Boolean =
            runCatching { ContextCompat.startForegroundService(context, Intent(context, EarsService::class.java)) }
                .onFailure { DebugLog.w("EarsService", "Android refused the service", it) }.isSuccess
    }
}
