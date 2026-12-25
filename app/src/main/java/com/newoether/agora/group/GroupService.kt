package com.newoether.agora.group

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.newoether.agora.AgoraApplication
import com.newoether.agora.R
import com.newoether.agora.service.AppForegroundTracker
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Whether the user is there. Closing the app and locking the phone both count as leaving. */
internal class GroupPresence(private val away: () -> Unit, private val back: () -> Unit) {
    private var closed = false
    private var locked = false
    private var gone = false

    fun closed(value: Boolean) { closed = value; settle() }
    fun locked(value: Boolean) { locked = value; settle() }

    private fun settle() {
        val now = closed || locked
        if (now == gone) return
        gone = now
        if (now) away() else back()
    }
}

/**
 * Keeps the app running while one's own AI is online in a group, or this phone hosts one. It shows
 * what is allowed right now, asks what the AI wants to do, and notices when the user leaves.
 */
class GroupService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var chats: GroupChats? = null
    private val asked = mutableSetOf<String>()
    private var last: List<Any?>? = null
    private var awake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private val foreground: (Boolean) -> Unit = { if (it) chats?.presence?.closed(false) }

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = lock()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(RUNNING, getString(R.string.group_channel), NotificationManager.IMPORTANCE_LOW))
        manager.createNotificationChannel(NotificationChannel(ASKS, getString(R.string.group_ask_channel), NotificationManager.IMPORTANCE_HIGH))
        ServiceCompat.startForeground(
            this, ID, base(RUNNING).setContentTitle(getString(R.string.group_title)).build(),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        ContextCompat.registerReceiver(this, screen, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_SCREEN_ON); addAction(Intent.ACTION_USER_PRESENT)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        scope.launch {
            val groups = source(this@GroupService)
            if (groups == null) { stopSelf(); return@launch }
            chats = groups
            AppForegroundTracker.addListener(foreground)
            while (groups.needed) { lock(); show(groups); delay(if (groups.seats.value.any { it.view.value.asks.isNotEmpty() }) 500 else 1_000) }
            stopSelf()
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_OFF -> chats?.allOff()
            ACTION_REVOKE -> chats?.revokeAll()
            ACTION_CLOSE -> chats?.let { groups -> groups.home.groups.value.values.filter { it.open }.forEach { groups.home.open(it.id, false) } }
        }
        // Android may start it again after the app was ended: the AI is off then, but a hosted group goes on.
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) { chats?.presence?.closed(true) }

    override fun onDestroy() {
        AppForegroundTracker.removeListener(foreground)
        runCatching { unregisterReceiver(screen) }
        hold(false)
        // Without this service nobody would notice that the user left.
        chats?.let { groups -> groups.allOff(); groups.presence.closed(false); groups.presence.locked(false) }
        asked.forEach { getSystemService(NotificationManager::class.java).cancel(it, ID) }
        scope.cancel()
        super.onDestroy()
    }

    /** A phone without a lock counts as locked while its screen is off. */
    private fun lock() {
        val guard = getSystemService(KeyguardManager::class.java)
        val lit = getSystemService(PowerManager::class.java).isInteractive
        chats?.presence?.locked(if (guard.isDeviceSecure) guard.isDeviceLocked else !lit)
        hold(!lit)
    }

    /** With the screen off the phone would sleep, and neither count the minute nor answer as host. */
    @Suppress("DEPRECATION")
    private fun hold(on: Boolean) {
        val hosts = chats?.home?.anyOpen == true
        if (!on) {
            awake?.takeIf { it.isHeld }?.release(); awake = null
            wifi?.takeIf { it.isHeld }?.release(); wifi = null
            return
        }
        if (awake?.isHeld != true && (hosts || awake == null)) {
            awake = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "noir:group")
                .apply { setReferenceCounted(false); acquire(if (hosts) HOST_AWAKE_MS else GroupSeat.GONE_MS + 30_000) }
        }
        if (hosts && wifi == null) {
            wifi = (applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "noir:group").apply { setReferenceCounted(false); acquire() }
        }
    }

    private fun base(channel: String) = NotificationCompat.Builder(this, channel).setSmallIcon(R.drawable.ic_notification).setContentIntent(opens(this, null))

    private fun show(groups: GroupChats) {
        val views = groups.seats.value.map { it.view.value }
        val online = views.filter { it.ai != AiState.OFF }
        val hosted = groups.home.groups.value.values.filter { it.open }
        val offAt = online.mapNotNull { it.offAt }.minOrNull()
        val time = SystemClock.elapsedRealtime()
        val lines = online.map { view ->
            val allowed = view.grants.joinToString(", ") { "${getString(it.kind.label)} ${minutes(it.until - time)}" }
            if (allowed.isEmpty()) getString(R.string.group_notice_online, view.seat.ai, view.seat.title)
            else getString(R.string.group_notice_allowed, view.seat.ai, view.seat.title, allowed)
        } + hosted.map { getString(R.string.group_notice_hosts, it.title) }
        val state = listOf(lines, offAt, online.any { it.grants.isNotEmpty() })
        if (state != last && lines.isNotEmpty()) {
            last = state
            getSystemService(NotificationManager::class.java).notify(ID, running(lines, offAt?.let { it - time }, online, hosted.isNotEmpty()))
        }
        ask(groups, views)
    }

    private fun running(lines: List<String>, left: Long?, online: List<GroupView>, hosts: Boolean): Notification {
        val title = when {
            left != null -> getString(R.string.group_notice_leaving)
            online.isNotEmpty() -> getString(R.string.group_notice_title)
            else -> getString(R.string.group_notice_open)
        }
        // The lock screen does not say which group.
        val outside = base(RUNNING).setContentTitle(title).build()
        return base(RUNNING).setContentTitle(title).setContentText(lines.first()).setOngoing(true).setOnlyAlertOnce(true)
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE).setPublicVersion(outside)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .apply {
                if (left != null) setWhen(System.currentTimeMillis() + left).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
                else setShowWhen(false)
                if (online.isNotEmpty()) addAction(0, getString(R.string.group_set_offline), command(ACTION_OFF))
                if (online.any { it.grants.isNotEmpty() }) addAction(0, getString(R.string.group_stop_allowing), command(ACTION_REVOKE))
                if (hosts) addAction(0, getString(R.string.group_close), command(ACTION_CLOSE))
            }.build()
    }

    private fun command(action: String) =
        PendingIntent.getService(this, 0, Intent(this, GroupService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** What the AI wants to do, unless its group is on the screen anyway. */
    private fun ask(groups: GroupChats, views: List<GroupView>) {
        val manager = getSystemService(NotificationManager::class.java)
        val open = views.filter { it.seat.id != groups.visible.value }.flatMap { view -> view.asks.map { view to it } }
        (asked - open.map { it.second.id }.toSet()).forEach { manager.cancel(it, ID); asked -= it }
        for ((view, ask) in open) {
            if (!asked.add(ask.id)) continue
            // A cut text could hide the important part, so then it is only answered in the app.
            val whole = ask.text.length <= 300 && ask.text.lines().size <= 6
            val text = if (whole) ask.text else getString(R.string.group_ask_open)
            val builder = base(ASKS).setContentTitle(getString(R.string.group_ask_title, view.seat.ai, getString(ask.kind.label)))
                .setContentText(text.lineSequence().first()).setStyle(NotificationCompat.BigTextStyle().bigText(text)).setSubText(view.seat.title)
                .setPriority(NotificationCompat.PRIORITY_HIGH).setAutoCancel(true).setVisibility(NotificationCompat.VISIBILITY_SECRET)
                .setContentIntent(opens(this, view.seat.id)).setTimeoutAfter(maxOf(1_000, ask.until - SystemClock.elapsedRealtime()))
            if (whole) builder.addAction(answer(view.seat.id, ask.id, true))
            manager.notify(ask.id, ID, builder.addAction(answer(view.seat.id, ask.id, false)).build())
        }
    }

    private fun answer(seat: String, ask: String, yes: Boolean) = NotificationCompat.Action.Builder(
        0, getString(if (yes) R.string.group_allow_once else R.string.group_refuse),
        PendingIntent.getBroadcast(
            this, 0,
            // The question is part of the address, so a button can never answer a different one.
            Intent(if (yes) ACTION_YES else ACTION_NO, Uri.Builder().scheme("noir-group").authority("ask").appendPath(seat).appendPath(ask).build(), this, GroupAnswerReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        ),
    ).setAuthenticationRequired(true).build()

    companion object {
        /** Tests bring their own groups. */
        internal var source: suspend (Context) -> GroupChats? = { (it.applicationContext as AgoraApplication).awaitContainer()?.groups }
        private const val RUNNING = "group_running"
        private const val ASKS = "group_ask"
        private const val ID = 7_341
        private const val HOST_AWAKE_MS = 12 * 3_600_000L
        private const val ACTION_OFF = "com.newoether.agora.action.GROUP_OFF"
        private const val ACTION_REVOKE = "com.newoether.agora.action.GROUP_REVOKE"
        private const val ACTION_CLOSE = "com.newoether.agora.action.GROUP_CLOSE"
        internal const val ACTION_YES = "com.newoether.agora.action.GROUP_YES"
        internal const val ACTION_NO = "com.newoether.agora.action.GROUP_NO"

        /** Works while the app is visible. Android refuses it otherwise, and then nothing keeps running. */
        internal fun startIfNeeded(context: Context) {
            val groups = (context.applicationContext as? AgoraApplication)?.let { runCatching { it.requireContainer().groups }.getOrNull() } ?: return
            if (!groups.needed) return
            runCatching { ContextCompat.startForegroundService(context, Intent(context, GroupService::class.java)) }
                .onFailure {
                    DebugLog.w("GroupService", "Could not keep the group running", it)
                    groups.allOff()
                }
        }

        internal fun opens(context: Context, seat: String?): PendingIntent = PendingIntent.getActivity(
            context, 0,
            Intent(context, GroupActivity::class.java).apply {
                if (seat != null) data = Uri.Builder().scheme("noir-group").authority("seat").appendPath(seat).build()
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        internal fun minutes(left: Long): String = "${maxOf(1, (left + 59_999) / 60_000)} min"
    }
}

/** The buttons on a question. Only this app can start it, and it does nothing while the phone is locked. */
class GroupAnswerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val yes = when (intent.action) {
            GroupService.ACTION_YES -> true
            GroupService.ACTION_NO -> false
            else -> return
        }
        val (seat, ask) = intent.data?.pathSegments?.takeIf { it.size == 2 } ?: return
        if (yes && context.getSystemService(KeyguardManager::class.java).isDeviceLocked) return
        val groups = runCatching { (context.applicationContext as AgoraApplication).requireContainer().groups }.getOrNull()
        groups?.find(seat)?.answer(ask, yes)
    }
}

internal val GroupKind.label: Int
    get() = when (this) {
        GroupKind.WEB -> R.string.group_kind_web
        GroupKind.MEMORY -> R.string.group_kind_memory
        GroupKind.FILES -> R.string.group_kind_files
        GroupKind.COMMANDS -> R.string.group_kind_commands
        GroupKind.SERVICES -> R.string.group_kind_services
        GroupKind.PERSONAL -> R.string.group_kind_personal
        GroupKind.ALL -> R.string.group_kind_all
    }
