package com.newoether.agora.update

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import com.newoether.agora.phone.PhonePrivilegedConnection
import com.newoether.agora.phone.phoneShellQuote
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Hands the checked file to Android. If that works, Android ends NOIR, so none of the three ways
 * normally returns: a normal return means that Android was asked and has not answered yet.
 */
internal class UpdateInstaller(private val context: Context) {
    private val shizuku by lazy { PhonePrivilegedConnection(context).apply { name = "update" } }

    fun shizukuReady() = shizuku.ready()
    suspend fun startShevery() = com.newoether.agora.phone.SheveryStarter(context).startIfNeeded()
    fun askShizuku() = runCatching { shizuku.request() }

    /** [mayEnd] is asked at the last moment, because copying the file takes a while. False if it said no. */
    suspend fun install(method: UpdateMethod, apk: File, mayEnd: () -> Boolean = { true }): Boolean = withContext(Dispatchers.IO) {
        if (!mayEnd()) return@withContext false
        when (method) {
            UpdateMethod.SYSTEM -> return@withContext system(apk, mayEnd)
            UpdateMethod.SHIZUKU -> try { answer(shizuku.install(apk)) } finally { shizuku.close() }
            UpdateMethod.ROOT -> answer(
                shizuku.command("root", "cat ${phoneShellQuote(apk.path)} | pm install -r -S ${apk.length()}", INSTALL_SECONDS)
                    .toString(Charsets.UTF_8),
            )
            UpdateMethod.BROWSER -> error("The browser installs nothing")
        }
        true
    }

    private fun answer(text: String) {
        if (!text.contains("Success")) throw UpdateRefused(text.trim().take(200))
    }

    private fun system(apk: File, mayEnd: () -> Boolean): Boolean {
        val installer = context.packageManager.packageInstaller
        // An unanswered question of an earlier try.
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(context.packageName)
            setSize(apk.length())
            // An app may replace itself without a question. Android decides whether it still asks.
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("noir", 0, apk.length()).use { output ->
                    apk.inputStream().use { it.copyTo(output, 64 * 1024) }
                    session.fsync(output)
                }
                if (!mayEnd()) {
                    session.abandon()
                    return false
                }
                // Android adds its answer to this intent, so it has to be mutable. It names its receiver.
                val mutable = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                val result = Intent(context, UpdateReceiver::class.java).setAction(UpdateReceiver.RESULT)
                session.commit(
                    PendingIntent.getBroadcast(context, id, result, PendingIntent.FLAG_UPDATE_CURRENT or mutable).intentSender,
                )
            }
        } catch (error: Exception) {
            runCatching { installer.abandonSession(id) }
            throw error
        }
        return true
    }

    companion object { const val INSTALL_SECONDS = 300L }
}

internal class UpdateRefused(message: String) : Exception(message)
