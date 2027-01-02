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
    /** So many characters of one result of a tool go to the AI. It can open the rest. */
    val result: Int = 24_000,
) {
    fun checked() = copy(tools = tools.coerceIn(0, MOST_TOOLS), thinking = thinking.coerceIn(0, MOST_THINKING), result = result.coerceIn(4_000, 100_000))

    companion object {
        // The same limits as on the NOIR server.
        const val MOST_TOOLS = 500
        const val MOST_THINKING = 200
    }
}
