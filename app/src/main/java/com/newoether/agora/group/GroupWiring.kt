package com.newoether.agora.group

import android.content.Context
import com.newoether.agora.connectors.ConnectorToolProvider
import com.newoether.agora.data.local.ChatEntity
import com.newoether.agora.di.AppContainer
import com.newoether.agora.tool.MemoryToolProvider
import com.newoether.agora.tool.RagToolProvider
import com.newoether.agora.tool.ShellToolProvider
import com.newoether.agora.tool.WebSearchToolProvider
import com.newoether.agora.viewmodel.GenerationRequestBuilder
import com.newoether.agora.viewmodel.GenerationToolExecutor
import com.newoether.agora.viewmodel.RagManager
import kotlinx.coroutines.CoroutineScope

/** Connects the groups to the app's own models, prompts and tools. */
internal class GroupWiring(container: AppContainer, context: Context, scope: CoroutineScope) {
    private val builder = GenerationRequestBuilder(
        settings = container.settingsRepository,
        convRepo = container.conversationRepository,
        memoryManager = container.memoryManager,
        skillManager = container.skillManager,
        providerRegistry = container.providerRegistry,
        ragManager = RagManager(container.conversationRepository, container.settingsRepository, context, scope) {},
        appContext = context,
    )

    // The group asked the user before, with everything the tool is about to do.
    private val services = ConnectorToolProvider(
        container.connectors, container.askUserController, { id, arguments -> context.getString(id, *arguments) }, asksItself = false,
    )
    private val tools = GenerationToolExecutor.of(
        listOf(
            WebSearchToolProvider(GroupTools.sameSite),
            MemoryToolProvider(container.memoryManager),
            RagToolProvider(container.conversationRepository),
            ShellToolProvider(container.sandboxManagerFactory).apply { confirm = { _, _, _, _, _ -> true } },
            container.mcpToolProvider,
            services,
        ),
    )

    val agent = GroupAgent(
        snapshot = { chat, run, model, settings ->
            builder.captureAdmissionSnapshot(
                conversationId = chat, runId = run, modelId = model,
                conversationOverride = ChatEntity(id = chat, title = "", modelId = model), conversationSettingsOverride = settings,
            )
        },
        selectedModel = { container.settingsRepository.selectedModel.value },
        tools = tools,
        isService = { container.connectors.active(it) != null },
        preview = { name, arguments -> services.preview(name, arguments) },
    )
    /** True while the AI of this phone writes in a group or asks its user. */
    val answering: Boolean get() = chats.seats.value.any { it.view.value.stage != GroupStage.IDLE }

    val chats = GroupChats(context, scope, agent) { GroupService.startIfNeeded(context) }
}
