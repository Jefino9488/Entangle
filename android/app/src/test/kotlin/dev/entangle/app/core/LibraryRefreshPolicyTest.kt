package dev.entangle.app.core

import dev.entangle.app.domain.LibraryDocument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryRefreshPolicyTest {
    @Test
    fun unchangedLibraryNeedsNoRefresh() {
        val docs = listOf(document("a"), document("b"))
        val decision = LibraryRefreshPolicy.decide(docs, docs, docs.first())

        assertFalse(decision.indexingChanged)
        assertFalse(decision.readyCountChanged)
        assertFalse(decision.cacheChanged)
        assertFalse(decision.selectedMetadataChanged)
        assertFalse(decision.readerDataChanged)
        assertFalse(decision.passageLinksChanged)
    }

    @Test
    fun indexedPassageChangeRefreshesReaderData() {
        val previous = listOf(document("a", indexed = 10))
        val current = listOf(document("a", indexed = 20))
        val decision = LibraryRefreshPolicy.decide(previous, current, previous.first())

        assertTrue(decision.indexingChanged)
        assertTrue(decision.readerDataChanged)
        assertTrue(decision.selectedMetadataChanged)
    }

    @Test
    fun readyCountChangeInvalidatesCacheAndPassageLinks() {
        val previous = listOf(document("a", state = "indexing"))
        val current = listOf(document("a", state = "ready"))
        val decision = LibraryRefreshPolicy.decide(previous, current, previous.first())

        assertTrue(decision.readyCountChanged)
        assertTrue(decision.cacheChanged)
        assertTrue(decision.passageLinksChanged)
    }

    @Test
    fun cachedLocallyChangeInvalidatesCacheButNotReaderData() {
        val previous = listOf(document("a", cached = true))
        val current = listOf(document("a", cached = false))
        val decision = LibraryRefreshPolicy.decide(previous, current, previous.first())

        assertTrue(decision.cacheChanged)
        assertFalse(decision.readerDataChanged)
        assertTrue(decision.selectedMetadataChanged)
    }

    @Test
    fun selectedDocumentDisappearingIsTreatedAsChanged() {
        val previous = listOf(document("a"))
        val decision = LibraryRefreshPolicy.decide(previous, emptyList(), previous.first())

        assertTrue(decision.selectedMetadataChanged)
        assertEquals(null, decision.selected)
    }

    private companion object {
        fun document(
            id: String,
            indexed: Int = 0,
            state: String = "ready",
            cached: Boolean = true,
        ) = LibraryDocument(
            id = id,
            title = "Book $id",
            localPath = "/tmp/$id",
            mediaType = "text/plain",
            ingestionState = state,
            indexedPassages = indexed,
            cachedLocally = cached,
        )
    }
}
