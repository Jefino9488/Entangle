package dev.entangle.app.core

import dev.entangle.app.data.DocumentPreview
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.SourcePassage
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfBoundsPolicyTest {
    private val document = LibraryDocument(id = "d1", title = "Book", localPath = "/tmp/d1", mediaType = "application/pdf", pageIndex = 2)
    private val passage =
        SourcePassage(
            id = "p1",
            documentId = "d1",
            documentTitle = "Book",
            editionId = "d1:initial",
            section = null,
            pageNumber = 3,
            ordinal = 0,
            text = "text",
            startOffset = null,
            endOffset = null,
            extractionMethod = "plain",
            processingVersion = "v1",
        )

    @Test
    fun requiresAndroidFifteenAndAPdf() {
        assertFalse(decide(sdkInt = 34))
        assertFalse(decide(document = document.copy(mediaType = "application/epub+zip")))
        assertTrue(decide())
    }

    @Test
    fun requiresTheSelectedPage() {
        assertFalse(decide(selected = document.copy(pageIndex = 3)))
        assertFalse(decide(selected = null))
    }

    @Test
    fun requiresPassagesOnThePage() {
        assertFalse(decide(passages = emptyList()))
    }

    @Test
    fun cachedBoundsSkipRecomputation() {
        assertFalse(decide(cachedKey = "d1" to 2, existingBounds = listOf(bounds())))
        assertTrue(decide(cachedKey = "d1" to 2, existingBounds = emptyList()))
    }

    @Test
    fun previewMustBeReadyUnlessStoredLocally() {
        assertFalse(decide(document = document.copy(cachedLocally = false), preview = null))
        assertFalse(
            decide(
                document = document.copy(cachedLocally = false),
                preview = DocumentPreview(pageIndex = 1),
            ),
        )
        // A ready preview needs a bitmap, which cannot be constructed in a JVM test;
        // cachedLocally covers the positive path instead.
        assertFalse(
            decide(
                document = document.copy(cachedLocally = false),
                preview = DocumentPreview(pageIndex = 2, text = "ready"),
            ),
        )
        assertTrue(decide(document = document.copy(cachedLocally = true), preview = null))
    }

    private fun decide(
        document: LibraryDocument = this.document,
        selected: LibraryDocument? = document,
        passages: List<SourcePassage> = listOf(passage),
        preview: DocumentPreview? = null,
        cachedKey: Pair<String, Int>? = null,
        existingBounds: List<dev.entangle.app.data.PdfPassageBounds> = emptyList(),
        sdkInt: Int = 35,
    ) = PdfBoundsPolicy.shouldCompute(PdfBoundsRequest(document, selected, passages, preview, cachedKey, existingBounds, sdkInt))

    private fun bounds() =
        dev.entangle.app.data
            .PdfPassageBounds(passageId = "p1", bounds = emptyList())
}
