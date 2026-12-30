package com.newoether.agora.viewmodel

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Commands that still ran when the answer ended. Their end comes to the chat, so a model that starts a long command and
 * answers in the meantime goes on by itself. While one waits, [hold] keeps Android from putting the app to sleep. It
 * returns how to end that, or null if Android did not allow it.
 */
internal class RunningJobs(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val hold: (chat: String) -> (() -> Unit)? = { null },
) {
    class Running(val id: String, val server: String, val command: String, val context: GenerationContext)

    private val open = HashMap<String, LinkedHashMap<String, Running>>()
    private val watchers = HashMap<String, Job>()

    /** What a tool for commands gave back, as it was before it became text for the model. */
    @Synchronized fun note(chat: String, structured: String?, context: GenerationContext) {
        val outer = runCatching { Json.parseToJsonElement(structured ?: return) as? JsonObject }.getOrNull() ?: return
        val inner = outer["result"] as? JsonObject
        fun text(key: String) = ((inner?.get(key) ?: outer[key]) as? JsonPrimitive)?.contentOrNull.orEmpty()
        val id = text("job_id").ifEmpty { return }
        val known = open[chat]?.get(id)
        when (text("state")) {
            in LIVE -> open.getOrPut(chat) { LinkedHashMap() }[id] = Running(
                id, text("server").ifEmpty { known?.server.orEmpty() }, text("command").ifEmpty { known?.command.orEmpty() }, context,
            )
            "", "unknown" -> Unit
            else -> open[chat]?.remove(id)
        }
    }

    /** The model is at work again and can wait itself. */
    @Synchronized fun begins(chat: String) { watchers.remove(chat)?.cancel() }

    /** [wait] waits a while for one and returns what [note] takes. Without [tell], nobody wants to know any more. */
    @Synchronized fun ends(chat: String, run: String, tell: ((String) -> Unit)?, wait: suspend (Running) -> String?) {
        watchers.remove(chat)?.cancel()
        if (tell == null) { open.remove(chat); return }
        if (open[chat].isNullOrEmpty()) return
        // Now, because Android only allows it while the answer still holds the app awake itself.
        val release = hold(chat)
        val watcher = scope.launch(start = CoroutineStart.LAZY) {
            withTimeoutOrNull(MOST_MS) {
                while (true) {
                    val one = first(chat) ?: break
                    // Several at once: each gets a look in turn.
                    note(chat, runCatching { wait(one) }.onFailure { if (it is CancellationException) throw it }.getOrNull(), one.context)
                    if (!isOpen(chat, one.id)) { tell("${one.command.lineSequence().first().take(80)} (job ${one.id})"); break }
                    toTheEnd(chat, one)
                    delay(PAUSE_MS)
                }
            }
        }
        watchers[chat] = watcher
        waiting.update { it + run }
        watcher.invokeOnCompletion { waiting.update { it - run } }
        // The next answer may only begin in the background while the app is still held awake.
        if (release != null) watcher.invokeOnCompletion { scope.launch { delay(HANDOVER_MS); release() } }
        watcher.start()
    }

    @Synchronized private fun first(chat: String) = open[chat]?.values?.firstOrNull()
    @Synchronized private fun isOpen(chat: String, id: String) = open[chat]?.containsKey(id) == true
    @Synchronized private fun toTheEnd(chat: String, one: Running) { open[chat]?.let { all -> all.remove(one.id)?.let { all[one.id] = it } } }

    companion object {
        private val waiting = MutableStateFlow(emptySet<String>())
        /** The runs whose answer has ended while a command of theirs goes on. The chat shows it. */
        val runs: StateFlow<Set<String>> = waiting.asStateFlow()

        private val LIVE = setOf("running", "stopping", "settling")
        private const val PAUSE_MS = 2_000L
        private const val HANDOVER_MS = 15_000L
        /** As long as a command on another computer may run. A server that never ends must not keep the phone awake for days. */
        private const val MOST_MS = 7_200_000L
    }
}
