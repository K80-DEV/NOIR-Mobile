package com.newoether.agora.api.local

import android.content.Context
import android.os.Build
import android.os.Process
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.SamplerConfig
import com.newoether.agora.api.GenerationError
import com.newoether.agora.api.HardwareAcceleration
import com.newoether.agora.api.HttpClient
import com.newoether.agora.api.LOCAL_CONTEXT_CAPACITY_ERROR_CODE
import com.newoether.agora.api.LocalModelRuntime
import com.newoether.agora.api.LocalProcessor
import com.newoether.agora.api.ProviderConfig
import com.newoether.agora.api.StreamEvent
import com.newoether.agora.api.resolveRequest
import com.newoether.agora.data.LocalChatModelConfig
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.MessageStatus
import com.newoether.agora.model.Participant
import com.newoether.agora.util.DebugLog
import com.newoether.agora.viewmodel.GenerationCancelHandle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import java.io.File

internal fun pixelTpuAvailable(): Boolean =
    Build.VERSION.SDK_INT >= 31 && Build.MANUFACTURER.equals("Google", ignoreCase = true) &&
        Process.is64Bit() && "arm64-v8a" in Build.SUPPORTED_ABIS

/** `.litertlm` models also run on the GPU or CPU of any 64-bit ARM phone. */
internal fun liteRtAvailable(): Boolean = Process.is64Bit() && "arm64-v8a" in Build.SUPPORTED_ABIS

internal enum class LiteRtProcessor { TPU, GPU, CPU }

/** Best first. The GPU is left out after it crashed the app, or when the user wants the CPU. */
internal fun liteRtOrder(tpu: Boolean, state: HardwareAcceleration.State): List<LiteRtProcessor> = buildList {
    if (tpu) add(LiteRtProcessor.TPU)
    if (state.automatic || state.processor != LocalProcessor.CPU) add(LiteRtProcessor.GPU)
    add(LiteRtProcessor.CPU)
}

/** What each `.litertlm` file ran on since the app started, by path. */
internal val liteRtProcessors = MutableStateFlow(emptyMap<String, LiteRtProcessor>())

/** Tries the processors in order. A model built for a TPU only runs there, any other only elsewhere. */
private fun openEngine(context: Context, model: LocalChatModelConfig, window: Int): Pair<LiteRtProcessor, Engine> {
    val path = model.localFilePath
    val nativeDirectory = context.applicationInfo.nativeLibraryDir
    val tpu = pixelTpuAvailable() && File(nativeDirectory, "libLiteRtDispatch_GoogleTensor.so").isFile
    val order = liteRtOrder(tpu, HardwareAcceleration.state.value)
    val known = liteRtProcessors.value[path]?.takeIf { it in order }
    var failure: Throwable? = null
    for (processor in listOfNotNull(known) + (order - setOfNotNull(known))) {
        if (processor == LiteRtProcessor.GPU) HardwareAcceleration.begin(LocalProcessor.OPENCL)
        var engine: Engine? = null
        try {
            engine = Engine(EngineConfig(
                modelPath = path,
                backend = when (processor) {
                    LiteRtProcessor.TPU -> Backend.NPU(nativeLibraryDir = nativeDirectory)
                    LiteRtProcessor.GPU -> Backend.GPU()
                    LiteRtProcessor.CPU -> Backend.CPU()
                },
                maxNumTokens = window,
                cacheDir = context.cacheDir.absolutePath,
            ))
            engine.initialize()
            liteRtProcessors.update { it + (path to processor) }
            return processor to engine
        } catch (error: Exception) {
            failure = error
        } catch (error: LinkageError) {
            failure = error
        }
        DebugLog.e("PixelTpuChat", "The model does not run on the $processor", failure)
        runCatching { engine?.close() }
        if (processor == LiteRtProcessor.GPU) HardwareAcceleration.end()
    }
    throw IllegalStateException("No processor could load the model", failure)
}

internal fun liteRtResponse(
    context: Context,
    model: LocalChatModelConfig,
    messages: List<ChatMessage>,
    config: ProviderConfig,
): Flow<StreamEvent> = flow {
    if (!liteRtAvailable()) {
        emit(StreamEvent.Error(GenerationError.LocalModel("This device cannot run .litertlm models.")))
        return@flow
    }
    val window = minOf(config.maxContextWindow, model.nCtx).coerceAtLeast(1)
    val request = config.copy(maxContextWindow = window, tools = emptyList()).resolveRequest(messages)
    val transcript = request.messages.filter {
        it.participant != Participant.ERROR && it.status != MessageStatus.ERROR && it.text.isNotBlank()
    }
    val input = transcript.lastOrNull()?.takeIf { it.participant == Participant.USER }
    if (input == null || (config.includeImages && request.messages.any { it.images.isNotEmpty() })) {
        emit(StreamEvent.Error(GenerationError.LocalModel(".litertlm models need a text prompt.")))
        return@flow
    }

    try {
        LocalModelRuntime.runPixelTpuChat {
            val (processor, opened) = openEngine(context, model, window)
            try { opened.use { engine ->
                val conversationConfig = ConversationConfig(
                    systemInstruction = request.systemPrompt?.takeIf { it.isNotBlank() }?.let { Contents.of(it) },
                    initialMessages = transcript.dropLast(1).map {
                        if (it.participant == Participant.USER) Message.user(it.text) else Message.model(it.text)
                    },
                    samplerConfig = SamplerConfig(
                        topK = 64,
                        temperature = (config.temperature ?: model.temperature).toDouble(),
                        topP = (config.topP ?: model.topP).toDouble(),
                    ),
                    maxOutputToken = minOf(config.maxTokens ?: model.maxTokens, window).coerceAtLeast(1),
                )
                engine.createConversation(conversationConfig).use { conversation ->
                    val streamScope = HttpClient.boundStreamScope()
                    val cancel = GenerationCancelHandle { conversation.cancelProcess() }
                    streamScope?.register(cancel)
                    try {
                        conversation.sendMessageStream(input.text).collect { message ->
                            message.contents.contents.filterIsInstance<Content.Text>().forEach { part ->
                                if (part.text.isNotEmpty()) emit(StreamEvent.TextChunk(part.text))
                            }
                            if (message.finishReason == "max_tokens") {
                                emit(StreamEvent.Error(GenerationError.LocalModel(
                                    "The model reached its context limit.",
                                    LOCAL_CONTEXT_CAPACITY_ERROR_CODE,
                                )))
                            }
                        }
                    } finally {
                        streamScope?.unregister(cancel)
                    }
                }
            } } finally {
                if (processor == LiteRtProcessor.GPU) HardwareAcceleration.end()
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: LinkageError) {
        DebugLog.e("PixelTpuChat", "LiteRT could not load", error)
        emit(StreamEvent.Error(GenerationError.LocalModel("The LiteRT runtime could not start.")))
    } catch (error: Exception) {
        DebugLog.e("PixelTpuChat", ".litertlm generation failed", error)
        emit(StreamEvent.Error(GenerationError.LocalModel(
            "This phone could not run the model. Models built for a Tensor chip only run on that chip.",
        )))
    }
}
