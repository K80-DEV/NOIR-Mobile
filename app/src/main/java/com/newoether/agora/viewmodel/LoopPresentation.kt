package com.newoether.agora.viewmodel

import com.newoether.agora.R
import com.newoether.agora.automation.LongTask
import com.newoether.agora.automation.LoopManager
import com.newoether.agora.data.local.LoopEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Observe the selected timer using the same ViewModel-owned scope and eager subscription. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
internal fun LoopManager.observeCurrentLoop(
    currentConversationId: StateFlow<String?>,
    scope: CoroutineScope,
): StateFlow<LoopEntity?> = currentConversationId
    .flatMapLatest { id ->
        if (id == null) {
            flowOf(null)
        } else {
            combine(
                loopForConversation(id),
                longTasks?.tasks ?: flowOf(emptyMap()),
            ) { loop, long ->
                // Visibility tracks the TIMER only. The card is a schedule indicator, so once
                // the schedule is inactive it must disappear at once, even mid-cycle.
                //
                // It deliberately does not stay up for a running worker: an in-flight
                // generation is already stoppable through the composer's Stop button, so
                // keeping the card alive for that would make one control appear to own two
                // unrelated lifetimes.
                //
                // A long task that waits stays visible, because only the user can go on with it.
                loop?.takeIf { it.active || id in long }
            }
        }
    }
    .stateIn(scope, SharingStarted.Eagerly, null)

/** Saves a new chat with the settings that were chosen for it, and opens it. */
internal suspend fun ChatViewModel.openNewChatFor(title: String): String {
    val chosen = pendingConversationSettings.value
    return convRepo.createConversation(title).also { id ->
        if (chosen != null) updateConversationSettings(id) { chosen }
        selectConversation(id)
    }
}

internal val LoopManager.LongStart.message: Int
    get() = if (this == LoopManager.LongStart.TOO_MANY) R.string.long_task_too_many else R.string.long_task_runs_already

/** The Loop or long task of the open chat, for its bar and its dialog. */
internal class LoopControls(
    private val loops: LoopManager,
    private val currentConversationId: StateFlow<String?>,
    private val scope: CoroutineScope,
    /** Saves a new chat and opens it. */
    private val openNewChat: suspend (title: String) -> String,
    private val stopGeneration: () -> Unit,
    private val tell: (LoopManager.LongStart) -> Unit,
) {
    val current: StateFlow<LoopEntity?> = loops.observeCurrentLoop(currentConversationId, scope)
    val running: StateFlow<Set<String>> get() = loops.runningConversationIds
    val longTasks: StateFlow<Map<String, LongTask>> get() = checkNotNull(loops.longTasks).tasks

    fun stop() {
        val id = currentConversationId.value ?: return
        // A Loop only has a timer. Whoever stops a long task also wants its step to end.
        val stepRuns = longTasks.value[id]?.waits == null && id in longTasks.value && id in running.value
        scope.launch {
            loops.stopLoop(id)
            if (stepRuns) stopGeneration()
        }
    }

    fun goOn() {
        val id = currentConversationId.value ?: return
        scope.launch { report(loops.continueLong(id)) }
    }

    fun startLong(goal: String, steps: Int, hours: Int) {
        val text = goal.trim()
        scope.launch {
            val id = currentConversationId.value ?: openNewChat(text.lineSequence().first().take(TITLE_CHARS))
            report(loops.startLong(id, text, steps, hours))
        }
    }

    private fun report(result: LoopManager.LongStart) { if (result != LoopManager.LongStart.STARTED) tell(result) }

    private companion object { const val TITLE_CHARS = 60 }
}
