package dev.entangle.app.data

/**
 * Access-ordered cache with a byte budget.
 *
 * Reader page caches were previously count-bounded maps with no ceiling on decoded bitmap bytes.
 * Entries are evicted least-recently-used first once [maxBytes] is exceeded.
 */
internal class ReaderPageCache<K, V>(
    private val maxBytes: Long,
    private val sizeOf: (V) -> Long,
) {
    private val entries = LinkedHashMap<K, V>(16, 0.75f, true)
    private var bytes = 0L

    val sizeBytes: Long get() = bytes

    operator fun get(key: K): V? = entries[key]

    operator fun set(
        key: K,
        value: V,
    ) {
        entries.remove(key)?.let { bytes -= sizeOf(it) }
        entries[key] = value
        bytes += sizeOf(value).coerceAtLeast(0L)
        trim()
    }

    fun removeWhere(predicate: (K) -> Boolean) {
        val iterator = entries.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if (predicate(entry.key)) {
                bytes -= sizeOf(entry.value)
                iterator.remove()
            }
        }
    }

    fun clear() {
        entries.clear()
        bytes = 0L
    }

    private fun trim() {
        val iterator = entries.entries.iterator()
        while (bytes > maxBytes && iterator.hasNext()) {
            val entry = iterator.next()
            bytes -= sizeOf(entry.value)
            iterator.remove()
        }
    }
}
