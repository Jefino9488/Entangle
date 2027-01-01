package dev.entangle.app.domain

/**
 * One registry for importable document formats.
 *
 * The file picker, extension sniffing, catalogue format ordering and title cleanup all used to
 * keep their own lists, so adding a format meant finding every copy.
 */
object DocumentFormats {
    val typesByExtension: Map<String, String> =
        mapOf(
            "pdf" to "application/pdf",
            "epub" to "application/epub+zip",
            "cbz" to "application/vnd.comicbook+zip",
            "zip" to "application/vnd.comicbook+zip",
            "fb2" to "application/x-fictionbook+xml",
            "txt" to "text/plain",
            "md" to "text/markdown",
            "markdown" to "text/markdown",
            "html" to "text/html",
            "htm" to "text/html",
            "xhtml" to "application/xhtml+xml",
            "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        )

    val supportedTypes: Set<String> = typesByExtension.values.toSet()
    val supportedExtensions: Set<String> = typesByExtension.keys

    /** Preferred order when a catalogue entry offers several formats. */
    val catalogueOrder: List<String> = listOf("epub", "pdf", "txt", "html", "htm", "fb2", "cbz")

    fun mediaTypeFor(name: String): String? = typesByExtension[name.substringAfterLast('.', "").lowercase()]

    fun friendlyLabel(mediaType: String): String =
        when (mediaType.lowercase()) {
            "application/pdf" -> "PDF"
            "application/epub+zip", "application/x-epub" -> "Book"
            "application/vnd.comicbook+zip", "application/x-cbz" -> "Comic"
            "application/x-fictionbook+xml" -> "Book"
            "text/plain" -> "Text"
            "text/markdown" -> "Note"
            "text/html", "application/xhtml+xml" -> "Article"
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "Document"
            else -> "Book"
        }

    fun isComic(mediaType: String): Boolean = mediaType.lowercase() in setOf("application/vnd.comicbook+zip", "application/x-cbz")

    fun extensionPattern(): Regex {
        val alternatives = supportedExtensions.sortedByDescending(String::length).joinToString("|")
        return Regex("\\.(?:$alternatives)$", RegexOption.IGNORE_CASE)
    }
}
