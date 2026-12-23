package com.newoether.agora.viewmodel

import com.newoether.agora.api.ProviderConfig
import com.newoether.agora.api.ProviderRequestInput
import com.newoether.agora.api.ProviderRequestResolver
import com.newoether.agora.api.ToolDefinition
import com.newoether.agora.model.ChatMessage
import com.newoether.agora.model.Participant
import com.newoether.agora.model.PromptCacheLoss
import com.newoether.agora.model.TokenUsage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Compares each request of a chat with the one before. A provider reuses only what is the same from the
 * very start, so the first difference tells why it did not. Keeps hashes, in memory only.
 */
internal object PromptCacheWatch {
    /** [timeless] is the same text without dates and times. */
    private data class Part(val hash: Int, val timeless: Int)

    private class Request(
        val provider: String,
        val model: String,
        val tools: Int,
        val prompt: Part,
        val messages: List<Part>,
        val hasReply: Boolean,
        val at: Long,
    )

    private class Chat(var last: Request? = null, var current: Request? = null)

    private const val MAX_CHATS = 32
    /** Below this, a share is worth an explanation. */
    const val LOW_SHARE = 0.5
    /** Hardly any provider keeps less than this. */
    private const val SHORT_TOKENS = 1024
    /** The shortest time after which providers forget. */
    private const val PAUSE_MS = 5 * 60_000L
    private val times = Regex("""\d{4}-\d{2}-\d{2}( (Mon|Tue|Wed|Thu|Fri|Sat|Sun)\b)?|\d{1,2}:\d{2}(:\d{2})?""")

    private val chats = object : LinkedHashMap<String, Chat>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Chat>) = size > MAX_CHATS
    }

    /** The same request, remembered at the moment it is put together. */
    fun watch(config: ProviderConfig, chatId: String, provider: String): ProviderConfig {
        val resolver = config.requestResolver ?: return config
        return config.copy(requestResolver = ProviderRequestResolver { messages, using ->
            resolver.resolve(messages, using).also { remember(chatId, provider, using.modelId, using.tools.orEmpty(), it) }
        })
    }

    suspend fun remember(
        chatId: String, provider: String, model: String, tools: List<ToolDefinition>, input: ProviderRequestInput,
        now: Long = System.currentTimeMillis(),
    ) = withContext(Dispatchers.Default) {
        val request = Request(
            provider, model, tools.hashCode(), part(input.systemPrompt.orEmpty()), input.messages.map(::part),
            input.messages.any { it.participant == Participant.MODEL }, now,
        )
        synchronized(chats) { chats.getOrPut(chatId, ::Chat).current = request }
    }

    /** Closes the request. Null when enough came from the cache, or when nothing is known. */
    fun finish(chatId: String, usage: TokenUsage?): PromptCacheLoss? {
        val (last, current) = synchronized(chats) {
            val chat = chats[chatId] ?: return null
            val request = chat.current ?: return null
            val before = chat.last
            chat.last = request
            chat.current = null
            before to request
        }
        val input = usage?.inputTokenCount ?: return null
        val cached = usage.cachedInputTokenCount ?: return null
        if (input <= 0 || cached >= input * LOW_SHARE) return null
        if (last == null) return if (current.hasReply) null else PromptCacheLoss.FIRST
        val before = listOf(last.prompt) + last.messages
        val after = listOf(current.prompt) + current.messages
        val changed = before.indices.firstOrNull { before[it].hash != after.getOrNull(it)?.hash }
        return when {
            last.provider != current.provider || last.model != current.model -> PromptCacheLoss.MODEL
            last.tools != current.tools -> PromptCacheLoss.TOOLS
            changed != null && before[changed].timeless == after.getOrNull(changed)?.timeless -> PromptCacheLoss.TIME
            changed == 0 -> PromptCacheLoss.PROMPT
            changed != null -> PromptCacheLoss.HISTORY
            input < SHORT_TOKENS -> PromptCacheLoss.SHORT
            current.at - last.at > PAUSE_MS -> PromptCacheLoss.PAUSE
            else -> PromptCacheLoss.PROVIDER
        }
    }

    private fun part(message: ChatMessage): Part {
        val rest = listOf(message.participant.name, message.images, message.compactPlan,
            message.toolCall?.let { listOf(it.toolName, it.arguments, it.result) })
        return part(message.text).let { Part(31 * it.hash + rest.hashCode(), 31 * it.timeless + rest.hashCode()) }
    }

    private fun part(text: String) = Part(text.hashCode(), times.replace(text, "").hashCode())
}
