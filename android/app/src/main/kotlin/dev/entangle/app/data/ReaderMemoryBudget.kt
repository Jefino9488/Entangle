package dev.entangle.app.data

/**
 * Heap-derived budget for reader bitmap caches.
 *
 * The total follows the common LruCache convention of one eighth of the Java heap, clamped to a
 * range that keeps a useful working set without competing with WebView, PDF bitmaps or inference.
 * It is split evenly between the three caches that hold decoded pages; the split is provisional
 * until reader-paging memory is profiled on hardware.
 */
internal object ReaderMemoryBudget {
    private const val MIN_TOTAL_BYTES = 24L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 128L * 1024 * 1024
    private const val CACHE_SHARES = 3

    fun totalBytes(heapBytes: Long = Runtime.getRuntime().maxMemory()): Long = (heapBytes / 8).coerceIn(MIN_TOTAL_BYTES, MAX_TOTAL_BYTES)

    /** Decoded manga pages. */
    fun mangaPageCacheBytes(heapBytes: Long = Runtime.getRuntime().maxMemory()): Int = share(0, heapBytes)

    /** Bottom-reader document previews. */
    fun readerPreviewCacheBytes(heapBytes: Long = Runtime.getRuntime().maxMemory()): Int = share(1, heapBytes)

    /** Sliding PDF page window behind the main reader. */
    fun readerSlidingCacheBytes(heapBytes: Long = Runtime.getRuntime().maxMemory()): Int = share(2, heapBytes)

    private fun share(
        index: Int,
        heapBytes: Long,
    ): Int {
        val total = totalBytes(heapBytes)
        return (total * (index + 1) / CACHE_SHARES - total * index / CACHE_SHARES).toInt()
    }
}
