package com.newoether.agora.api.local

import android.content.Context
import android.os.Build
import android.os.Process
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.Conversation
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.LiteRtLmJniException
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.ThinkingConfig
import com.newoether.agora.R
import com.newoether.agora.api.GenerationError
import com.newoether.agora.api.HardwareAcceleration
import com.newoether.agora.api.HttpClient
import com.newoether.agora.api.LOCAL_CONTEXT_CAPACITY_ERROR_CODE
import com.newoether.agora.api.LocalModelRuntime
import com.newoether.agora.api.LocalProcessor
import com.newoether.agora.api.ProviderConfig
import com.newoether.agora.api.StreamEvent
import com.newoether.agora.api.resolveRequest
import com.newoether.agora.api.util.RequestFormatException
import com.newoether.agora.api.util.buildToolCallId
import com.newoether.agora.data.LocalChatModelConfig
import com.newoether.agora.data.readsImages
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.ModelThinkingCapabilities
import com.newoether.agora.model.ThinkingProviderFamily
import com.newoether.agora.model.ThinkingResolution
import com.newoether.agora.model.TokenUsage
import com.newoether.agora.util.Constants
import com.newoether.agora.util.DebugLog
import com.newoether.agora.viewmodel.GenerationCancelHandle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import java.io.File
import java.util.UUID
import kotlin.random.Random

internal fun pixelTpuAvailable(): Boolean =
    Build.VERSION.SDK_INT >= 31 && Build.MANUFACTURER.equals("Google", ignoreCase = true) &&
        Process.is64Bit() && "arm64-v8a" in Build.SUPPORTED_ABIS

/** Such as "Tensor G4", or null on other phones. */
internal fun pixelChip(): String? =
    if (Build.VERSION.SDK_INT >= 31 && pixelTpuAvailable()) Build.SOC_MODEL else null

/** `.litertlm` models also run on the GPU or CPU of any 64-bit ARM phone. */
internal fun liteRtAvailable(): Boolean = Process.is64Bit() && "arm64-v8a" in Build.SUPPORTED_ABIS

/** [TPU] is the Pixel's TPU or the NPU of another phone. The name is stored, so it stays. */
internal enum class LiteRtProcessor {
    TPU, GPU, CPU;

    fun label(pixel: Boolean) = if (this == TPU && !pixel) "NPU" else name
}

/** Best first. The GPU is left out after it crashed the app, or when the user wants the CPU. */
internal fun liteRtOrder(tpu: Boolean, state: HardwareAcceleration.State): List<LiteRtProcessor> = buildList {
    if (tpu) add(LiteRtProcessor.TPU)
    if (state.automatic || state.processor != LocalProcessor.CPU) add(LiteRtProcessor.GPU)
    add(LiteRtProcessor.CPU)
}

/** What each `.litertlm` file ran on since the app started, by path. */
internal val liteRtProcessors = MutableStateFlow(emptyMap<String, LiteRtProcessor>())

/** A loaded `.litertlm` model. */
internal class LiteRtModel(private val engine: Engine, val processor: LiteRtProcessor, val usesGpu: Boolean) : AutoCloseable {
    /** Asks the model's own chat template, which is the only place that tells. */
    @OptIn(ExperimentalApi::class)
    val supportsTools: Boolean by lazy {
        val name = "noir_template_check"
        runCatching {
            engine.createConversation(ConversationConfig(
                systemInstruction = Contents.of("-"),
                tools = listOf(liteRtTool("""{"name":"$name","description":"-"}""")),
                automaticToolCalling = false,
            )).use { name in it.renderPrefaceIntoString() }
        }.getOrDefault(true)
    }

    fun conversation(config: ConversationConfig) = engine.createConversation(config)

    override fun close() = engine.close()
}

/** Counts the pictures in steps, so that one more does not load the model again. */
internal fun liteRtImageSlots(images: Int): Int = (images + 3) / 4 * 4

/** Where the part that looks at pictures can run, best first. Next to the TPU that is the CPU. */
internal fun liteRtVisionOrder(processor: LiteRtProcessor): List<LiteRtProcessor> = when (processor) {
    LiteRtProcessor.TPU -> listOf(LiteRtProcessor.CPU, LiteRtProcessor.TPU)
    LiteRtProcessor.GPU -> listOf(LiteRtProcessor.GPU, LiteRtProcessor.CPU)
    LiteRtProcessor.CPU -> listOf(LiteRtProcessor.CPU)
}

/** Tries the processors in order. A model built for a TPU only runs there, any other only elsewhere. */
@OptIn(ExperimentalApi::class)
internal fun openEngine(
    context: Context,
    path: String,
    window: Int,
    images: Int,
    order: List<LiteRtProcessor>,
): LiteRtModel {
    fun backend(processor: LiteRtProcessor) = when (processor) {
        LiteRtProcessor.TPU -> Backend.NPU(nativeLibraryDir = npuLibraryDir(context))
        LiteRtProcessor.GPU -> Backend.GPU()
        LiteRtProcessor.CPU -> Backend.CPU()
    }
    val known = (liteRtProcessors.value[path] ?: HardwareAcceleration.rememberedLiteRt(path))?.takeIf { it in order }
    var failure: Throwable? = null
    for (processor in listOfNotNull(known) + (order - setOfNotNull(known))) {
        for (vision in if (images == 0) listOf(null) else liteRtVisionOrder(processor)) {
            // The only way to get exact token counts. Left out on the TPU, where it was never tried.
            ExperimentalFlags.enableBenchmark = processor != LiteRtProcessor.TPU
            val gpu = processor == LiteRtProcessor.GPU || vision == LiteRtProcessor.GPU
            if (gpu) HardwareAcceleration.begin(LocalProcessor.OPENCL)
            if (processor == LiteRtProcessor.TPU) HardwareAcceleration.beginNpu(path)
            var engine: Engine? = null
            try {
                engine = Engine(EngineConfig(
                    modelPath = path,
                    backend = backend(processor),
                    visionBackend = vision?.let(::backend),
                    // Models for a TPU are built for one size.
                    maxNumTokens = window.takeIf { processor != LiteRtProcessor.TPU },
                    maxNumImages = images.takeIf { it > 0 },
                    cacheDir = context.cacheDir.absolutePath,
                ))
                engine.initialize()
                if (processor == LiteRtProcessor.TPU) HardwareAcceleration.npuWorked(path)
                // A speed test asks for a single processor, which says nothing about the best one.
                if (order.size > 1) liteRtProcessors.update { it + (path to processor) }
                return LiteRtModel(engine, processor, gpu)
            } catch (error: Exception) {
                failure = error
            } catch (error: LinkageError) {
                failure = error
            } finally {
                if (gpu) HardwareAcceleration.end()
                if (processor == LiteRtProcessor.TPU) HardwareAcceleration.endNpu()
            }
            DebugLog.e("PixelTpuChat", "The model does not run on the $processor (images: $vision)", failure)
            runCatching { engine?.close() }
        }
    }
    throw IllegalStateException("No processor could load the model", failure)
}

/** Token counts from the error of a prompt that does not fit: what it has and what is allowed. */
internal fun liteRtOverflow(message: String?): Pair<Int, Int>? =
    Regex("""maximum number of tokens allowed: (\d+) >= (\d+)""").find(message.orEmpty())
        ?.destructured?.let { (prompt, limit) -> (prompt.toIntOrNull() ?: 0) to (limit.toIntOrNull() ?: 0) }

@OptIn(ExperimentalApi::class)
internal fun liteRtResponse(
    context: Context,
    model: LocalChatModelConfig,
    messages: List<ChatMessage>,
    config: ProviderConfig,
    onToolsUnsupported: () -> Unit,
): Flow<StreamEvent> = flow {
    suspend fun fail(message: String, code: String? = null) =
        emit(StreamEvent.Error(GenerationError.LocalModel(message, code)))

    if (!liteRtAvailable()) return@flow fail("This device cannot run .litertlm models.")
    val window = minOf(config.maxContextWindow, model.nCtx).coerceAtLeast(1)
    val request = config.copy(maxContextWindow = window).resolveRequest(messages)
    val turns = try {
        liteRtTurns(
            if (config.includeImages) request.messages
            else request.messages.map { it.copy(images = emptyList()) },
        )
    } catch (error: RequestFormatException) {
        emit(StreamEvent.Error(GenerationError.RequestFormat(Constants.PROVIDER_LOCAL, error.violations.joinToString())))
        return@flow
    }
    if (turns.isEmpty()) return@flow fail("There is no message to answer.")
    val images = turns.sumOf { it.images.size }
    if (images > 0 && !model.readsImages()) return@flow fail("This .litertlm model cannot see images.")

    val order = liteRtOrder(npuReady(context, model.localFilePath), HardwareAcceleration.state.value)
    val slots = liteRtImageSlots(images)
    val maxTokens = minOf(config.maxTokens ?: model.maxTokens, window).coerceAtLeast(1)
    val thinking = ThinkingResolution.resolve(
        ModelThinkingCapabilities.forModel(ThinkingProviderFamily.LOCAL, config.modelId),
        config.thinkingEnabled, config.thinkingLevel, false, config.thinkingBudgetTokens,
    )
    try {
        LocalModelRuntime.runLiteRt(
            model.localFilePath, window, slots, order.map { it.name },
            open = { openEngine(context, model.localFilePath, window, slots, order) },
        ) { engine ->
            var tools = config.tools.orEmpty()
            val toolHistory = turns.any { it.calls.isNotEmpty() || it.results.isNotEmpty() }
            if ((tools.isNotEmpty() || toolHistory) && !engine.supportsTools) {
                if (toolHistory) return@runLiteRt fail("The local model chat template does not support tool calling.")
                DebugLog.w("PixelTpuChat", "Chat template of ${config.modelId} cannot express tools; answering without them")
                onToolsUnsupported()
                tools = emptyList()
            }
            val conversationConfig = ConversationConfig(
                systemInstruction = request.systemPrompt?.takeIf { it.isNotBlank() }?.let { Contents.of(it) },
                initialMessages = turns.dropLast(1).map { it.toMessage() },
                tools = tools.map { liteRtTool(it.liteRtDescription()) },
                // The TPU has its own way to pick words and does not accept another.
                samplerConfig = if (engine.processor == LiteRtProcessor.TPU) null else SamplerConfig(
                    topK = 64,
                    temperature = (config.temperature ?: model.temperature).toDouble(),
                    topP = (config.topP ?: model.topP).toDouble(),
                    seed = Random.nextInt(Int.MAX_VALUE),
                ),
                automaticToolCalling = false,
                extraContext = mapOf("enable_thinking" to thinking.enabled),
                maxOutputToken = maxTokens,
                thinkingConfig = ThinkingConfig(thinking.enabled),
            )
            if (engine.usesGpu) HardwareAcceleration.begin(LocalProcessor.OPENCL)
            if (engine.processor == LiteRtProcessor.TPU) HardwareAcceleration.beginNpu(model.localFilePath)
            try {
                engine.conversation(conversationConfig).use { answer(it, turns.last(), maxTokens) }
            } catch (error: LiteRtLmJniException) {
                val (prompt, limit) = liteRtOverflow(error.message) ?: throw error
                fail(context.getString(R.string.local_context_exceeded, prompt, limit), LOCAL_CONTEXT_CAPACITY_ERROR_CODE)
            } finally {
                if (engine.usesGpu) HardwareAcceleration.end()
                if (engine.processor == LiteRtProcessor.TPU) HardwareAcceleration.endNpu()
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: LinkageError) {
        DebugLog.e("PixelTpuChat", "LiteRT could not load", error)
        fail("The LiteRT runtime could not start.")
    } catch (error: Exception) {
        DebugLog.e("PixelTpuChat", ".litertlm generation failed", error)
        fail(if (HardwareAcceleration.npuCrashed(model.localFilePath)) {
            "NOIR closed unexpectedly while this model used the TPU or NPU. To try again, run the speed test under Settings, Hardware acceleration."
        } else "This phone could not run the model. Models built for one chip only run on that chip.")
    }
}

@OptIn(ExperimentalApi::class)
private suspend fun FlowCollector<StreamEvent>.answer(conversation: Conversation, input: LiteRtTurn, maxTokens: Int) {
    val streamScope = HttpClient.boundStreamScope()
    val cancel = GenerationCancelHandle { conversation.cancelProcess() }
    // Unique per request: every round of tool calls counts from 0 again.
    val toolStreamPrefix = "local_tool_${UUID.randomUUID()}"
    val calls = mutableListOf<StreamEvent.ToolCallRequest>()
    var contextFull = false
    var chunks = 0
    streamScope?.register(cancel)
    try {
        conversation.sendMessageStream(input.toMessage()).collect { message ->
            chunks++
            message.channels.values.forEach { if (it.isNotEmpty()) emit(StreamEvent.ThoughtChunk(it)) }
            message.contents.contents.filterIsInstance<Content.Text>().forEach { part ->
                if (part.text.isNotEmpty()) emit(StreamEvent.TextChunk(part.text))
            }
            message.toolCalls.forEach { call ->
                val arguments = liteRtArguments(call.arguments)
                val streamKey = "${toolStreamPrefix}_${calls.size}"
                val id = buildToolCallId("${call.name}:${calls.size}", arguments)
                calls += StreamEvent.ToolCallRequest(id, call.name, arguments, streamKey = streamKey)
                emit(StreamEvent.ToolCallUpdate(streamKey = streamKey, id = id, name = call.name, arguments = arguments))
            }
            if (message.finishReason == "max_tokens") contextFull = true
        }
    } catch (cancelled: CancellationException) {
        // Otherwise the model would write on to the end, and closing the conversation waits for that.
        conversation.cancelProcess()
        throw cancelled
    } finally {
        streamScope?.unregister(cancel)
    }
    if (calls.size == 1) emit(calls.single()) else if (calls.isNotEmpty()) emit(StreamEvent.ToolCallsRequest(calls))

    val counts = runCatching { conversation.getBenchmarkInfo() }.getOrNull()
    // Without exact counts, one piece of the answer is about one token.
    val output = counts?.lastDecodeTokenCount ?: chunks
    val prompt = counts?.lastPrefillTokenCount
        ?: runCatching { conversation.getTokenCount() - output }.getOrDefault(0).coerceAtLeast(0)
    if (prompt > 0) {
        emit(StreamEvent.UsageUpdate(TokenUsage(
            totalTokenCount = prompt + output, inputTokenCount = prompt, outputTokenCount = output,
        )))
    }
    if (contextFull) {
        emit(StreamEvent.Error(GenerationError.LocalModel(
            "Local context window was exhausted before generation completed.", LOCAL_CONTEXT_CAPACITY_ERROR_CODE,
        )))
    } else if (calls.isEmpty() && output >= maxTokens) {
        emit(StreamEvent.Error(GenerationError.OutputTruncated(Constants.PROVIDER_LOCAL, "max_tokens")))
    }
}
