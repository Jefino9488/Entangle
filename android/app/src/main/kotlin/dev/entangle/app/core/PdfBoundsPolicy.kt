package dev.entangle.app.core

import dev.entangle.app.data.DocumentPreview
import dev.entangle.app.data.PdfPassageBounds
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.SourcePassage

/** Inputs for deciding whether PDF text-coordinate bounds are worth computing. */
internal data class PdfBoundsRequest(
    val document: LibraryDocument,
    val selected: LibraryDocument?,
    val passages: List<SourcePassage>,
    val preview: DocumentPreview?,
    val cachedKey: Pair<String, Int>?,
    val existingBounds: List<PdfPassageBounds>,
    val sdkInt: Int,
) {
    val pagePassages: List<SourcePassage>
        get() = passages.filter { it.documentId == document.id && it.pageNumber == document.pageIndex + 1 }

    val targetKey: Pair<String, Int> get() = document.id to document.pageIndex
}

/** Decides when the PDF text-coordinate bounds are worth computing. */
internal object PdfBoundsPolicy {
    /** Text-coordinate APIs exist from Android 15 (API 35). */
    const val MIN_SDK: Int = 35

    fun shouldCompute(request: PdfBoundsRequest): Boolean {
        val document = request.document
        if (request.sdkInt < MIN_SDK || document.mediaType != "application/pdf") return false
        if (request.selected?.id != document.id || request.selected.pageIndex != document.pageIndex) return false
        if (request.pagePassages.isEmpty()) return false
        if (request.cachedKey == request.targetKey && request.existingBounds.isNotEmpty()) return false
        return document.cachedLocally ||
            request.preview?.let { it.pageIndex == document.pageIndex && it.bitmap != null } == true
    }
}
