package dev.entangle.app.core

import dev.entangle.app.domain.SourcePassage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WordLookupPolicyTest {
    @Test
    fun keepsOnlyPassagesContainingTheTermOrHeadword() {
        val passages =
            listOf(
                passage("1", "d1", "the Nerve impulse"),
                passage("2", "d2", "unrelated text"),
                passage("3", "d3", "nerves everywhere"),
            )

        val result = WordLookupPolicy.citations(passages, term = "nerve", headword = "nerves", currentDocumentId = "d1")

        assertEquals(listOf("3", "1"), result.map { it.id })
    }

    @Test
    fun keepsOneCitationPerDocument() {
        val passages =
            listOf(
                passage("1", "d1", "nerve first"),
                passage("2", "d1", "nerve second"),
                passage("3", "d2", "nerve other"),
            )

        val result = WordLookupPolicy.citations(passages, term = "nerve", headword = "nerve", currentDocumentId = "d1")

        assertEquals(listOf("3", "1"), result.map { it.id })
    }

    @Test
    fun respectsTheLimit() {
        val passages = (1..10).map { passage("$it", "d$it", "nerve") }

        assertEquals(
            WordLookupPolicy.MAX_CITATIONS,
            WordLookupPolicy.citations(passages, term = "nerve", headword = "nerve", currentDocumentId = "d1").size,
        )
        assertEquals(
            2,
            WordLookupPolicy.citations(passages, term = "nerve", headword = "nerve", currentDocumentId = "d1", limit = 2).size,
        )
    }

    @Test
    fun emptyInputIsHandled() {
        assertTrue(WordLookupPolicy.citations(emptyList(), "a", "a", "d1").isEmpty())
    }

    private companion object {
        fun passage(
            id: String,
            documentId: String,
            text: String,
        ) = SourcePassage(
            id = id,
            documentId = documentId,
            documentTitle = "Book $documentId",
            editionId = "$documentId:initial",
            section = null,
            pageNumber = 1,
            ordinal = id.toInt(),
            text = text,
            startOffset = null,
            endOffset = null,
            extractionMethod = "plain",
            processingVersion = "v1",
        )
    }
}
