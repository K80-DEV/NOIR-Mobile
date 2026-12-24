package com.newoether.agora.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.IntentCompat
import com.newoether.agora.AgoraApplication
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Android's answers to the installer session, and the first start of the new version. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) return UpdateNotifier(context.applicationContext).updated()
        if (intent.action != RESULT) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_SUCCESS) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            try {
                val updater = (context.applicationContext as AgoraApplication).awaitContainer()?.appUpdater ?: return@launch
                val question = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                if (status == PackageInstaller.STATUS_PENDING_USER_ACTION && question != null) updater.confirm(question)
                else updater.refused(intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: "$status")
            } finally { pending.finish() }
        }
    }

    companion object { const val RESULT = "com.newoether.agora.action.UPDATE_RESULT" }
}
