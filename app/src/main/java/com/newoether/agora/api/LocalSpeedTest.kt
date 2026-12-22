package com.newoether.agora.api

internal data class LocalSpeed(
    val processor: LocalProcessor,
    /** Null when the processor could not run the model. */
    val tokensPerSecond: Double?,
    val firstTokenSeconds: Double = 0.0,
    /** Shown to the user, because a faulty driver can be fast and write nonsense. */
    val reply: String = "",
)

internal fun tokensPerSecond(tokens: Int, firstNanos: Long, lastNanos: Long): Double? =
    if (tokens < 2 || lastNanos <= firstNanos) null else (tokens - 1) * 1e9 / (lastNanos - firstNanos)

/** Below this gain, the longer start and the risk of a faulty driver are not worth it. */
private const val WORTHWHILE_GAIN = 1.2

/**
 * The fastest processor that really counted, or the CPU if nothing is clearly faster. A faulty
 * driver can be fast and write nonsense.
 */
internal fun idealProcessor(results: List<LocalSpeed>): LocalProcessor {
    val cpu = results.find { it.processor == LocalProcessor.CPU }?.tokensPerSecond ?: 0.0
    return results
        .filter { result -> listOf("one", "two", "three").all { it in result.reply.lowercase() } }
        .filter { (it.tokensPerSecond ?: 0.0) >= cpu * WORTHWHILE_GAIN }
        .maxByOrNull { it.tokensPerSecond ?: 0.0 }?.processor ?: LocalProcessor.CPU
}

/** Lets [modelPath] count to ten. Loading is not part of the measured time. */
internal suspend fun measureLocalSpeed(
    modelPath: String,
    threads: Int,
    kvCacheType: String,
    processor: LocalProcessor,
): LocalSpeed {
    var result = LocalSpeed(processor, null)
    LocalModelRuntime.runChat(modelPath, 1024, threads, kvCacheType, processor) { engine ->
        if (engine.processor != processor) return@runChat
        val template = engine.applyTemplate(
            listOf(ChatTemplateMessage("user", "Count from one to ten in words.")),
            enableThinking = false,
        ) ?: return@runChat
        val started = System.nanoTime()
        var first = 0L
        var last = 0L
        val reply = StringBuilder()
        engine.generate(template, temperature = 0f, maxTokens = 48).collect { event ->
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
                    reply.toString().trim(),
                )
                else -> Unit
            }
        }
    }
    return result
}
