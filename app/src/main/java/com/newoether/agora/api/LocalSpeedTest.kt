package com.newoether.agora.api

/** [P] is what a kind of model can run on. */
internal data class LocalSpeed<out P>(
    val processor: P,
    /** Null when the processor could not run the model. */
    val tokensPerSecond: Double?,
    val firstTokenSeconds: Double = 0.0,
    /** Shown to the user, because a faulty driver can be fast and write nonsense. */
    val reply: String = "",
) {
    val correct: Boolean
        get() = tokensPerSecond != null && listOf("one", "two", "three").all { it in reply.lowercase() }
}

/** Processors that calculate the model wrongly. If the CPU cannot count either, the model is to blame. */
internal fun <P> wrongProcessors(results: List<LocalSpeed<P>>, cpu: P): Set<P> =
    if (results.none { it.processor == cpu && it.correct }) emptySet()
    else results.filter { it.tokensPerSecond != null && !it.correct }.map { it.processor }.toSet()

/** Some models write an empty thought even when asked not to think. */
internal fun withoutThoughts(reply: String): String =
    reply.replace(Regex("<think>.*?(</think>|$)", RegexOption.DOT_MATCHES_ALL), "").trim()

internal fun tokensPerSecond(tokens: Int, firstNanos: Long, lastNanos: Long): Double? =
    if (tokens < 2 || lastNanos <= firstNanos) null else (tokens - 1) * 1e9 / (lastNanos - firstNanos)

/** Below this gain, the longer start and the risk of a faulty driver are not worth it. */
private const val WORTHWHILE_GAIN = 1.2

/**
 * The fastest processor that really counted, or the CPU if nothing is clearly faster. A faulty
 * driver can be fast and write nonsense.
 */
internal fun <P> idealProcessor(results: List<LocalSpeed<P>>, cpu: P): P {
    val cpuSpeed = results.find { it.processor == cpu }?.tokensPerSecond ?: 0.0
    return results
        .filter { it.correct }
        .filter { (it.tokensPerSecond ?: 0.0) >= cpuSpeed * WORTHWHILE_GAIN }
        .maxByOrNull { it.tokensPerSecond ?: 0.0 }?.processor ?: cpu
}

internal const val SPEED_TEST_PROMPT = "Count from one to ten in words."
/** Enough to reach ten with a sentence around it. */
internal const val SPEED_TEST_TOKENS = 96

/** Lets [modelPath] count to ten. Loading is not part of the measured time. */
internal suspend fun measureLocalSpeed(
    modelPath: String,
    threads: Int,
    kvCacheType: String,
    processor: LocalProcessor,
): LocalSpeed<LocalProcessor> {
    var result = LocalSpeed(processor, null)
    LocalModelRuntime.runChat(modelPath, 1024, threads, kvCacheType, processor) { engine ->
        if (engine.processor != processor) return@runChat
        val template = engine.applyTemplate(
            listOf(ChatTemplateMessage("user", SPEED_TEST_PROMPT)),
            enableThinking = false,
        ) ?: return@runChat
        val started = System.nanoTime()
        var first = 0L
        var last = 0L
        val reply = StringBuilder()
        engine.generate(template, temperature = 0f, maxTokens = SPEED_TEST_TOKENS).collect { event ->
            when (event) {
                is LlamaGenerationEvent.Text, is LlamaGenerationEvent.Thought -> {
                    last = System.nanoTime()
                    if (first == 0L) first = last
                    reply.append((event as? LlamaGenerationEvent.Text)?.value.orEmpty())
                }
                is LlamaGenerationEvent.Completed -> result = LocalSpeed(
                    processor,
                    tokensPerSecond(event.outputTokenCount, first, last),
                    (first - started) / 1e9,
                    withoutThoughts(reply.toString()),
                )
                else -> Unit
            }
        }
    }
    return result
}
