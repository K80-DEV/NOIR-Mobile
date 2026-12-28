package com.newoether.agora.phone

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.newoether.agora.util.SecretCrypto
import kotlin.coroutines.resume
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku

/**
 * Shizuku, and Shevery which was made from it. Both send NOIR the same kind of connection, so everything after that is the same.
 * Only the system may send it (see the provider in the manifest). NOIR never asks an app for it, because any app could answer.
 */
internal enum class PrivilegeApp(val packageName: String, val page: String) {
    SHIZUKU("moe.shizuku.privileged.api", "https://shizuku.rikka.app/download/"),
    SHEVERY("com.hamondev.shevery", "https://github.com/HmnDev-Tech/shevery/releases"),
    ;

    fun isInstalled(context: Context) = runCatching { context.packageManager.getApplicationInfo(packageName, 0) }.isSuccess

    fun launch(context: Context): Intent? = context.packageManager.getLaunchIntentForPackage(packageName)

    companion object {
        const val GUIDE = "https://shizuku.rikka.app/guide/setup/"

        fun running() = runCatching { Shizuku.pingBinder() }.getOrDefault(false)

        /** One that runs under another name is found by its connection. */
        fun available(context: Context) = running() || entries.any { it.isInstalled(context) }
    }
}

/** Starts Shevery when NOIR needs it. For that, the user copies a token from Shevery. */
internal class SheveryStarter(private val context: Context) {
    private val stored = context.getSharedPreferences("shevery", Context.MODE_PRIVATE)

    val isOn get() = stored.contains(TOKEN)
    val wasRefused get() = stored.getBoolean(REFUSED, false)

    /** Null turns it off. False if the phone could not protect the token: then nothing changes. */
    fun set(token: String?): Boolean {
        val secret = token?.trim()?.takeIf(String::isNotEmpty)?.let(SecretCrypto::encrypt)
        if (secret != null && !SecretCrypto.isEncrypted(secret)) return false
        stored.edit().clear().apply { if (secret != null) putString(TOKEN, secret) }.apply()
        return true
    }

    /** Returns when the connection is there, or after a while without one. */
    suspend fun startIfNeeded() {
        // Shevery shows a warning for each wrong token, so a refused one is not sent again.
        if (PrivilegeApp.running() || !isOn || wasRefused || !PrivilegeApp.SHEVERY.isInstalled(context)) return
        val token = SecretCrypto.decrypt(stored.getString(TOKEN, null).orEmpty()).ifEmpty { return }
        when (withTimeoutOrNull(ANSWER_MS) { send(token) }) {
            Activity.RESULT_OK -> withTimeoutOrNull(START_MS) { while (!PrivilegeApp.running()) delay(250) }
            Activity.RESULT_CANCELED -> stored.edit().putBoolean(REFUSED, true).apply()
            else -> Unit
        }
    }

    private suspend fun send(token: String): Int = suspendCancellableCoroutine { waiting ->
        val answer = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) { if (waiting.isActive) waiting.resume(resultCode) }
        }
        val start = Intent("com.hamondev.shevery.action.START_SERVER")
            .setClassName(PrivilegeApp.SHEVERY.packageName, "com.hamondev.shevery.tasker.PluginReceiver")
            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND or Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
            .putExtra("auth", token)
        // Nobody answered if it is still this one.
        context.sendOrderedBroadcast(start, null, answer, null, Activity.RESULT_FIRST_USER, null, null)
    }

    private companion object {
        const val TOKEN = "token"
        const val REFUSED = "refused"
        const val ANSWER_MS = 10_000L
        const val START_MS = 20_000L
    }
}
