package com.newoether.agora.data

import android.app.NotificationManager
import android.os.Build
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import com.newoether.agora.MainActivity
import com.newoether.agora.R
import com.newoether.agora.data.cloud.CloudBackup
import com.newoether.agora.data.cloud.CloudProblem
import com.newoether.agora.data.cloud.ServerBackup
import com.newoether.agora.data.cloud.ServerProblem
import com.newoether.agora.service.CloudBackupWorker
import com.newoether.agora.sync.noir.NoirConnection
import com.newoether.agora.util.DebugLog
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal class BackupFailed(val trouble: BackupTrouble, cause: Throwable? = null) : java.io.IOException(trouble.name, cause)

enum class BackupResult { NOT_DUE, SUCCESS, FAILED }

class AutoBackupManager internal constructor(
    private val context: Context,
    private val settingsManager: SettingsManager,
    private val memoryManager: MemoryManager,
    private val skillManager: SkillManager,
    private val noir: () -> NoirConnection? = { null },
) {
    companion object {
        /** Cross-instance Mutex — ensures Worker and ChatViewModel instances don't race. */
        private val backupMutex = Mutex()
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "auto_backup"

        internal fun troubleText(trouble: BackupTrouble): Int = when (trouble) {
            BackupTrouble.FOLDER -> R.string.backup_trouble_folder
            BackupTrouble.NOTHING -> R.string.backup_trouble_nothing
            BackupTrouble.SPACE -> R.string.backup_trouble_space
            BackupTrouble.PASSWORD -> R.string.backup_trouble_password
            BackupTrouble.OTHER -> R.string.backup_trouble_other
        }

        internal fun troubleOf(error: Throwable): BackupTrouble {
            val causes = generateSequence(error) { it.cause }.take(8).toList()
            return causes.firstNotNullOfOrNull { (it as? BackupFailed)?.trouble }
                ?: if (causes.any { (it as? android.system.ErrnoException)?.errno == android.system.OsConstants.ENOSPC || "ENOSPC" in it.message.orEmpty() }) BackupTrouble.SPACE
                else BackupTrouble.OTHER
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Copies in the user's Nextcloud. With a scope of its own, because [destroy] runs when a screen closes. */
    internal val cloud by lazy {
        CloudBackup(
            CloudBackup.preferences(context), CoroutineScope(SupervisorJob() + Dispatchers.IO),
            newest = ::newestBackup, open = ::openBackup,
            schedule = { wifiOnly -> CloudBackupWorker.schedule(context, wifiOnly, CloudBackupWorker.NEXTCLOUD) },
        )
    }

    /** Copies on the user's NOIR server. */
    internal val server by lazy {
        ServerBackup(
            ServerBackup.preferences(context), CoroutineScope(SupervisorJob() + Dispatchers.IO),
            account = { noir()?.run { awaitRestored(); account.value } },
            failed = { account, failure -> noir()?.checkSession(account, failure) },
            newest = ::newestBackup, open = ::openBackup,
            schedule = { wifiOnly -> CloudBackupWorker.schedule(context, wifiOnly, CloudBackupWorker.SERVER) },
            folder = ServerBackup.folder(context),
        )
    }

    internal val status get() = settingsManager.backupPreferenceStore.status

    private suspend fun newestBackup(): BackupEntry? {
        val directory = settingsManager.backupPreferenceStore.snapshot().directory.trim()
        return withContext(Dispatchers.IO) { resolveBackupTarget(directory)?.entries()?.let(::newestCompleteBackup) }
    }

    private fun openBackup(entry: BackupEntry) =
        context.contentResolver.openInputStream(entry.uri) ?: throw java.io.FileNotFoundException(entry.name)

    // ── Public API ────────────────────────────────────────────

    /**
     * Check if a backup is due and perform it if so.
     * Safe to call concurrently from any thread/coroutine — companion Mutex
     * guarantees exactly one backup runs at a time across all instances.
     */
    suspend fun checkAndBackup(): BackupResult = checkAndBackup(now = false)

    internal suspend fun sendToCloud(): CloudProblem? = cloud.sendEncrypted(::encrypts) { checkAndBackup(now = true) == BackupResult.SUCCESS }

    internal suspend fun sendToServer(): ServerProblem? = server.sendEncrypted(::encrypts) { checkAndBackup(now = true) == BackupResult.SUCCESS }

    /** A backup by hand that goes to the server. */
    internal fun backUpToServer() = server.backUpNow { encrypts() && checkAndBackup(now = true) == BackupResult.SUCCESS }

    /** With [now], a backup is made even if none is due, and the caller sends it. */
    private suspend fun checkAndBackup(now: Boolean): BackupResult = backupMutex.withLock {
        val config = try {
            settingsManager.backupPreferenceStore.snapshot()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            DebugLog.e("AutoBackup", "Backup settings unavailable", error)
            return BackupResult.FAILED
        }
        val time = System.currentTimeMillis()
        if (!now && !config.due(time)) return BackupResult.NOT_DUE
        val backup = performBackup(config) ?: return BackupResult.FAILED
        runCatching { settingsManager.saveLastBackupTimestamp(time) }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
        if (backup.export.sandboxBusy) {
            sendNotification(context.getString(R.string.auto_backup_title), context.getString(R.string.backup_sandbox_busy))
        } else if (backup.export.missingResourceCount > 0) {
            sendMissingResourceNotification(backup.export.missingResourceCount)
        } else {
            withContext(Dispatchers.IO) { cleanupOldBackups(backup.target, config) }
        }
        if (!now) {
            cloud.backupMade()
            server.backupMade()
        }
        BackupResult.SUCCESS
    }

    /** A backup of its own before an update, whatever the schedule says. False if it is not complete. */
    suspend fun backupBeforeUpdate(keep: Int): Boolean = backupMutex.withLock {
        val config = try {
            settingsManager.backupPreferenceStore.snapshot()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            DebugLog.e("AutoBackup", "Backup settings unavailable", error)
            return false
        }
        val backup = performBackup(config, UPDATE_BACKUP_PREFIX) ?: return false
        if (backup.export.sandboxBusy) return false
        withContext(Dispatchers.IO) {
            runCatching { surplusUpdateBackups(backup.target.entries(), keep).forEach(backup.target::delete) }
                .onFailure { DebugLog.e("AutoBackup", "Failed to clean up update backups", it) }
        }
        true
    }

    // Worker preflight only. Read failures propagate so WorkManager can retry.
    suspend fun isBackupDue(): Boolean =
        settingsManager.backupPreferenceStore.snapshot().due(System.currentTimeMillis())

    internal suspend fun encrypts(): Boolean = settingsManager.backupPreferenceStore.snapshot().storedPassword.isNotEmpty()

    fun destroy() {
        scope.cancel()
    }

    // ── Private ───────────────────────────────────────────────

    private data class BackupOutcome(
        val export: DataExporter.ExportResult,
        val target: AutoBackupTarget,
    )

    private suspend fun performBackup(config: BackupSettingsSnapshot, prefix: String = NOIR_BACKUP_PREFIX): BackupOutcome? =
        com.newoether.agora.service.WorkInProgress.during { writeBackup(config, prefix) }

    /** The one before an update is told of every time, because the user waits for it. */
    private suspend fun failed(error: Throwable, prefix: String) {
        val trouble = troubleOf(error)
        DebugLog.e("AutoBackup", "Backup failed: $trouble", error)
        val tell = prefix != NOIR_BACKUP_PREFIX ||
            try { settingsManager.backupPreferenceStore.saveFailure(trouble, System.currentTimeMillis()) } catch (_: java.io.IOException) { true }
        if (tell) sendNotification(context.getString(R.string.auto_backup_failed_title), context.getString(troubleText(trouble)))
    }

    private suspend fun writeBackup(config: BackupSettingsSnapshot, prefix: String): BackupOutcome? =
        withContext(Dispatchers.IO) {
            try {
                val target = resolveBackupTarget(config.directory.trim())
                val password = try { config.password() } catch (error: Exception) { throw BackupFailed(BackupTrouble.PASSWORD, error) }
                val baseline = target.baseline()
                try {
                    exportBackup(target, baseline, config.categories, prefix, password)
                } finally {
                    target.releaseBaseline(baseline)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                failed(e, prefix)
                null
            } catch (e: OutOfMemoryError) {
                failed(e, prefix)
                null
            }
        }

    private suspend fun exportBackup(
        target: AutoBackupTarget,
        baseline: File?,
        selection: String,
        prefix: String,
        password: String?,
    ): BackupOutcome {
        val categoryKeys = selection
            .split(",").map { it.trim() }.filter { it.isNotBlank() }.toSet()

        val categories = categoryKeys
            .mapNotNull { DataExporter.ExportCategory.fromManifestKey(it) }
            .toSet()

        if (categories.isEmpty()) throw BackupFailed(BackupTrouble.NOTHING)

        // Honor the user's auto-backup category selection, including API keys (the dialog
        // shows an explicit warning when that box is checked).
        val includeApiKeys = DataExporter.ExportCategory.API_KEYS in categories

        val exporter = DataExporter(
            context,
            settingsManager,
            memoryManager,
            skillManager,
        )
        val sdf = SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.US)
        val filename = "$prefix${sdf.format(Date())}$BACKUP_SUFFIX"

        var result: DataExporter.ExportResult? = null
        suspend fun writeWith(baselineFile: File?): Boolean = target.write(filename) { uri ->
            result = exporter.export(
                uri = uri,
                categories = categories,
                includeApiKeys = includeApiKeys,
                baselineFile = baselineFile,
                password = password,
                onProgress = {},
            )
        }
        val startedAt = System.currentTimeMillis()
        val written = try {
            writeWith(baseline)
        } catch (damaged: BaselineDamagedException) {
            // The partial file is already gone; rebuild everything instead of reusing bad bytes.
            DebugLog.w("AutoBackup", "Baseline damaged, rebuilding without it: ${damaged.message}")
            result = null
            writeWith(null)
        }
        val export = result.takeIf { written }
        if (export == null) throw BackupFailed(BackupTrouble.FOLDER)
        DebugLog.d(
            "AutoBackup",
            "Backup created in ${System.currentTimeMillis() - startedAt} ms " +
                "(candidate=${baseline != null}, accepted=${export.baselineAccepted}, " +
                "reused=${export.reusedConversations}/${export.totalConversations})",
        )
        return BackupOutcome(export, target)
    }

    private fun resolveBackupTarget(stored: String): AutoBackupTarget {
        // Storage Access Framework tree picked in settings.
        if (stored.startsWith("content://")) {
            val tree = runCatching { SafBackupTarget(context, Uri.parse(stored)) }.getOrNull()
            if (tree != null && runCatching { tree.entries() }.isSuccess) return tree
            throw BackupFailed(BackupTrouble.FOLDER)
        }

        // Filesystem path
        if (stored.isNotEmpty()) {
            val target = FileBackupTarget(File(stored))
            if (target.prepare()) return target
        }

        // Fallback for this run only: rewriting the setting would erase the user's choice (#211).
        val fallback = FileBackupTarget(defaultBackupDir())
        if (fallback.prepare()) return fallback

        throw BackupFailed(BackupTrouble.FOLDER)
    }

    private fun defaultBackupDir(): File {
        return File(
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
            "NOIR/Backup"
        )
    }

    private fun cleanupOldBackups(target: AutoBackupTarget, config: BackupSettingsSnapshot) {
        if (!config.deleteEnabled || config.deletePeriodHours <= config.periodHours) return
        val entries = runCatching { target.entries() }.getOrElse { error ->
            DebugLog.e("AutoBackup", "Failed to list backups for cleanup", error)
            return
        }

        entries.filter { isTemporaryBackupName(it.name) && it.lastModified != null }.forEach(target::delete)
        val cutoffTime = System.currentTimeMillis() - config.deletePeriodHours * 3600_000L

        // One backup always survives: an expired retention window must never empty the directory.
        val kept = newestCompleteBackup(entries)?.name

        // Providers may withhold the modified time; such files are kept rather than guessed at.
        entries.filter { isCompleteBackupName(it.name) }
            .filter { it.name != kept }
            .filter { entry -> entry.lastModified != null && entry.lastModified < cutoffTime }
            .forEach(target::delete)
    }

    private fun sendMissingResourceNotification(count: Int) {
        sendNotification(
            title = context.getString(R.string.auto_backup_title),
            message = context.getString(R.string.auto_backup_missing_resources, count),
        )
    }

    internal fun sendNotification(title: String, message: String) {
        try {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val channel = android.app.NotificationChannel(
                    CHANNEL_ID,
                    context.getString(R.string.auto_backup_channel_name),
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply { description = context.getString(R.string.auto_backup_channel_description) }
                nm.createNotificationChannel(channel)
            }

            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            }
            val pending = PendingIntent.getActivity(
                context, 0, intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            nm.notify(
                NOTIFICATION_ID,
                NotificationCompat.Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_notification)
                    .setContentTitle(title)
                    .setContentText(message)
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setAutoCancel(true)
                    .setContentIntent(pending)
                    .build()
            )
        } catch (e: Exception) {
            DebugLog.e("AutoBackup", "Failed to show notification", e)
        }
    }
}
