package dev.entangle.app.data

/**
 * Heap-derived budget for reader bitmap caches.
 *
 * Reader caches previously used unrelated fixed sizes (24 MiB for manga pages, 20 MiB for bottom
 * reader previews), which is too much on a small-heap device and leaves memory unused on a large
 * one. The total follows the common LruCache convention of one eighth of the Java heap, clamped to
 * a range that keeps a useful working set without competing with WebView, PDF bitmaps or inference.
 */
internal object ReaderMemoryBudget {
    private const val MIN_TOTAL_BYTES = 24L * 1024 * 1024
    private const val MAX_TOTAL_BYTES = 128L * 1024 * 1024

    fun totalBytes(heapBytes: Long = Runtime.getRuntime().maxMemory()): Long = (heapBytes / 8).coerceIn(MIN_TOTAL_BYTES, MAX_TOTAL_BYTES)

    /** Half of the total, used for decoded manga pages. */
    fun mangaPageCacheBytes(heapBytes: Long = Runtime.getRuntime().maxMemory()): Int = (totalBytes(heapBytes) / 2).toInt()

    /** The remaining half, used for bottom-reader document previews. */
    fun readerPreviewCacheBytes(heapBytes: Long = Runtime.getRuntime().maxMemory()): Int =
        (totalBytes(heapBytes) - totalBytes(heapBytes) / 2).toInt()
}
