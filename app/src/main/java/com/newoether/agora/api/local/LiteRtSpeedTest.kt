package com.newoether.agora.api.local

import android.content.Context
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.newoether.agora.api.HardwareAcceleration
import com.newoether.agora.api.LocalModelRuntime
import com.newoether.agora.api.LocalProcessor
import com.newoether.agora.api.LocalSpeed
import com.newoether.agora.api.SPEED_TEST_PROMPT
import com.newoether.agora.api.SPEED_TEST_TOKENS
import com.newoether.agora.api.idealProcessor
import com.newoether.agora.api.tokensPerSecond
import com.newoether.agora.api.withoutThoughts
import com.newoether.agora.util.DebugLog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.update

/** What the speed test tries for `.litertlm` models. The GPU is left out after it crashed the app. */
internal fun liteRtTestProcessors(tpu: Boolean, unsafe: Set<LocalProcessor>): List<LiteRtProcessor> = buildList {
    if (tpu) add(LiteRtProcessor.TPU)
    add(LiteRtProcessor.CPU)
    if (LocalProcessor.OPENCL !in unsafe) add(LiteRtProcessor.GPU)
}

/** From now on the model starts on what was best, if the settings allow it. */
internal fun reportLiteRtSpeeds(path: String, results: List<LocalSpeed<LiteRtProcessor>>) {
    val worked = results.filter { it.tokensPerSecond != null }
    if (worked.isEmpty()) return
    val best = worked.singleOrNull()?.processor ?: idealProcessor(worked, LiteRtProcessor.CPU)
    HardwareAcceleration.rememberLiteRt(path, best)
    liteRtProcessors.update { it + (path to best) }
}

/** Lets a `.litertlm` model count to ten on one processor. Loading is not part of the measured time. */
@OptIn(ExperimentalApi::class)
internal suspend fun measureLiteRtSpeed(context: Context, path: String, processor: LiteRtProcessor): LocalSpeed<LiteRtProcessor> {
    var result = LocalSpeed(processor, null)
    if (!liteRtAvailable()) return result
    val order = listOf(processor)
    try {
        LocalModelRuntime.runLiteRt(path, 1024, 0, order.map { it.name }, { openEngine(context, path, 1024, 0, order) }) { engine ->
            if (engine.usesGpu) HardwareAcceleration.begin(LocalProcessor.OPENCL)
            if (processor == LiteRtProcessor.TPU) HardwareAcceleration.beginNpu(path)
            try {
                engine.conversation(ConversationConfig(
                    // Always the likeliest word. The TPU does not accept a choice.
                    samplerConfig = if (processor == LiteRtProcessor.TPU) null else SamplerConfig(topK = 1, topP = 1.0, temperature = 1.0),
                    automaticToolCalling = false,
                    extraContext = mapOf("enable_thinking" to false),
                    maxOutputToken = SPEED_TEST_TOKENS,
                    thinkingConfig = ThinkingConfig(false),
                )).use { conversation ->
                    val started = System.nanoTime()
                    var first = 0L
                    var last = 0L
                    var pieces = 0
                    val reply = StringBuilder()
                    try {
                        conversation.sendMessageStream(SPEED_TEST_PROMPT).collect { message ->
                            last = System.nanoTime()
                            if (first == 0L) first = last
                            pieces++
                            message.contents.contents.filterIsInstance<Content.Text>().forEach { reply.append(it.text) }
                        }
                    } catch (cancelled: CancellationException) {
                        conversation.cancelProcess()
                        throw cancelled
                    }
                    val tokens = runCatching { conversation.getBenchmarkInfo().lastDecodeTokenCount }.getOrDefault(pieces)
                    result = LocalSpeed(
                        processor, tokensPerSecond(tokens, first, last), (first - started) / 1e9, withoutThoughts(reply.toString()),
                    )
                }
            } finally {
                if (engine.usesGpu) HardwareAcceleration.end()
                if (processor == LiteRtProcessor.TPU) HardwareAcceleration.endNpu()
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: LinkageError) {
        DebugLog.e("LiteRtSpeedTest", "LiteRT could not load", error)
    } catch (error: Exception) {
        DebugLog.e("LiteRtSpeedTest", "The model did not run on the $processor", error)
    }
    return result
}
