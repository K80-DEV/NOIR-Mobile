package com.newoether.agora.service

import java.util.concurrent.atomic.AtomicInteger

/**
 * Counts work without an owner of its own that would be cut off if the app ended now: commands in
 * the background, downloads and backups. An update without a tap waits until nothing is left.
 */
internal object WorkInProgress {
    private val running = AtomicInteger()

    val any: Boolean get() = running.get() > 0

    suspend fun <T> during(work: suspend () -> T): T {
        running.incrementAndGet()
        try {
            return work()
        } finally {
            running.decrementAndGet()
        }
    }
}
