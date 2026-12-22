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
import com.newoether.agora.api.HttpClient
import com.newoether.agora.api.LOCAL_CONTEXT_CAPACITY_ERROR_CODE
import com.newoether.agora.api.LocalModelRuntime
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
import kotlinx.coroutines.flow.flow
import java.io.File

internal fun pixelTpuAvailable(): Boolean =
    Build.VERSION.SDK_INT >= 31 && Build.MANUFACTURER.equals("Google", ignoreCase = true) &&
        Process.is64Bit() && "arm64-v8a" in Build.SUPPORTED_ABIS

internal fun pixelTpuResponse(
    context: Context,
    model: LocalChatModelConfig,
    messages: List<ChatMessage>,
    config: ProviderConfig,
): Flow<StreamEvent> = flow {
    val nativeDirectory = context.applicationInfo.nativeLibraryDir
    if (!pixelTpuAvailable() || !File(nativeDirectory, "libLiteRtDispatch_GoogleTensor.so").isFile) {
        emit(StreamEvent.Error(GenerationError.LocalModel("This device or build cannot use the Pixel TPU.")))
        return@flow
    }
    val window = minOf(config.maxContextWindow, model.nCtx).coerceAtLeast(1)
    val request = config.copy(maxContextWindow = window, tools = emptyList()).resolveRequest(messages)
    val transcript = request.messages.filter {
        it.participant != Participant.ERROR && it.status != MessageStatus.ERROR && it.text.isNotBlank()
    }
    val input = transcript.lastOrNull()?.takeIf { it.participant == Participant.USER }
    if (input == null || (config.includeImages && request.messages.any { it.images.isNotEmpty() })) {
        emit(StreamEvent.Error(GenerationError.LocalModel("Pixel TPU chat requires a text prompt.")))
        return@flow
    }

    try {
        LocalModelRuntime.runPixelTpuChat {
            val engineConfig = EngineConfig(
                modelPath = model.localFilePath,
                backend = Backend.NPU(nativeLibraryDir = nativeDirectory),
                maxNumTokens = window,
                cacheDir = context.cacheDir.absolutePath,
            )
            Engine(engineConfig).use { engine ->
                engine.initialize()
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
                                    "The Pixel TPU model reached its context limit.",
                                    LOCAL_CONTEXT_CAPACITY_ERROR_CODE,
                                )))
                            }
                        }
                    } finally {
                        streamScope?.unregister(cancel)
                    }
                }
            }
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: LinkageError) {
        DebugLog.e("PixelTpuChat", "Google Tensor runtime could not load", error)
        emit(StreamEvent.Error(GenerationError.LocalModel("The Google Tensor runtime could not start.")))
    } catch (error: Exception) {
        DebugLog.e("PixelTpuChat", "Pixel model generation failed", error)
        emit(StreamEvent.Error(GenerationError.LocalModel(
            "Pixel TPU generation failed. Check that the model is built for this Tensor chip.",
        )))
    }
}
