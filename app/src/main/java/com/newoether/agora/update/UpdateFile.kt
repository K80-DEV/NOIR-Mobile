package com.newoether.agora.update

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import com.newoether.agora.api.HttpClient
import com.newoether.agora.util.UpdateApk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

/** Downloads the APK of a release into NOIR's own storage and looks at what is in it. */
internal class UpdateFile(
    private val context: Context,
    private val http: OkHttpClient = HttpClient.client.newBuilder()
        .readTimeout(60, TimeUnit.SECONDS).callTimeout(0, TimeUnit.SECONDS).followSslRedirects(false).build(),
) {
    val file = File(context.noBackupFilesDir, "update/noir.apk")

    fun clear() { file.delete(); part().delete() }

    /** A complete file from an earlier try is used again. */
    suspend fun fetch(apk: UpdateApk, progress: (Float) -> Unit) = withContext(Dispatchers.IO) {
        if (file.length() == apk.size && apk.sha256 != null && hash(file) == apk.sha256) return@withContext
        clear()
        file.parentFile?.mkdirs()
        val part = part()
        try {
            val sha = MessageDigest.getInstance("SHA-256")
            val call = http.newCall(Request.Builder().url(apk.url.toHttpUrl()).build())
            coroutineContext.ensureActive()
            runInterruptible { call.execute() }.use { response ->
                if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
                response.body.byteStream().use { input ->
                    part.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var done = 0L
                        while (true) {
                            coroutineContext.ensureActive()
                            val count = input.read(buffer)
                            if (count < 0) break
                            done += count
                            if (done > apk.size) throw IOException("The file is larger than announced")
                            output.write(buffer, 0, count)
                            sha.update(buffer, 0, count)
                            progress(done.toFloat() / apk.size)
                        }
                        if (done != apk.size) throw IOException("The download is incomplete")
                    }
                }
            }
            if (apk.sha256 != null && sha.digest().hex() != apk.sha256) throw IOException("The checksum is wrong")
            if (!part.renameTo(file)) throw IOException("The file could not be saved")
        } finally { part.delete() }
    }

    /**
     * True only for a newer version of this app signed with the same key. Android checks this again.
     * Here it also keeps another app from being installed without a question by Shizuku or root.
     */
    fun isNewerNoir(): Boolean {
        val packages = context.packageManager
        val new = packages.getPackageArchiveInfo(file.path, FLAGS) ?: return false
        val own = packages.getPackageInfo(context.packageName, FLAGS)
        return new.packageName == context.packageName && new.code() > own.code() &&
            new.signers().isNotEmpty() && sameKey(own.signers(), new.signers())
    }

    private fun part() = File(file.path + ".part")

    private fun hash(of: File): String {
        val sha = MessageDigest.getInstance("SHA-256")
        of.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { val count = input.read(buffer); if (count < 0) break; sha.update(buffer, 0, count) }
        }
        return sha.digest().hex()
    }

    companion object {
        @Suppress("DEPRECATION")
        private val FLAGS = PackageManager.GET_SIGNATURES or
            if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else 0

        internal fun sameKey(own: Set<String>, new: Set<String>) = own.isNotEmpty() && new.containsAll(own)

        @Suppress("DEPRECATION")
        private fun PackageInfo.code() = if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()

        @Suppress("DEPRECATION")
        private fun PackageInfo.signers(): Set<String> {
            val info = if (Build.VERSION.SDK_INT >= 28) signingInfo else null
            // With a changed key the history holds the older ones as well.
            val found = if (info == null || Build.VERSION.SDK_INT < 28) signatures
            else if (info.hasMultipleSigners()) info.apkContentsSigners else info.signingCertificateHistory
            return found.orEmpty().filterNotNull().mapTo(mutableSetOf()) { it.toCharsString() }
        }

        private fun ByteArray.hex() = joinToString("") { "%02x".format(it) }
    }
}
