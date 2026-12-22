package com.tunjayoff.grawd.util

/** Thread-safe map that drops its least recently used entries once their summed weight exceeds [maxWeight]. */
class WeightedLruCache<K : Any, V : Any>(
    private val maxWeight: Long,
    private val weigh: (K, V) -> Long,
) {
    private class Entry<V>(val value: V, val weight: Long)

    private val entries = LinkedHashMap<K, Entry<V>>(16, 0.75f, true)
    private var totalWeight = 0L

    val size: Int @Synchronized get() = entries.size

    @Synchronized
    operator fun get(key: K): V? = entries[key]?.value

    @Synchronized
    operator fun set(key: K, value: V) {
        remove(key)
        val weight = weigh(key, value)
        // Storing it would push out everything else and still not fit
        if (weight > maxWeight) return
        entries[key] = Entry(value, weight)
        totalWeight += weight
        val oldestFirst = entries.entries.iterator()
        while (totalWeight > maxWeight) {
            totalWeight -= oldestFirst.next().value.weight
            oldestFirst.remove()
        }
    }

    /** Replaces an existing entry; does nothing when [key] is not cached. */
    @Synchronized
    fun update(key: K, change: (V) -> V) {
        entries[key]?.let { this[key] = change(it.value) }
    }

    @Synchronized
    fun remove(key: K) {
        entries.remove(key)?.let { totalWeight -= it.weight }
    }

    @Synchronized
    fun clear() {
        entries.clear()
        totalWeight = 0
    }
}
