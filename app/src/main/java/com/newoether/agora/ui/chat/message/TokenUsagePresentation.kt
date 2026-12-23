package com.newoether.agora.ui.chat.message

import com.newoether.agora.model.TokenUsage

internal data class TokenUsagePresentation(
    val input: Int?,
    val cachedInput: Int?,
    val output: Int?,
    val generationTokensPerSecond: Double? = null,
) {
    val cacheHitFraction: Double?
        get() = if (input != null && input > 0 && cachedInput != null && cachedInput in 0..input) {
            cachedInput.toDouble() / input
        } else null
}

/** The part of all input that came from the provider's cache, over the replies whose provider says so. */
internal fun cacheShare(usages: List<TokenUsage?>): Double? {
    val told = usages.map(::tokenUsagePresentation).filter { it.cacheHitFraction != null }
    val input = told.sumOf { it.input?.toLong() ?: 0 }
    return if (input == 0L) null else told.sumOf { it.cachedInput?.toLong() ?: 0 }.toDouble() / input
}

internal fun tokenUsagePresentation(
    usage: TokenUsage?,
): TokenUsagePresentation {
    if (usage == null) return TokenUsagePresentation(null, null, null)
    val cachedInputTokenCount = usage.cachedInputTokenCount
    val uncachedInputTokenCount = usage.uncachedInputTokenCount
    val input = usage.inputTokenCount
        ?: if (
            cachedInputTokenCount != null &&
            uncachedInputTokenCount != null
        ) {
            TokenUsage.addCounts(
                cachedInputTokenCount,
                uncachedInputTokenCount,
            )
        } else {
            usage.outputTokenCount
                ?.let { output -> (usage.totalTokenCount - output).takeIf { it >= 0 } }
        }
    val output = usage.outputTokenCount
        ?: input?.let { inputCount ->
            (usage.totalTokenCount - inputCount).takeIf { it >= 0 }
        }
    return TokenUsagePresentation(
        input = input,
        cachedInput = usage.cachedInputTokenCount,
        output = output,
        generationTokensPerSecond = usage.generationDurationMs?.takeIf { it > 0 }
            ?.let { duration -> output?.takeIf { it > 0 }?.toDouble()?.times(1000.0)?.div(duration) },
    )
}
