package com.newoether.agora.viewmodel

import com.newoether.agora.data.AttachmentModes
import com.newoether.agora.data.VideoDefault
import com.newoether.agora.data.readsImages
import com.newoether.agora.data.repository.SettingsRepository
import com.newoether.agora.model.AttachmentImportState
import com.newoether.agora.model.AttachmentStorage
import com.newoether.agora.model.ModelId
import com.newoether.agora.model.SelectedAttachment
import com.newoether.agora.ui.chat.VideoSliceDefaults
import com.newoether.agora.util.Constants
import com.newoether.agora.util.FileValidator
import kotlinx.coroutines.flow.*

/** Apply defaults once, after MIME classification. Existing items always keep their chosen route. */
internal data class AttachmentPolicy(
    val modes: AttachmentModes,
    val enabled: Boolean,
    val available: Boolean,
    val modelId: String = "",
    val tools: Boolean = true,
    val vision: Boolean = true,
    /** False only for a model that runs in this app. Others are asked, and answer for themselves. */
    val video: Boolean = false,
    /** Remembers the last choice for a model, only to preselect it the next time. */
    val rememberVideo: ((String, Boolean) -> Unit)? = null,
) {
    val prefersFullVideo get() = video && modelId in modes.fullVideoModels
    val links get() = enabled && available && tools

    fun admit(item: SelectedAttachment): SelectedAttachment {
        // An explicit link captured before a toggle must never turn into an inline disclosure.
        val link = (enabled && modes.link(item.type)) ||
            (!enabled && item.storage.isLocalSandbox) || !item.canEmbed()
        return item.copy(storage = if (link) AttachmentStorage.LOCAL_SANDBOX_PENDING else AttachmentStorage.APP_PRIVATE)
    }

    /** A new video gets the choice from Settings, so nobody is asked. A model on the phone only takes snapshots. */
    fun presetVideo(item: SelectedAttachment): SelectedAttachment {
        if (item.type != "video" || item.storage.isLocalSandbox || item.frameCount != null ||
            modes.videoDefault == VideoDefault.ASK) return item
        val duration = item.videoDurationMs ?: 0L
        val frames = VideoSliceDefaults.defaultFrameCount(duration)
        return item.copy(frameCount = frames, sliceIntervalMs = duration / frames,
            fullVideo = video && modes.videoDefault == VideoDefault.FULL)
    }

    fun conflict(item: SelectedAttachment): Boolean = when {
        item.storage.isLocalSandbox -> !links || item.importState == AttachmentImportState.FAILED
        item.type != "file" -> !vision || (item.fullVideo && !video)
        else -> !item.canEmbed()
    }

    fun forModel(settings: SettingsRepository, model: String): AttachmentPolicy {
        val id = ModelId.parse(model)
        if (acceptsVideo(id.providerName)) return copy(
            modelId = model,
            video = true,
            rememberVideo = settings::setFullVideo,
        )
        val local = settings.localChatModels.value.firstOrNull { it.modelId == id.modelName }
        return copy(
            modelId = model,
            tools = id.modelName !in settings.localToolIncapableModels.value,
            vision = local == null || local.readsImages(),
        )
    }
}

internal fun SelectedAttachment.canEmbed(): Boolean =
    type != "file" || FileValidator.routeForMimeType(mimeType) == FileValidator.AttachmentRoute.TEXT ||
        (!storage.isLocalSandbox && preparedText != null)

internal fun SelectedAttachment.canReconfigure(): Boolean =
    draftOriginal != null && storage != AttachmentStorage.LOCAL_SANDBOX_RUNTIME && !unavailable

internal fun ConversationComposerController.canSend(items: List<SelectedAttachment>): Boolean {
    if (items.isEmpty()) return true
    val current = attachmentPolicy() ?: return true
    return items.none { current.conflict(it) }
}

/** Pass null for an unprepared page or frame. No file IO is needed for either estimate. */
internal fun AttachmentPolicy.imageCost(item: SelectedAttachment?, count: Int): Long {
    val estimator = com.newoether.agora.api.util.ContextTokenEstimator.forModel(modelId)
    if (item == null || item.imageArtifacts.isEmpty() || item.storage.isLocalSandbox || item.imageArtifacts.size != count) {
        return estimator.imageTokens(com.newoether.agora.api.util.tokens.ImageDescriptor()) * count
    }
    return item.imageArtifacts.sumOf {
        estimator.imageTokens(com.newoether.agora.api.util.tokens.ImageDescriptor(it.sizeBytes, it.width, it.height))
    }
}

internal fun AttachmentPolicy.videoCost(durationMs: Long): Long =
    com.newoether.agora.api.util.ContextTokenEstimator.forModel(modelId).videoTokens(durationMs)

internal fun ChatViewModel.activeAttachmentPolicy() = AttachmentPolicy(
    settings.attachmentModes.value, settings.sandboxEnabled.value, sandboxAttachmentReady,
).forModel(settings, currentActiveModel.value)

internal fun ChatViewModel.attachmentPolicyFlow() =
    combine(
        settings.attachmentModes, settings.sandboxEnabled, currentActiveModel,
        settings.localToolIncapableModels, settings.localChatModels,
    ) { _, _, _, _, _ -> Unit }.combine(sandboxManager?.isInstallingRootfs ?: flowOf(false)) { _, _ ->
        activeAttachmentPolicy()
    }.flowOn(kotlinx.coroutines.Dispatchers.IO).distinctUntilChanged()
