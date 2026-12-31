package com.newoether.agora.model

/** How long the first word of one request took, and whether its thinking could be seen. */
data class RequestPace(val waitMs: Long?, val thoughtSeen: Boolean)

/**
 * Aggregates provider usage without double-counting cumulative stream snapshots.
 *
 * A provider request may report usage multiple times; [observeRequestSnapshot] replaces the
 * current request snapshot. Only [finishRequest] adds that final snapshot to previous tool-loop
 * rounds.
 */
internal class RequestTokenUsageAccumulator(
    private val nowNanos: () -> Long = System::nanoTime,
) {
    private var firstContentNanos: Long? = null
    private var lastContentNanos: Long? = null
    private var completedGenerationNanos = 0L

    /** Of the request that ended last. */
    var pace: RequestPace? = null
        private set
    private var askedNanos: Long? = null
    private var waitNanos: Long? = null
    private var thoughtSeen = false

    fun observeGenerationContent(thought: Boolean = false) {
        if (!requestActive) return
        val now = nowNanos()
        if (thought) thoughtSeen = true
        if (waitNanos == null) waitNanos = askedNanos?.let { now - it }
        if (firstContentNanos == null) firstContentNanos = now
        lastContentNanos = now
    }

    fun pauseGeneration() {
        val first = firstContentNanos
        val last = lastContentNanos
        if (first != null && last != null && last > first) completedGenerationNanos += last - first
        firstContentNanos = null
        lastContentNanos = null
    }

    fun resetGenerationTiming() {
        firstContentNanos = null
        lastContentNanos = null
        completedGenerationNanos = 0L
    }

    private var completedUsage: TokenUsage? = null
    private var currentRequestUsage: TokenUsage? = null
    private var requestActive = false

    fun beginRequest() {
        check(!requestActive) { "A token-usage request is already active" }
        currentRequestUsage = null
        resetGenerationTiming()
        pace = null
        waitNanos = null
        thoughtSeen = false
        askedNanos = nowNanos()
        requestActive = true
    }

    /** Drops only the failed attempt; completed tool-round usage remains authoritative. */
    fun resetCurrentAttempt() {
        currentRequestUsage = null
        resetGenerationTiming()
        // When the next attempt really began is not known here.
        askedNanos = null
        waitNanos = null
        thoughtSeen = false
    }

    fun observeRequestSnapshot(usage: TokenUsage) {
        check(requestActive) { "Token usage arrived outside a provider request" }
        currentRequestUsage = usage
    }

    /** Closes the active request and returns its final usage snapshot, if the provider reported one. */
    fun finishRequest(cacheLoss: (TokenUsage) -> PromptCacheLoss? = { null }): TokenUsage? {
        if (!requestActive) return null
        pauseGeneration()
        pace = RequestPace(waitNanos?.div(1_000_000L), thoughtSeen)
        val requestUsage = currentRequestUsage?.let { usage ->
            usage.copy(
                generationDurationMs = usage.generationDurationMs
                    ?: (completedGenerationNanos / 1_000_000L).takeIf { it > 0 },
                responseDetails = cacheLoss(usage)
                    ?.let { (usage.responseDetails ?: ResponseDetails()).copy(cacheLoss = it) } ?: usage.responseDetails,
            )
        }
        requestUsage?.let { completedUsage = completedUsage?.plusRequest(it) ?: it }
        currentRequestUsage = null
        requestActive = false
        return requestUsage
    }

    fun snapshot(): TokenUsage? = when {
        completedUsage == null -> currentRequestUsage
        currentRequestUsage == null -> completedUsage
        else -> completedUsage?.plusRequest(checkNotNull(currentRequestUsage))
    }
}
