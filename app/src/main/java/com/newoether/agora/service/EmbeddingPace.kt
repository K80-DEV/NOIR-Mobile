package com.newoether.agora.service

import com.newoether.agora.api.EmbeddingProviderBusy
import com.newoether.agora.util.DebugLog
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Semaphore

/**
 * Sends up to [most] requests at the same time. Every time the provider says it is too much, one fewer is sent from then
 * on, and the refused one waits before it tries again.
 */
internal class EmbeddingPace(most: Int) {
    private val turns = Semaphore(most)
    private val allowed = AtomicInteger(most)

    /** Null when the provider stayed busy, or when [stopped] says that there is no time left. */
    suspend fun <T : Any> send(stopped: () -> Boolean, request: suspend () -> T): T? {
        turns.acquire()
        var keepTurn = false
        try {
            for (wait in WAITS_MS) {
                try {
                    return request()
                } catch (busy: EmbeddingProviderBusy) {
                    DebugLog.w("EmbeddingPace", busy.message.orEmpty())
                    if (!keepTurn && allowed.getAndUpdate { if (it > 1) it - 1 else it } > 1) keepTurn = true
                    var left = wait
                    while (left > 0) {
                        if (stopped()) return null
                        delay(minOf(left, 1_000L))
                        left -= 1_000L
                    }
                }
            }
            return null
        } finally {
            if (!keepTurn) turns.release()
        }
    }

    private companion object {
        val WAITS_MS = longArrayOf(2_000, 5_000, 10_000, 20_000, 40_000)
    }
}

/** Vectors of short texts, which chats repeat a lot ("yes", "thanks", "go on"). */
internal class RepeatedTexts {
    private val vectors = object : LinkedHashMap<String, FloatArray>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, FloatArray>) = size > 256
    }

    /** Vectors for [texts], of which [compute] only gets those that are new, each once. */
    suspend fun embed(texts: List<String>, compute: suspend (List<String>) -> List<FloatArray?>?): List<FloatArray?>? {
        val known = HashMap<String, FloatArray?>()
        synchronized(vectors) { texts.forEach { text -> vectors[text]?.let { known[text] = it } } }
        val open = texts.distinct().filterNot(known::containsKey)
        if (open.isNotEmpty()) {
            val computed = compute(open)?.takeIf { it.size == open.size } ?: return null
            open.zip(computed) { text, vector -> known[text] = vector }
            synchronized(vectors) {
                open.zip(computed) { text, vector -> if (vector != null && text.length <= 200) vectors[text] = vector }
            }
        }
        return texts.map(known::get)
    }
}
