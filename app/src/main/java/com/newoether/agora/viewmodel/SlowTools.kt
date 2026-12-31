package com.newoether.agora.viewmodel

import com.newoether.agora.tool.ToolExecutionEvent
import com.newoether.agora.tool.ToolExecutionResult
import java.util.UUID
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/** One run of a tool. It belongs to nobody, so it can begin before its turn and go on after it. Whoever has it must end it. */
internal class ToolAttempt(context: CoroutineContext, work: suspend (suspend (ToolExecutionEvent) -> Unit) -> ToolExecutionResult) {
    val scope = CoroutineScope(context.minusKey(Job) + SupervisorJob())
    @Volatile private var listener: (suspend (ToolExecutionEvent) -> Unit)? = null
    @Volatile private var target: ToolExecutionEvent.TargetResolved? = null
    val result: Deferred<ToolExecutionResult> = scope.async {
        work { event ->
            if (event is ToolExecutionEvent.TargetResolved) target = event
            listener?.invoke(event)
        }
    }

    /** Null ends it. Of what happened before, only the device it runs on still matters. */
    suspend fun listen(to: (suspend (ToolExecutionEvent) -> Unit)?) {
        listener = to
        if (to != null) target?.let { to(it) }
    }

    fun cancel() = scope.coroutineContext[Job]!!.cancel()
}

/** How long one waits for a tool that only reads, before the model goes on without it. The same object for all that run together. */
@OptIn(ExperimentalCoroutinesApi::class)
internal class Patience(private val alone: Long = ALONE_MS, private val others: Long = OTHERS_MS) {
    private val done = MutableStateFlow(0)

    /** The same times for the next ones that run together. */
    fun fresh() = Patience(alone, others)

    fun oneIsDone() = done.update { it + 1 }

    /** Returns once the rest has been there for a while, or it simply took too long. */
    suspend fun wait(most: Long) {
        withTimeoutOrNull(minOf(alone, most)) { done.transformLatest { if (it > 0) { delay(others); emit(Unit) } }.first() }
    }

    companion object {
        const val ALONE_MS = 45_000L
        const val OTHERS_MS = 15_000L

        /**
         * Going on without a result costs one more round. For a model that needs [roundMs] for one (see [ModelPace]), waiting about as long
         * is no loss, and a fast one goes on soon.
         */
        fun after(roundMs: Long) = Patience(alone = (3 * roundMs).coerceIn(20_000, 90_000), others = roundMs.coerceIn(5_000, 45_000))
    }
}

/**
 * Lookups that take long, after the model went on without them. It gets an id, and `read_more` with that id waits for the
 * result. What nobody has asked for when the answer ends comes to the chat by itself.
 */
internal class SlowTools(private val most: Int = 4, private val limitMs: Long = 600_000L) {
    class Slow(val id: String, val chat: String, val what: String, @Volatile var attempt: ToolAttempt?) {
        lateinit var result: Deferred<ToolExecutionResult>
        /** The model knows that it is done. */
        var told = false
    }

    private val all = LinkedHashMap<String, Slow>()
    /** Chats whose answer has ended, with the way to tell them. */
    private val idle = HashMap<String, (Slow) -> Unit>()

    /** Null if too many are running already. */
    @Synchronized fun put(chat: String, what: String, attempt: ToolAttempt, fitted: (ToolExecutionResult) -> ToolExecutionResult): Slow? {
        if (all.values.count { it.chat == chat && !it.result.isCompleted } >= most) return null
        while (all.size >= KEPT) all.remove(all.values.firstOrNull { it.result.isCompleted }?.id ?: break)
        val slow = Slow("w" + UUID.randomUUID().toString().take(6), chat, what, attempt)
        slow.result = attempt.scope.async {
            try {
                withTimeoutOrNull(limitMs) { attempt.result.await() }?.let(fitted)
                    ?: ToolExecutionResult("Error: this took longer than ${limitMs / 60_000} minutes and was stopped.", isError = true).also { attempt.result.cancel() }
            } catch (stopped: CancellationException) {
                throw stopped
            } catch (failure: Exception) {
                ToolExecutionResult("Error: ${failure.localizedMessage ?: failure.javaClass.simpleName}", isError = true)
            }
        }
        all[slow.id] = slow
        slow.result.invokeOnCompletion {
            // It holds the whole output, and only the shortened one is needed from here on.
            slow.attempt = null
            if (it == null) finished(slow)
        }
        return slow
    }

    private fun finished(slow: Slow) = synchronized(this) {
        idle[slow.chat]?.takeIf { !slow.told }?.also { slow.told = true }
    }?.invoke(slow)

    @Synchronized fun find(chat: String, id: String): Slow? = all[id]?.takeIf { it.chat == chat }

    /** The model waits for this one itself. */
    @Synchronized fun asked(slow: Slow) { slow.told = true }

    /** The model only waited for a while. */
    @Synchronized fun askedInVain(slow: Slow) { slow.told = slow.result.isCompleted }

    /** Said once, together with the result of another tool. */
    @Synchronized fun news(chat: String): String? = all.values.filter { it.chat == chat && !it.told && it.result.isCompleted && !it.result.isCancelled }
        .onEach { it.told = true }.takeIf { it.isNotEmpty() }?.joinToString(" ") { "${it.what} is done: read_more, id=${it.id}." }

    @Synchronized fun list(chat: String): List<String> = all.values.filter { it.chat == chat }
        .map { "${it.id}: ${it.what}, " + if (it.result.isCompleted) "done" else "still running" }

    @Synchronized fun begins(chat: String) { idle.remove(chat) }

    /** [tell] brings a result to the chat. Where that is not possible, nothing goes on. */
    fun ends(chat: String, tell: ((Slow) -> Unit)?) {
        if (tell == null) return stop(chat)
        val now = synchronized(this) {
            val mine = all.values.filter { it.chat == chat }
            if (mine.any { !it.result.isCompleted }) idle[chat] = tell
            mine.filter { !it.told && it.result.isCompleted && !it.result.isCancelled }.onEach { it.told = true }
        }
        now.forEach(tell)
    }

    fun stop(chat: String) = synchronized(this) {
        idle.remove(chat)
        all.values.filter { it.chat == chat && !it.result.isCompleted }.onEach { all.remove(it.id) }
    }.forEach { it.attempt?.cancel() }

    private companion object {
        const val KEPT = 24
    }
}
