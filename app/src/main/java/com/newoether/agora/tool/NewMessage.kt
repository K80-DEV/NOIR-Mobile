package com.newoether.agora.tool

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.selects.select

/**
 * Tells a tool that the user has written in the meantime. A message goes to the model once its tools are done, so one that only
 * waits for something ends then. What it waited for goes on.
 */
internal class NewMessage(val isThere: () -> Boolean) : AbstractCoroutineContextElement(NewMessage) {
    companion object Key : CoroutineContext.Key<NewMessage>
}

internal suspend fun userHasWritten(): Boolean = currentCoroutineContext()[NewMessage]?.isThere?.invoke() == true

/** Null if the user has written before [work] was done. */
internal suspend fun <T : Any> untilUserWrites(work: suspend () -> T): T? {
    val message = currentCoroutineContext()[NewMessage] ?: return work()
    return coroutineScope {
        val done = async { work() }
        val written = async { while (!message.isThere()) delay(LOOK_MS) }
        try {
            select<T?> {
                done.onAwait { it }
                written.onAwait { null }
            }
        } finally {
            done.cancel()
            written.cancel()
        }
    }
}

private const val LOOK_MS = 300L
