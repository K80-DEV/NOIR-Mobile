package com.newoether.agora.ears

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.StringRes
import androidx.core.app.NotificationCompat
import androidx.core.content.IntentCompat
import com.newoether.agora.MainActivity
import com.newoether.agora.NoirApplication
import com.newoether.agora.R
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Bluetooth devices that start listening, for example a car. */
internal object EarsCar {
    private const val ID = 7_362
    private const val CHANNEL = "ears_car"

    fun allowed(context: Context) = Build.VERSION.SDK_INT < 31 || context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    /** Address and name of what the phone is paired with. */
    @SuppressLint("MissingPermission")
    fun paired(context: Context): List<Pair<String, String>> = if (!allowed(context)) emptyList() else runCatching {
        context.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty().map { it.address to (it.name ?: it.address) }.sortedBy { it.second.lowercase() }
    }.getOrDefault(emptyList())

    /** If Android wants a tap before the microphone, or if [problem] is in the way. */
    fun offer(context: Context, name: String, @StringRes problem: Int? = null) {
        val manager = context.getSystemService(NotificationManager::class.java)
        // Heard or felt once: the user is about to drive off.
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.ears_car), NotificationManager.IMPORTANCE_HIGH))
        val tap = if (problem == null) {
            PendingIntent.getForegroundService(context, 1, Intent(context, EarsService::class.java).setAction(EarsService.START), PendingIntent.FLAG_IMMUTABLE)
        } else {
            PendingIntent.getActivity(context, ID, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        }
        val note = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_notification).setContentTitle(context.getString(R.string.ears_car_ready, name))
            .setContentText(context.getString(problem ?: R.string.ears_car_tap, name)).setContentIntent(tap).setAutoCancel(true).setTimeoutAfter(10 * 60_000L).build()
        runCatching { manager.notify(ID, note) }.onFailure { DebugLog.w("EarsCar", "No notification", it) }
    }

    private val links = HashMap<String, MutableSet<Int>>()

    /** Many devices have two connections, and one of them may end by itself. True if the device came, or if it is gone for good. */
    fun changed(address: String, transport: Int, here: Boolean): Boolean {
        val open = links.getOrPut(address) { mutableSetOf() }
        if (here) {
            open += transport
            return true
        }
        if (transport < 0) open.clear() else open.remove(transport)
        return open.isEmpty()
    }

    fun withdraw(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(ID)
}

/** Android calls it when a device connects or leaves, so nothing of NOIR has to run in between. Only the system can send these. */
class EarsCarReceiver : BroadcastReceiver() {
    @SuppressLint("MissingPermission")
    override fun onReceive(context: Context, intent: Intent) {
        val here = when (intent.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> true
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> false
            else -> return
        }
        val address = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)?.address ?: return
        if (!EarsCar.changed(address, intent.getIntExtra("android.bluetooth.device.extra.TRANSPORT", -1), here)) return
        val app = context.applicationContext as? NoirApplication ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            try {
                withTimeoutOrNull(9_000) { app.awaitContainer()?.ears?.let { if (here) it.arrived(address) else it.left(address) } }
            } finally {
                pending?.finish()
            }
        }
    }
}
