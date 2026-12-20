package dev.entangle.app.features.reader

import dev.entangle.app.domain.SourcePassage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderPageStartSelectionTest {
    private fun makePassages() =
        listOf(
            SourcePassage(
                id = "p-toc",
                documentId = "doc-1",
                documentTitle = "Project Hail Mary",
                editionId = "ed-1",
                section = "Contents",
                pageNumber = null,
                ordinal = 0,
                text = "Copyright Notice. Table of Contents.",
                startOffset = null,
                endOffset = null,
                extractionMethod = "epub",
                processingVersion = "1",
            ),
            SourcePassage(
                id = "p-ch1",
                documentId = "doc-1",
                documentTitle = "Project Hail Mary",
                editionId = "ed-1",
                section = "Chapter 1",
                pageNumber = null,
                ordinal = 1,
                text = "\"What's two plus two?\" Something about the question irritates me. I'm tired. \"Incorrect,\" says the computer.",
                startOffset = null,
                endOffset = null,
                extractionMethod = "epub",
                processingVersion = "1",
            ),
            SourcePassage(
                id = "p-ch12",
                documentId = "doc-1",
                documentTitle = "Project Hail Mary",
                editionId = "ed-1",
                section = "Chapter 12",
                pageNumber = null,
                ordinal = 2,
                text = "Yes. No understand why Tau not sick but Eridani is sick. He says the Eridian word for cell.",
                startOffset = null,
                endOffset = null,
                extractionMethod = "epub",
                processingVersion = "1",
            ),
        )

    @Test
    fun curlyQuoteChapter1VisibleTextResolvesToChapter1NotStalePassage() {
        val passages = makePassages()
        val visibleHtmlText =
            "“What’s two plus two?”\n\nSomething about the question irritates me. I’m tired.\n\n“Incorrect,” says the computer."
        val candidates =
            extractPageStartCandidates(
                passages = passages,
                visibleText = visibleHtmlText,
                activePageIndex = 6,
                currentPassage = passages[2],
                epubFormatted = true,
                chapterTitle = "Chapter 1",
                pageFraction = 0.05f,
            )
        assertEquals(3, candidates.size)
        assertTrue(candidates.all { it.passage.id == "p-ch1" })
        assertEquals(0, candidates[0].charOffset)
        assertTrue(candidates[1].charOffset > 0)

        val samples =
            extractPagePreviewSamples(
                passages = passages,
                visibleText = visibleHtmlText,
                activePageIndex = 6,
                currentPassage = passages[2],
                epubFormatted = true,
                chapterTitle = "Chapter 1",
                pageFraction = 0.05f,
            )
        assertTrue(samples.any { it.contains("Something about the question") })
        assertTrue(samples.none { it.contains("Eridian") })
    }

    @Test
    fun illustrationOnlyEpubPageUsesCurrentChapterFallbackInsteadOfStalePassage() {
        val passages = makePassages()
        val candidates =
            extractPageStartCandidates(
                passages = passages,
                visibleText = "",
                activePageIndex = 5,
                currentPassage = passages[2],
                epubFormatted = true,
                chapterTitle = "Chapter 1",
                pageFraction = 0.04f,
            )
        assertTrue(candidates.isNotEmpty())
        assertEquals("p-ch1", candidates.first().passage.id)
    }

    @Test
    fun dropCapSplitInStoredPassageMatchesCleanVisibleParagraphWithoutShowingSplit() {
        val legacySplitPassage =
            makePassages()[1].copy(
                text = "“W hat’s two plus two?” Something about the question irritates me.",
            )
        val passages = listOf(makePassages()[0], legacySplitPassage, makePassages()[2])
        val candidates =
            extractPageStartCandidates(
                passages = passages,
                visibleText = "“What’s two plus two?”\n\nSomething about the question irritates me.",
                activePageIndex = 1,
                currentPassage = passages[2],
                epubFormatted = true,
                chapterTitle = "Chapter 1",
                pageFraction = 0.02f,
            )
        assertEquals(2, candidates.size)
        assertEquals("p-ch1", candidates[0].passage.id)
        assertEquals(0, candidates[0].charOffset)
        assertEquals("“What’s two plus two?”", candidates[0].preview)
    }
}
