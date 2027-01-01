package dev.entangle.app.features.discover

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QuickNovelProvidersTest {
    @Test
    fun parsesGutenbergOpdsEntries() {
        val xml =
            """
            <feed>
              <entry>
                <title>Pride and Prejudice</title>
                <author><name>Austen, Jane</name></author>
                <link rel="subsection" href="/ebooks/1342.opds" />
              </entry>
            </feed>
            """.trimIndent()
        val books = parseGutenbergOpdsSearch(xml)
        assertEquals(1, books.size)
        assertEquals("Pride and Prejudice", books.first().title)
        assertEquals("Jane Austen", books.first().author)
        assertEquals("https://www.gutenberg.org/ebooks/1342.epub3.images", books.first().directFile?.url)
    }

    @Test
    fun compactNumberAndBuiltInCatalogueFlagsWork() {
        assertEquals("3.3K", formatCompactNumber(3275))
        assertEquals("1.2M", formatCompactNumber(1_200_000))
        assertFalse(ArchiveCatalogue.InternetArchive.usesWebBrowser)
        assertFalse(ArchiveCatalogue.OpenLibrary.usesWebBrowser)
        assertFalse(ArchiveCatalogue.Gutenberg.usesWebBrowser)
        assertFalse(ArchiveCatalogue.Arxiv.usesWebBrowser)
        assertTrue(ArchiveCatalogue.ZLibrary.usesWebBrowser)
    }
}
