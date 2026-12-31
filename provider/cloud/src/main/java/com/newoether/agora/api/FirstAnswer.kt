package com.newoether.agora.api

import java.net.SocketTimeoutException
import java.util.concurrent.TimeUnit
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okio.AsyncTimeout

/**
 * How long a service usually needs until its answer begins. A request can get lost on the way or at the service. Then nothing
 * comes for minutes, and the same request sent again is answered at once. So the first try gets a limit that fits this model.
 * Without enough experience, and on the user's own network, there is none: a model at home may read for a long time.
 */
class FirstAnswer internal constructor(private val nanos: () -> Long = System::nanoTime) {
    private val waits = object : LinkedHashMap<String, ArrayDeque<Long>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ArrayDeque<Long>>) = size > MODELS
    }

    /** One request. [usualMillis] is null if it may take as long as it wants. */
    inner class Wait internal constructor(private val key: String, private val usualMillis: Long?) {
        private val began = nanos()
        private var clock: AsyncTimeout? = null
        @Volatile private var lost = false

        /** [bytes] is everything that is sent, pictures too. A long chat that is not in the cache of the service takes longer as well. */
        internal fun limitMillis(bytes: Long): Long? =
            usualMillis?.takeIf { bytes >= 0 }?.let { it + bytes / BYTES_PER_MS }?.takeIf { it < MOST_MS }

        /** A clock of its own, because the time to read cannot be made longer again once the answer has begun. */
        internal fun begin(bytes: Long, cancel: () -> Unit) {
            val limit = limitMillis(bytes) ?: return
            clock = object : AsyncTimeout() {
                override fun timedOut() { lost = true; cancel() }
            }.apply { timeout(limit, TimeUnit.MILLISECONDS); enter() }
        }

        internal fun answered() { end(); heard(key, TimeUnit.NANOSECONDS.toMillis(nanos() - began)) }

        internal fun end() { clock?.exit(); clock = null }

        /** What really went wrong, if the clock has ended the request. */
        internal fun reason(failure: Throwable): Throwable =
            if (lost && failure is java.io.IOException) SocketTimeoutException("The answer did not begin: timeout").apply { initCause(failure) } else failure
    }

    /** [first] is false for a request that is sent again: that one gets all the time there is. */
    internal fun wait(url: String, model: String, first: Boolean): Wait {
        val host = url.toHttpUrlOrNull()?.host.orEmpty()
        val key = "$host $model"
        return Wait(key, if (first && !HttpClient.isLocalHost(host)) usual(key) else null)
    }

    @Synchronized
    private fun usual(key: String): Long? = waits[key]?.takeIf { it.size >= ENOUGH }?.let { maxOf(LEAST_MS, TIMES * it.max()) }

    @Synchronized
    private fun heard(key: String, millis: Long) {
        val known = waits.getOrPut(key) { ArrayDeque() }
        known.addLast(millis)
        if (known.size > KEPT) known.removeFirst()
    }

    companion object {
        internal val shared = FirstAnswer()
        private val current = ThreadLocal<Wait?>()

        /** Opens a request with this limit. */
        internal fun <T> during(url: String, model: String, first: Boolean, open: () -> T): T =
            during(shared.wait(url, model, first), open)

        internal fun <T> during(wait: Wait, open: () -> T): T {
            current.set(wait)
            try { return open() } finally { current.remove() }
        }

        internal fun bound(): Wait? = current.get()

        private const val MODELS = 32
        private const val ENOUGH = 3
        private const val KEPT = 12
        private const val TIMES = 6
        private const val LEAST_MS = 30_000L
        private const val BYTES_PER_MS = 20
        /** From here on, the usual limit of a request comes first. */
        private const val MOST_MS = 240_000L
    }
}
