package com.newoether.agora.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.newoether.agora.MainActivity
import com.newoether.agora.R
import com.newoether.agora.util.DebugLog
import com.newoether.agora.viewmodel.LocalModelProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The import or export that is running now, one at a time. It belongs to the process and not to a screen, so it goes on when the user leaves
 * the app. [ImportService] keeps the process alive meanwhile.
 */
internal class ImportSession(
    private val context: Context,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val inForeground: () -> Boolean = { AppForegroundTracker.isInForeground },
    private val keepAlive: (Context) -> Unit = ImportService::start,
) {
    data class Running(
        val progress: Float = 0f,
        /** Set while models of a backup are downloading. */
        val models: LocalModelProgress? = null,
        /** False once it has started to change the user's data. */
        val canCancel: Boolean = false,
        /** It writes a file and leaves the user's data alone, so the app can be used meanwhile. */
        val exporting: Boolean = false,
    ) {
        val shown: Float get() = models?.let { it.bytes.toFloat() / it.total.coerceAtLeast(1) } ?: progress
    }

    private val _running = MutableStateFlow<Running?>(null)
    val running: StateFlow<Running?> = _running.asStateFlow()

    /** What the user has not seen yet because they were not in the app. */
    private val _notice = MutableStateFlow<String?>(null)
    val notice: StateFlow<String?> = _notice.asStateFlow()
    @Volatile var noticeTitle: Int = R.string.data_import_title
        private set

    /** The user goes on using the app during an export. A tap on the export in the settings shows it again. */
    val hidden = MutableStateFlow(false)

    private val marker = context.getSharedPreferences("import_session", Context.MODE_PRIVATE)
    private val lock = Any()
    private var job: Job? = null

    init {
        // Only a process that ended during an import leaves this behind.
        marker.getString(MARKER, null)?.let { step ->
            if (step == EXPORTING) noticeTitle = R.string.data_export_title
            _notice.value = context.getString(when (step) {
                EXPORTING -> R.string.export_interrupted
                WRITING -> R.string.import_interrupted_saving
                else -> R.string.import_interrupted
            })
            mark(null)
        }
    }

    /** Runs [block] unless another import or export is running. */
    fun start(canCancel: Boolean, exporting: Boolean = false, block: suspend () -> Unit): Boolean {
        val started = synchronized(lock) {
            if (_running.value != null) return false
            _notice.value = null
            _running.value = Running(canCancel = canCancel, exporting = exporting)
            hidden.value = false
            noticeTitle = if (exporting) R.string.data_export_title else R.string.data_import_title
            mark(if (exporting) EXPORTING else if (canCancel) READING else WRITING)
            scope.launch(start = CoroutineStart.LAZY) {
                try {
                    block()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    DebugLog.e("ImportSession", "It failed", e)
                } finally {
                    synchronized(lock) {
                        mark(null)
                        job = null
                        _running.value = null
                    }
                }
            }.also { job = it }
        }
        keepAlive(context)
        started.start()
        return true
    }

    fun progress(value: Float) = _running.update { it?.copy(progress = value) }

    fun models(value: LocalModelProgress?) = _running.update { it?.copy(models = value) }

    /** From here on the import can no longer be cancelled. Throws if it already was. */
    fun beginWriting() = synchronized(lock) {
        if (job?.isCancelled == true) throw CancellationException("Import cancelled")
        mark(WRITING)
        _running.update { it?.copy(canCancel = false) }
    }

    fun cancel() = synchronized(lock) {
        if (_running.value?.canCancel == true) job?.cancel()
    }

    /**
     * Tells the user how it ended if they are not in the app. Returns true if the caller does not have to show [text].
     * [ownScreen] when the screen that started the import still exists and shows the result later.
     */
    fun report(text: String, screenAlive: Boolean, ownScreen: Boolean = false): Boolean {
        val here = inForeground()
        if (here && screenAlive) return false
        // One import can have two results, for example when only a model is missing.
        val all = listOfNotNull(_notice.value, text).joinToString("\n\n")
        if (!(screenAlive && ownScreen)) _notice.value = all
        if (!here) notify(all)
        return true
    }

    fun dismissNotice() {
        _notice.value = null
        context.getSystemService(NotificationManager::class.java).cancel(RESULT_ID)
    }

    private fun mark(step: String?) {
        // Written at once: it has to survive the end of the process.
        marker.edit().apply { if (step == null) remove(MARKER) else putString(MARKER, step) }.commit()
    }

    private fun notify(text: String) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(
            RESULT_CHANNEL, context.getString(R.string.import_result_channel), NotificationManager.IMPORTANCE_DEFAULT))
        try {
            manager.notify(RESULT_ID, NotificationCompat.Builder(context, RESULT_CHANNEL)
                .setSmallIcon(R.drawable.ic_notification)
                .setContentTitle(context.getString(noticeTitle))
                .setContentText(text)
                .setStyle(NotificationCompat.BigTextStyle().bigText(text))
                .setContentIntent(openApp(context))
                .setAutoCancel(true)
                .build())
        } catch (e: RuntimeException) {
            DebugLog.w("ImportSession", "Could not show the result", e)
        }
    }

    companion object {
        private const val MARKER = "step"
        private const val READING = "reading"
        private const val WRITING = "writing"
        private const val EXPORTING = "exporting"
        private const val RESULT_CHANNEL = "noir_import_result"
        private const val RESULT_ID = 0x4e4f_4952
        @Volatile private var instance: ImportSession? = null

        fun get(context: Context): ImportSession = instance ?: synchronized(this) {
            instance ?: ImportSession(context.applicationContext).also { instance = it }
        }

        fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
            context, RESULT_ID,
            Intent(context, MainActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }
}
