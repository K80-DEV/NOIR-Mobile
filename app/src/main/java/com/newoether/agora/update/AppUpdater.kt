package com.newoether.agora.update

import android.content.Context
import android.content.Intent
import com.newoether.agora.R
import com.newoether.agora.service.AppForegroundTracker
import com.newoether.agora.util.DebugLog
import com.newoether.agora.util.UpdateChecker
import com.newoether.agora.util.UpdateInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException

internal sealed interface UpdateStep {
    data class Download(val progress: Float) : UpdateStep
    data object Backup : UpdateStep
    data object Install : UpdateStep
    /** Android shows its question. */
    data object Confirm : UpdateStep
    data class Failed(val reason: String) : UpdateStep
}

/** Downloads, checks, backs up and installs a new version, after a tap or by itself. */
internal class AppUpdater(
    private val context: Context,
    private val preferences: UpdatePreferences,
    private val scope: CoroutineScope,
    /** Makes a backup and keeps the last ones, as many as given. False if it failed. */
    private val backup: suspend (keep: Int) -> Boolean,
    /** True while an answer, a task, an import or a call would be cut off. */
    private val busy: () -> Boolean,
    private val file: UpdateFile = UpdateFile(context),
    private val installer: UpdateInstaller = UpdateInstaller(context),
    private val find: suspend (String) -> List<UpdateInfo> = UpdateChecker::newer,
    private val now: () -> Long = System::currentTimeMillis,
    private val notify: UpdateNotifier = UpdateNotifier(context),
    private val inFront: () -> Boolean = { AppForegroundTracker.isInForeground },
    /** Called while an update looks for a quiet moment. */
    private val waiting: () -> Unit = {},
) {
    private val one = Mutex()
    private val _step = MutableStateFlow<UpdateStep?>(null)
    val step: StateFlow<UpdateStep?> = _step.asStateFlow()

    fun shizukuReady() = installer.shizukuReady()
    fun askShizuku() { installer.askShizuku() }
    fun dismiss() { if (_step.value is UpdateStep.Failed || _step.value == UpdateStep.Confirm) _step.value = null }

    /** After a tap. Goes on when the page is closed. */
    fun start(info: UpdateInfo, withBackup: Boolean) {
        scope.launch {
            if (!one.tryLock()) return@launch
            try { install(info, withBackup, automatic = false) } finally { one.unlock() }
        }
    }

    /** Keeps the background check on or off, as the settings say. */
    fun watch(schedule: (Boolean) -> Unit) {
        scope.launch { preferences.saved.map { it.watches }.distinctUntilChanged().collect { runCatching { schedule(it) } } }
    }

    /** The version that would be installed now, or null. */
    suspend fun due(): UpdateInfo? {
        val settings = preferences.current()
        if (!settings.watches) return null
        val info = pick(find(version()), settings, now()) ?: return null
        if (settings.method == UpdateMethod.BROWSER) {
            // NOIR may not install here, but a security update is not kept quiet.
            preferences.change { it.copy(tried = info.version, triedAt = now()) }
            notify.security(info)
            return null
        }
        if (settings.method == UpdateMethod.SHIZUKU) installer.startShevery()
        return info.takeIf { it.security || settings.method != UpdateMethod.SHIZUKU || installer.shizukuReady() }
    }

    /** False if it should be tried again soon. */
    suspend fun automatic(info: UpdateInfo): Boolean {
        if (!one.tryLock()) return true
        return try { install(info, withBackup = true, automatic = true) } finally { one.unlock() }
    }

    private suspend fun install(info: UpdateInfo, withBackup: Boolean, automatic: Boolean): Boolean {
        val apk = info.apk ?: return fail(R.string.noir_update_no_file, automatic)
        val settings = preferences.current()
        try {
            _step.value = UpdateStep.Download(0f)
            try {
                file.fetch(apk) { _step.value = UpdateStep.Download(it) }
            } catch (error: IOException) {
                DebugLog.w("Update", "Download failed: ${error.message}")
                // Without a network there is nothing to tell. The next round tries again.
                if (automatic) { _step.value = null; return true }
                return fail(R.string.noir_update_fail_download, automatic)
            }
            if (!file.isNewerNoir()) {
                file.clear()
                preferences.change { it.copy(tried = info.version, triedAt = now()) }
                return fail(R.string.noir_update_fail_check, automatic)
            }
            if (automatic && !quiet()) { _step.value = null; return false }
            val fresh = settings.backupFor == info.version && now() - settings.backupAt in 0..BACKUP_FRESH_MS
            if (withBackup && !fresh) {
                _step.value = UpdateStep.Backup
                if (!backup(settings.keepBackups)) return fail(R.string.noir_update_fail_backup, automatic)
                preferences.change { it.copy(backupFor = info.version, backupAt = now()) }
                if (automatic && !quiet()) { _step.value = null; return false }
            }
            // The user may have turned it off in the meantime.
            if (automatic && !preferences.current().let { it.automatic || (it.security && info.security) }) { _step.value = null; return true }
            _step.value = UpdateStep.Install
            preferences.change { it.copy(tried = info.version, triedAt = now()) }
            notify.installing(info.version)
            // A security update does not wait for Shizuku to be started.
            val method = settings.method.takeUnless { automatic && it == UpdateMethod.SHIZUKU && !installer.shizukuReady() }
            // One more look at the last moment. Work may have begun since the download or the backup.
            val asked = installer.install(method ?: UpdateMethod.SYSTEM, file.file) { !automatic || !(inFront() || busy()) }
            if (!asked) {
                waiting()
                preferences.change { it.copy(tried = settings.tried, triedAt = settings.triedAt) }
                notify.notInstalled()
                _step.value = null
                return false
            }
        } catch (stopped: CancellationException) {
            _step.value = null
            throw stopped
        } catch (error: Exception) {
            DebugLog.e("Update", "Installing failed", error)
            refused(error.message ?: error.javaClass.simpleName)
        }
        return true
    }

    /** Android's answer to the installer session. */
    fun refused(reason: String) {
        notify.notInstalled()
        val text = context.getString(R.string.noir_update_fail_install, reason.take(200))
        _step.value = UpdateStep.Failed(text)
        if (!inFront()) notify.failed(text)
    }

    /** Android wants the user's consent. From the background only a notification may ask. */
    fun confirm(question: Intent) {
        _step.value = UpdateStep.Confirm
        question.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (inFront() && runCatching { context.startActivity(question) }.isSuccess) return
        notify.ready(question)
    }

    private fun fail(text: Int, automatic: Boolean): Boolean {
        val reason = context.getString(text)
        _step.value = UpdateStep.Failed(reason)
        if (automatic) notify.failed(reason)
        return true
    }

    /** Waits a while until nobody uses NOIR. */
    private suspend fun quiet(): Boolean = withTimeoutOrNull(QUIET_WAIT_MS) {
        while (inFront() || busy()) { waiting(); delay(QUIET_STEP_MS) }
        true
    } ?: false

    private fun version() = context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()

    companion object {
        private const val DAY_MS = 24 * 3600_000L
        private const val BACKUP_FRESH_MS = 6 * 3600_000L
        private const val QUIET_WAIT_MS = 5 * 60_000L
        private const val QUIET_STEP_MS = 10_000L

        /**
         * The latest security update at once, or the newest version that was out long enough, whichever
         * is newer. A security update never brings a normal version along that still has to wait.
         */
        internal fun pick(newer: List<UpdateInfo>, settings: UpdateSettings, now: Long): UpdateInfo? {
            val order = Comparator<UpdateInfo> { a, b -> UpdateChecker.compareVersions(a.version, b.version) }
            val found = newer.filter { it.apk != null }
            val security = found.filter { settings.security && it.security }.maxWithOrNull(order)
                ?.takeUnless { it.version == settings.tried && now - settings.triedAt in 0 until DAY_MS }
            val normal = found.takeIf { settings.automatic && settings.method != UpdateMethod.BROWSER }.orEmpty()
                .filter { it.publishedAt > 0 && now - it.publishedAt >= settings.waitDays * DAY_MS }
                .maxWithOrNull(order)?.takeUnless { it.version == settings.tried }
            return listOfNotNull(security, normal).maxWithOrNull(order)
        }
    }
}
