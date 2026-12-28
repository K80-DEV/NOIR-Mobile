package com.newoether.agora.update

import android.content.Context
import com.newoether.agora.automation.CutOffRuns
import com.newoether.agora.data.local.ChatDao
import com.newoether.agora.data.local.RunEntity
import com.newoether.agora.data.repository.ConversationRepository
import com.newoether.agora.di.AppContainer
import com.newoether.agora.util.DebugLog
import com.newoether.agora.viewmodel.AnswerGoesOn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * An update ends the app at once, also in the middle of an answer. The next start of the app finds what was cut off
 * here and lets it go on. Each piece of work gets this chance once: if the app then ends again, for
 * whatever reason, that was not an update.
 */
internal class AfterUpdate(
    private val chats: ChatDao,
    private val conversations: ConversationRepository,
    private val times: Times?,
    private val chat: suspend (RunEntity) -> Boolean,
    private val longTask: suspend (String) -> Boolean,
    private val task: suspend (String) -> Boolean,
) : CutOffRuns {
    /** [began]: when the process before this one started. [updated]: when the update came. [now]: when this process started. */
    data class Times(val began: Long, val updated: Long, val now: Long)

    private val mutex = Mutex()
    private var found: List<RunEntity>? = null
    private var done = false

    private suspend fun cutOff(): List<RunEntity> = mutex.withLock {
        found ?: times?.let {
            // The version before did not write down its start: then a run of the last hours that wrote something shortly before counts.
            val known = it.began > 0
            chats.getInterruptedRuns(
                if (known) it.began else it.updated - HOURS_MS, if (known) 0 else it.updated - RECENT_MS, it.updated, it.now,
            )
        }.orEmpty().also { found = it }
    }

    override suspend fun has(conversationId: String): Boolean = cutOff().any { it.conversationId == conversationId }

    override suspend fun take(conversationId: String): Boolean {
        cutOff()
        return mutex.withLock {
            val (taken, left) = found.orEmpty().partition { it.conversationId == conversationId }
            found = left
            taken.isNotEmpty()
        }
    }

    /** Lets everything go on that has no scheduler of its own. */
    suspend fun goOn() {
        val runs = cutOff()
        mutex.withLock { if (done) return else done = true }
        for (run in runs) {
            try {
                val conversation = conversations.getConversation(run.conversationId) ?: continue
                val goes = when {
                    // The AI that gave it this work goes on itself and hears that the result is missing.
                    conversation.parentConversationId != null -> false
                    conversation.taskId != null -> task(conversation.id)
                    else -> longTask(conversation.id) || chat(run)
                }
                DebugLog.d("AfterUpdate", "Cut off by the update, goes on: $goes")
            } catch (stopped: CancellationException) {
                throw stopped
            } catch (error: Exception) {
                DebugLog.e("AfterUpdate", "An answer did not go on after the update", error)
            }
        }
    }

    companion object {
        fun of(app: AppContainer): AfterUpdate {
            val answers by lazy {
                AnswerGoesOn(
                    app.conversationRepository, app.conversationExecutionCoordinator, app.conversationStateRegistry::getOrCreate,
                    { id, run, model -> app.chatRuntime.requestBuilder.captureAdmissionSnapshot(id, run, model) },
                    app.chatRuntime.messageGeneration.standardContinuationLauncher::launch,
                )
            }
            return AfterUpdate(
                app.chatDao, app.conversationRepository, times,
                chat = { run -> app.providerRegistry.ensureStarted(); answers.goOn(run) },
                longTask = { app.loopManager.hurryLong(it) },
                task = { app.taskManager.goOn(it) },
            )
        }

        private const val STARTS = "process_starts"
        private const val LAST = "last"
        internal const val RECENT_MS = 10 * 60_000L
        private const val HOURS_MS = 6 * 3600_000L

        /** What this start of the process follows on, or null if it does not follow on an update. Set in [started]. */
        @Volatile
        var times: Times? = null
            private set

        /** Called once at the start of the main process. */
        fun started(context: Context, now: Long = System.currentTimeMillis()) {
            times = runCatching {
                val starts = context.getSharedPreferences(STARTS, Context.MODE_PRIVATE)
                val began = starts.getLong(LAST, 0)
                starts.edit().putLong(LAST, now).commit()
                val app = context.packageManager.getPackageInfo(context.packageName, 0)
                follows(began, app.firstInstallTime, app.lastUpdateTime, now)
            }.getOrNull()
        }

        internal fun follows(began: Long, installed: Long, updated: Long, now: Long): Times? =
            Times(began, updated, now).takeIf { updated in (began + 1)..now && updated > installed && now - updated < DAY_MS }

        private const val DAY_MS = 24 * 3600_000L
    }
}
