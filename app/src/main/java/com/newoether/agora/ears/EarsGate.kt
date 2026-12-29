package com.newoether.agora.ears

import com.newoether.agora.assistant.DeviceToolProvider
import com.newoether.agora.call.CallsToolProvider
import com.newoether.agora.connectors.ConnectorToolProvider
import com.newoether.agora.tool.AskUserToolProvider
import com.newoether.agora.tool.GoalToolProvider
import com.newoether.agora.tool.MemoryToolProvider
import com.newoether.agora.tool.McpToolProvider
import com.newoether.agora.tool.SkillToolProvider
import com.newoether.agora.tool.TodoToolProvider
import com.newoether.agora.tool.ToolProvider
import com.newoether.agora.tool.ImageGenToolProvider
import com.newoether.agora.tool.LookBackToolProvider
import com.newoether.agora.tool.RagToolProvider
import com.newoether.agora.tool.ReadMoreToolProvider
import com.newoether.agora.tool.WebSearchToolProvider

/** What the AI may do when somebody calls it by voice on a locked phone. Whatever is not listed here needs an unlocked phone. */
internal object EarsGate {
    /** Set once the ears exist. Before that nobody can have called. */
    @Volatile
    var ears: Ears? = null

    fun refuse(conversationId: String?, provider: ToolProvider): String? = ears?.refuses(conversationId, need(provider))

    internal fun need(provider: ToolProvider): ToolNeed = when (provider) {
        is AskUserToolProvider, is GoalToolProvider, is TodoToolProvider, is WebSearchToolProvider, is ReadMoreToolProvider -> ToolNeed.NOTHING
        is DeviceToolProvider, is ConnectorToolProvider, is McpToolProvider, is MemoryToolProvider, is SkillToolProvider,
        is RagToolProvider, is LookBackToolProvider, is ImageGenToolProvider, is CallsToolProvider -> ToolNeed.TRUST
        else -> ToolNeed.UNLOCKED
    }
}
