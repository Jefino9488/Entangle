package dev.entangle.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderMemoryBudgetTest {
    @Test
    fun smallHeapGetsTheMinimumWorkingSet() {
        assertEquals(24L * 1024 * 1024, ReaderMemoryBudget.totalBytes(64L * 1024 * 1024))
    }

    @Test
    fun largeHeapIsCapped() {
        assertEquals(128L * 1024 * 1024, ReaderMemoryBudget.totalBytes(8L * 1024 * 1024 * 1024))
    }

    @Test
    fun typicalHeapUsesOneEighth() {
        val heap = 512L * 1024 * 1024
        assertEquals(heap / 8, ReaderMemoryBudget.totalBytes(heap))
    }

    @Test
    fun cacheSharesSplitTheTotalWithoutOverlap() {
        val heap = 2L * 1024 * 1024 * 1024
        val shares =
            listOf(
                ReaderMemoryBudget.mangaPageCacheBytes(heap),
                ReaderMemoryBudget.readerPreviewCacheBytes(heap),
                ReaderMemoryBudget.readerSlidingCacheBytes(heap),
            ).map(Int::toLong)

        assertTrue(shares.all { it > 0 })
        assertEquals(ReaderMemoryBudget.totalBytes(heap), shares.sum())
    }
}
