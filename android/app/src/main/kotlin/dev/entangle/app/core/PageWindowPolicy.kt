package dev.entangle.app.core

/** Bounds and prefetch order for the reader's sliding PDF page window. */
internal object PageWindowPolicy {
    const val RETAIN_BEHIND: Int = 2
    const val RETAIN_AHEAD: Int = 4
    const val PREFETCH_DELAY_MS: Long = 250L

    fun retainRange(centerPage: Int): IntRange = (centerPage - RETAIN_BEHIND)..(centerPage + RETAIN_AHEAD)

    /**
     * Pages to prefetch after [center], in priority order. A locally cached document can read
     * ahead in both directions; a streamed remote document only prefetches the next page.
     */
    fun prefetchTargets(
        center: Int,
        direction: Int,
        pageCount: Int,
        cachedLocally: Boolean,
    ): List<Int> {
        val candidates =
            if (cachedLocally) {
                listOf(center + direction, center + 2 * direction, center - direction)
            } else {
                listOf(center + direction)
            }
        return candidates.filter { it in 0 until pageCount }
    }
}
