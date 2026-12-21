package dev.entangle.app.core

/** Resolves how many pages the reader can navigate for the open document. */
internal object ReaderPageCountPolicy {
    fun count(
        mediaType: String,
        previewPageCount: Int?,
        pdfFallbackPageCount: Int,
        pdfFallbackDocumentId: String?,
        documentId: String,
        passageCount: Int,
        mangaEntryCount: () -> Int,
    ): Int =
        when (mediaType) {
            "application/pdf" ->
                maxOf(
                    previewPageCount ?: 1,
                    if (pdfFallbackDocumentId == documentId) pdfFallbackPageCount else 1,
                )
            "application/vnd.comicbook+zip", "application/x-cbz" -> mangaEntryCount().coerceAtLeast(1)
            else -> passageCount.coerceAtLeast(1)
        }
}
