package dev.entangle.app.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderPageCountPolicyTest {
    @Test
    fun pdfUsesTheLargerOfPreviewAndMatchingFallback() {
        assertEquals(
            12,
            ReaderPageCountPolicy.count("application/pdf", 12, 5, "d1", "d1", 0) { 0 },
        )
        assertEquals(
            9,
            ReaderPageCountPolicy.count("application/pdf", 9, 20, "other", "d1", 0) { 0 },
        )
        assertEquals(
            1,
            ReaderPageCountPolicy.count("application/pdf", null, 0, null, "d1", 0) { 0 },
        )
    }

    @Test
    fun comicCountsArchiveEntriesWithAMinimumOfOne() {
        assertEquals(
            34,
            ReaderPageCountPolicy.count("application/vnd.comicbook+zip", null, 1, null, "d1", 0) { 34 },
        )
        assertEquals(
            1,
            ReaderPageCountPolicy.count("application/x-cbz", null, 1, null, "d1", 0) { 0 },
        )
    }

    @Test
    fun textUsesPassagesWithAMinimumOfOne() {
        assertEquals(7, ReaderPageCountPolicy.count("text/plain", null, 1, null, "d1", 7) { 0 })
        assertEquals(1, ReaderPageCountPolicy.count("text/plain", null, 1, null, "d1", 0) { 0 })
    }

    @Test
    fun archiveIsOnlyListedForComicDocuments() {
        var listed = 0
        ReaderPageCountPolicy.count("text/plain", null, 1, null, "d1", 3) {
            listed++
            3
        }

        assertEquals(0, listed)
    }
}
