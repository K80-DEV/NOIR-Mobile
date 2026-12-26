package com.newoether.agora.data

import kotlinx.serialization.Serializable

/** What stays word for word when a chat is compacted, and how far the AI can look back. */
@Serializable
data class NotebookSettings(
    val on: Boolean = true,
    /** Compact in the background after an answer, before the window is full. */
    val early: Boolean = true,
    /** So many tool calls are listed together with the notebook. */
    val tools: Int = 40,
    /** So many earlier thoughts can be opened. They are never sent along by themselves. */
    val thinking: Int = 20,
    /** Old results of tools are sent shortened. */
    val shortenResults: Boolean = false,
    /** A server of one's own reads the chat while the user still types. */
    val readAhead: Boolean = false,
) {
    fun checked() = copy(tools = tools.coerceIn(0, MOST_TOOLS), thinking = thinking.coerceIn(0, MOST_THINKING))

    companion object {
        const val MOST_TOOLS = 200
        const val MOST_THINKING = 100
    }
}
