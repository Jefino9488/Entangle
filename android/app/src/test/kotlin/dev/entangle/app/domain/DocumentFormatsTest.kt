package dev.entangle.app.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentFormatsTest {
    @Test
    fun mediaTypeLookupIsCaseInsensitive() {
        assertEquals("application/pdf", DocumentFormats.mediaTypeFor("Book.PDF"))
        assertEquals("application/epub+zip", DocumentFormats.mediaTypeFor("novel.epub"))
        assertNull(DocumentFormats.mediaTypeFor("notes.exe"))
        assertNull(DocumentFormats.mediaTypeFor("no-extension"))
    }

    @Test
    fun extensionPatternMatchesRegisteredFormatsOnly() {
        val pattern = DocumentFormats.extensionPattern()

        assertTrue(pattern.containsMatchIn("book.fb2"))
        assertTrue(pattern.containsMatchIn("book.MARKDOWN"))
        assertFalse(pattern.containsMatchIn("book.exe"))
        assertFalse(pattern.containsMatchIn("book"))
    }

    @Test
    fun catalogueOrderOnlyListsSupportedExtensions() {
        assertTrue(DocumentFormats.supportedExtensions.containsAll(DocumentFormats.catalogueOrder))
    }
}
