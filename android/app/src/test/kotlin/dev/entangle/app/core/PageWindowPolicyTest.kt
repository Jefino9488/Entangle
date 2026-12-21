package dev.entangle.app.core

import org.junit.Assert.assertEquals
import org.junit.Test

class PageWindowPolicyTest {
    @Test
    fun retainRangeKeepsTwoBehindAndFourAhead() {
        assertEquals(8..14, PageWindowPolicy.retainRange(10))
    }

    @Test
    fun localPrefetchLooksBothDirectionsInPriorityOrder() {
        assertEquals(
            listOf(11, 12, 9),
            PageWindowPolicy.prefetchTargets(center = 10, direction = 1, pageCount = 20, cachedLocally = true),
        )
        assertEquals(
            listOf(9, 8, 11),
            PageWindowPolicy.prefetchTargets(center = 10, direction = -1, pageCount = 20, cachedLocally = true),
        )
    }

    @Test
    fun remotePrefetchOnlyReadsTheNextPage() {
        assertEquals(
            listOf(11),
            PageWindowPolicy.prefetchTargets(center = 10, direction = 1, pageCount = 20, cachedLocally = false),
        )
    }

    @Test
    fun targetsAreClippedToTheDocument() {
        assertEquals(
            listOf(1),
            PageWindowPolicy.prefetchTargets(center = 0, direction = 1, pageCount = 2, cachedLocally = true),
        )
        assertEquals(
            emptyList<Int>(),
            PageWindowPolicy.prefetchTargets(center = 0, direction = 1, pageCount = 1, cachedLocally = false),
        )
    }
}
