package com.newoether.agora.data

import android.content.Context
import com.newoether.agora.model.RequestPace
import com.newoether.agora.model.TokenUsage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What one request took. Times are null if they say nothing about the speed of the model. */
internal data class SpeedSample(
    val at: Long,
    val model: String,
    val chat: String?,
    val input: Int?,
    /** Null if the provider does not say it. */
    val cached: Int?,
    val waitMs: Long?,
    /** Until the first token, whatever the model did meanwhile: that is how long the user waits. */
    val firstMs: Long?,
    val output: Int?,
    val writeMs: Long?,
)

/** Averages over a time. Sums are divided, so a short answer does not weigh as much as a long one. */
internal data class SpeedAverage(
    val model: String,
    val requests: Int,
    /** Tokens per second. Only new text counts: what comes from the cache needs almost no time. */
    val read: Double?,
    val write: Double?,
    /** Time to first token. */
    val firstMs: Long?,
    val cachedShare: Double?,
    /** Whether [read] may be too high because the provider says nothing about its cache. */
    val cacheUnknown: Boolean,
    /** Whether [read] is missing because nearly everything came from the cache. */
    val allCached: Boolean,
)

/** The counter above the input. It is off until the user turns it on. Its numbers are never stored. */
internal object Speeds {
    val WINDOWS_MINUTES = listOf(1, 5, 15, 60, 240)
    const val FIRST_WINDOW = 15

    /** With less new text the wait is mostly the way to the provider and back. */
    const val LEAST_READ = 1_000
    /** A burst that arrives all at once says nothing about the speed. */
    const val LEAST_WRITE_MS = 300L
    private const val MOST_KEPT = 2_000
    private const val ON = "on"
    private const val WINDOW = "window"

    data class Choice(val on: Boolean, val minutes: Int)

    private val chosen = MutableStateFlow<Choice?>(null)
    private val kept = MutableStateFlow<List<SpeedSample>>(emptyList())
    val samples: StateFlow<List<SpeedSample>> = kept.asStateFlow()

    fun choice(context: Context): StateFlow<Choice?> {
        if (chosen.value == null) {
            val file = file(context)
            chosen.compareAndSet(null, Choice(file.getBoolean(ON, false), file.getInt(WINDOW, FIRST_WINDOW).takeIf { it in WINDOWS_MINUTES } ?: FIRST_WINDOW))
        }
        return chosen.asStateFlow()
    }

    fun choose(context: Context, choice: Choice) {
        file(context).edit().putBoolean(ON, choice.on).putInt(WINDOW, choice.minutes).apply()
        chosen.value = choice
        if (!choice.on) kept.value = emptyList()
    }

    private fun file(context: Context) = context.applicationContext.getSharedPreferences("noir_speeds", Context.MODE_PRIVATE)

    @Synchronized
    fun add(model: String, chat: String?, usage: TokenUsage?, pace: RequestPace?, at: Long) {
        if (chosen.value?.on != true || usage == null) return
        kept.value = (kept.value + sample(model, chat, usage, pace, at)).takeLast(MOST_KEPT)
    }

    fun sample(model: String, chat: String?, usage: TokenUsage, pace: RequestPace?, at: Long): SpeedSample {
        // It thought where nobody sees it. That time is in the wait, and those tokens are in the output.
        val hidden = (usage.reasoningTokenCount ?: 0) > 0 && pace?.thoughtSeen != true
        return SpeedSample(
            at = at, model = model, chat = chat, input = usage.inputTokenCount,
            cached = usage.cachedInputTokenCount?.takeIf { usage.inputTokenCount != null && it in 0..usage.inputTokenCount!! },
            waitMs = pace?.waitMs?.takeIf { it > 0 && !hidden }, firstMs = pace?.waitMs?.takeIf { it > 0 }, output = usage.outputTokenCount,
            writeMs = usage.generationDurationMs?.takeIf { it >= LEAST_WRITE_MS && !hidden },
        )
    }

    /** For the model that answered last in [chat], over all of its requests. Null if there was none in this time. */
    fun average(samples: List<SpeedSample>, chat: String, minutes: Int, now: Long): SpeedAverage? {
        val recent = samples.filter { now - it.at in 0..minutes * 60_000L }
        val model = recent.lastOrNull { it.chat == chat }?.model ?: return null
        val own = recent.filter { it.model == model }
        fun rate(of: List<SpeedSample>, tokens: (SpeedSample) -> Int, ms: (SpeedSample) -> Long): Double? {
            val time = of.sumOf(ms)
            return if (time == 0L) null else of.sumOf { tokens(it).toLong() } * 1000.0 / time
        }
        fun fresh(one: SpeedSample) = (one.input ?: 0) - (one.cached ?: 0)
        val timed = own.filter { it.waitMs != null && it.input != null }
        // Requests whose cache is unknown count only if there is nothing better.
        val known = timed.filter { it.cached != null }
        val reads = known.ifEmpty { timed }.filter { fresh(it) >= LEAST_READ }
        val writes = own.filter { it.writeMs != null && (it.output ?: 0) > 0 }
        val told = own.filter { it.cached != null }
        val input = told.sumOf { it.input!!.toLong() }
        val waits = own.mapNotNull { it.firstMs }
        return SpeedAverage(
            model = model,
            requests = own.size,
            read = rate(reads, ::fresh) { it.waitMs!! },
            write = rate(writes, { it.output!! }) { it.writeMs!! },
            firstMs = if (waits.isEmpty()) null else waits.average().toLong(),
            cachedShare = if (input == 0L) null else told.sumOf { it.cached!!.toLong() }.toDouble() / input,
            cacheUnknown = known.isEmpty() && reads.isNotEmpty(),
            allCached = reads.isEmpty() && known.any { it.cached!! > 0 },
        )
    }
}
