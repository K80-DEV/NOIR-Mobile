package com.newoether.agora.viewmodel

import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.MessageGenerationBoundaryResolver
import com.newoether.agora.util.Constants

private const val FULL_TURNS = 3
private const val STEP = 4
private const val LONG = 1_500
private const val KEPT = 500

/**
 * Sends old results of tools shortened. The last messages keep everything. The border moves on only every
 * fourth message of the user: each move changes the beginning of the request, and a server then reads it anew.
 */
internal fun List<ChatMessage>.withShortResults(on: Boolean): List<ChatMessage> {
    if (!on) return this
    val turns = indices.filter { MessageGenerationBoundaryResolver.isRealUser(this[it]) }
    val old = (turns.size - FULL_TURNS).let { it - it.mod(STEP) }
    if (old <= 0) return this
    return mapIndexed { index, message ->
        if (index >= turns[old] || !message.id.startsWith(Constants.RESULT_MSG_PREFIX) && !message.id.startsWith(Constants.TOOL_MSG_PREFIX)) message else message.copy(
            text = if (message.id.startsWith(Constants.RESULT_MSG_PREFIX)) message.text.shortened() else message.text,
            segments = message.segments?.map { if (it.type == "tool") it.copy(toolResult = it.toolResult?.shortened()) else it },
            toolCall = message.toolCall?.let { it.copy(result = it.result.shortened()) },
        )
    }
}

private fun String.shortened() = if (length <= LONG) this else
    take(KEPT) + "\n[… $length characters, shortened because it is old. Use look_back with what=tools, or run the tool again.]"
