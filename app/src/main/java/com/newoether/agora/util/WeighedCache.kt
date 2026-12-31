package com.newoether.agora.util

/**
 * Keeps what was used last, up to [most] entries that weigh [weight] together. A count alone does not bound the memory:
 * one entry can hold a whole file. The newest entry always stays, so that something large on screen is not made anew
 * all the time.
 */
internal class WeighedCache<K : Any, V : Any>(private val most: Int, private val weight: Long, private val weigh: (K, V) -> Long) {
    private class Entry<V>(val value: V, val weight: Long)

    private val entries = LinkedHashMap<K, Entry<V>>(16, 0.75f, true)
    private var total = 0L

    @Synchronized operator fun get(key: K): V? = entries[key]?.value

    @Synchronized operator fun set(key: K, value: V) {
        entries.remove(key)?.let { total -= it.weight }
        val entry = Entry(value, weigh(key, value))
        entries[key] = entry
        total += entry.weight
        val oldest = entries.values.iterator()
        while (entries.size > 1 && (entries.size > most || total > weight)) {
            total -= oldest.next().weight
            oldest.remove()
        }
    }

    @Synchronized fun clear() {
        entries.clear()
        total = 0
    }

    @get:Synchronized val size get() = entries.size
}
