package com.newoether.agora.data

import com.newoether.agora.api.GenerationError
import com.newoether.agora.api.LlmProvider
import com.newoether.agora.api.ProviderConfig
import com.newoether.agora.api.SpendingPeriod
import com.newoether.agora.api.StreamEvent
import com.newoether.agora.data.local.UsageLedgerRow
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.util.DebugLog
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.receiveAsFlow

/** What was spent, and which models were used this month without a price. */
data class Spending(val today: Double = 0.0, val month: Double = 0.0, val withoutPrice: List<String> = emptyList())

/** A limit that is reached ([over]) or nearly reached. */
data class SpendingNotice(val period: SpendingPeriod, val over: Boolean, val spent: Double, val limit: Double)

internal fun costOf(row: UsageLedgerRow, price: ModelPrice): Double {
    val cached = row.cachedInputTokens.coerceIn(0, row.inputTokens)
    // Some providers report only a total. It counts as input, which is most of it in a chat.
    val input = if (row.inputTokens == 0L && row.outputTokens == 0L) row.totalTokens else row.inputTokens
    return ((input - cached) * price.input + cached * (price.cached ?: price.input) + row.outputTokens * price.output) / 1_000_000
}

internal fun spendingOf(
    rows: List<UsageLedgerRow>, prices: Map<String, ModelPrice>, custom: List<CustomProviderConfig>, zone: ZoneId, today: LocalDate,
): Spending {
    var day = 0.0
    var month = 0.0
    val without = linkedMapOf<String, Long>()
    for (row in rows) {
        val date = Instant.ofEpochMilli(row.bucket * UsageRecorder.BUCKET_MILLIS).atZone(zone).toLocalDate()
        if (date.year != today.year || date.month != today.month) continue
        val model = canonicalCustomModelId(row.model, custom)
        val price = prices.forModel(model)
        if (price == null) {
            if (!model.startsWith(LOCAL)) without.merge(model, row.totalTokens, Long::plus)
            continue
        }
        val cost = costOf(row, price)
        month += cost
        if (date == today) day += cost
    }
    return Spending(day, month, without.entries.sortedByDescending { it.value }.map { it.key })
}

private const val LOCAL = "${com.newoether.agora.util.Constants.PROVIDER_LOCAL}:"

/** The most important limit that is reached or nearly reached. */
internal fun noticeOf(settings: SpendingSettings, spending: Spending): SpendingNotice? {
    if (!settings.on) return null
    val limits = listOf(
        Triple(SpendingPeriod.MONTH, spending.month, settings.month), Triple(SpendingPeriod.DAY, spending.today, settings.day),
    ).mapNotNull { (period, spent, limit) -> limit?.let { SpendingNotice(period, spent >= it, spent, it) } }
    return limits.firstOrNull { it.over } ?: limits.firstOrNull { it.spent >= it.limit * NEARLY }
}

private const val NEARLY = 0.8

/**
 * Checks the spending limits before each request to a model. Like [UsageRecorder], it is there once for
 * the whole app, because chats, tasks, group chats, titles and descriptions of pictures share the limit.
 */
object SpendingGuard {
    internal class Source(
        val tellOnce: suspend (String) -> Boolean,
        val settings: suspend () -> SpendingSettings,
        val custom: suspend () -> List<CustomProviderConfig>,
        val rowsSince: suspend (bucket: Long) -> List<UsageLedgerRow>,
        val zone: () -> ZoneId = ZoneId::systemDefault,
        val today: () -> LocalDate = { LocalDate.now(ZoneId.systemDefault()) },
    )

    @Volatile
    internal var source: Source? = null

    private val told = Channel<SpendingNotice>(Channel.CONFLATED)
    /** What the user should know. It waits until the app is open. */
    val notices: Flow<SpendingNotice> = told.receiveAsFlow()

    /** [answer], or the reason why this model does not answer now. */
    fun guard(modelId: String, answer: Flow<StreamEvent>): Flow<StreamEvent> = flow {
        val refused = check(modelId)
        if (refused == null) emitAll(answer) else emit(StreamEvent.Error(refused))
    }

    private suspend fun check(modelId: String): GenerationError.SpendingLimit? {
        val source = source ?: return null
        try {
            val settings = source.settings()
            if (!settings.on || settings.day == null && settings.month == null) return null
            val custom = source.custom()
            val price = settings.prices.forModel(modelId, custom)
            if (price == null || price.isFree) return null
            val today = source.today()
            val from = today.withDayOfMonth(1).atStartOfDay(source.zone()).toInstant().toEpochMilli() / UsageRecorder.BUCKET_MILLIS
            val notice = noticeOf(settings, spendingOf(source.rowsSince(from), settings.prices, custom, source.zone(), today)) ?: return null
            if (notice.over && settings.stop) return GenerationError.SpendingLimit(notice.period, notice.spent, notice.limit)
            if (source.tellOnce("$today ${notice.period} ${notice.over} ${notice.limit}")) told.trySend(notice)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: Exception) {
            // A limit that cannot be checked must not make every chat unusable.
            DebugLog.e("SpendingGuard", "Spending could not be checked", failure)
        }
        return null
    }
}

/** Reads everything on the first request, not when the app starts. */
internal fun spendingSource(manager: () -> SettingsManager, rows: suspend (Long) -> List<UsageLedgerRow>) = SpendingGuard.Source(
    tellOnce = { manager().spending.tellOnce(it) },
    settings = { manager().spending.settings.first() },
    custom = { manager().customProviders.first() },
    rowsSince = rows,
)

/** [provider] with the check in front of each request to [modelId]. */
internal class SpendingProvider(private val provider: LlmProvider, private val modelId: String) : LlmProvider by provider {
    override fun generateResponse(messages: List<ChatMessage>, config: ProviderConfig): Flow<StreamEvent> =
        SpendingGuard.guard(modelId, provider.generateResponse(messages, config))
}
