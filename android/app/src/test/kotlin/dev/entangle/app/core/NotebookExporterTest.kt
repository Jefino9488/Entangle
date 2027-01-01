package dev.entangle.app.core

import dev.entangle.app.domain.LibraryAnnotation
import dev.entangle.app.domain.ReaderAnnotation
import dev.entangle.app.domain.ResearchTrail
import dev.entangle.app.domain.ResearchTrailStep
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NotebookExporterTest {
    @Test
    fun exportsFormattedMarkdownAndSupportsBookFiltering() {
        val annotations =
            listOf(
                LibraryAnnotation(
                    annotation =
                        ReaderAnnotation(
                            id = "a1",
                            documentId = "d1",
                            passageId = null,
                            pageIndex = 4,
                            kind = "highlight",
                            quote = "Simplicity is prerequisite for reliability.",
                            note = "Core engineering principle",
                            color = "#FFF2AB",
                            createdAt = "2026-12-27T10:00:00Z",
                        ),
                    documentTitle = "Selected_Writings.epub",
                    author = "Edsger Dijkstra",
                ),
                LibraryAnnotation(
                    annotation =
                        ReaderAnnotation(
                            id = "a2",
                            documentId = "d2",
                            passageId = null,
                            pageIndex = 11,
                            kind = "bookmark",
                            quote = "",
                            note = "",
                            color = "#C7EDCF",
                            createdAt = "2026-12-27T11:00:00Z",
                        ),
                    documentTitle = "Other Book",
                    mediaType = "application/epub+zip",
                ),
            )
        val trails =
            listOf(
                ResearchTrail(
                    id = "t1",
                    title = "Reliability Notes",
                    createdAt = "2026-12-27T12:00:00Z",
                    steps =
                        listOf(
                            ResearchTrailStep(
                                0,
                                "passage",
                                "p1",
                                "Dijkstra Ch. 1",
                                subtitle = "Early pages",
                                note = "A concise reliability excerpt.",
                            ),
                        ),
                ),
            )

        val full = NotebookExporter.toMarkdown(annotations, trails)
        assertTrue(full.contains("## Selected Writings — Edsger Dijkstra"))
        assertTrue(full.contains("> Simplicity is prerequisite for reliability."))
        assertTrue(full.contains("**Highlight** (Page 5) — Core engineering principle"))
        assertTrue(full.contains("## Other Book"))
        assertTrue(full.contains("**Bookmark** (Position 12)"))
        assertTrue(full.contains("## Saved Idea Trails"))
        assertTrue(full.contains("1. Dijkstra Ch. 1 — Early pages"))
        assertTrue(full.contains("> A concise reliability excerpt."))

        val filtered = NotebookExporter.toMarkdown(annotations, trails, bookFilterId = "d1")
        assertTrue(filtered.contains("Selected Writings"))
        assertFalse(filtered.contains("Other Book"))
        assertFalse(filtered.contains("Saved Idea Trails"))
    }

    @Test
    fun escapesMarkdownControlCharactersInBookContent() {
        val markdown =
            NotebookExporter.toMarkdown(
                listOf(
                    LibraryAnnotation(
                        annotation =
                            ReaderAnnotation(
                                id = "a1",
                                documentId = "d1",
                                passageId = null,
                                pageIndex = 0,
                                kind = "highlight",
                                quote = "Use **literal** [brackets] and <markup>.",
                                note = "Keep `code` and *stars*.",
                                color = "#FFF2AB",
                                createdAt = "2026-12-27T10:00:00Z",
                            ),
                        documentTitle = "A #1",
                    ),
                ),
            )

        assertTrue(markdown.contains("## A \\#1"))
        assertTrue(markdown.contains("Use \\*\\*literal\\*\\* \\[brackets\\] and \\<markup\\>."))
        assertTrue(markdown.contains("Keep \\`code\\` and \\*stars\\*."))
    }
}
