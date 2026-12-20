package dev.entangle.app.core

import dev.entangle.app.data.lookupWordPattern
import dev.entangle.app.domain.SourcePassage

/** Selection rules for dictionary citation passages. */
internal object WordLookupPolicy {
    const val MAX_CITATIONS: Int = 4

    /**
     * Keeps passages that actually contain the looked-up term or its headword, one per document,
     * capped at [limit]. Other books come first so a lookup while reading a book still surfaces
     * cross-book context; the current book is last (the ordering the reader had before).
     */
    fun citations(
        passages: List<SourcePassage>,
        term: String,
        headword: String,
        currentDocumentId: String,
        limit: Int = MAX_CITATIONS,
    ): List<SourcePassage> {
        val spellings = setOf(term.lowercase(), headword.lowercase())
        return passages
            .filter { passage -> lookupWordPattern.findAll(passage.text).any { it.value.lowercase() in spellings } }
            .sortedBy { it.documentId == currentDocumentId }
            .distinctBy { it.documentId }
            .take(limit)
    }
}
