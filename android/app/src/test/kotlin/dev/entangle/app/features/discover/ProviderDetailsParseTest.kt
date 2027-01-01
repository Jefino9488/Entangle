package dev.entangle.app.features.discover

import dev.entangle.app.features.reader.ReaderWebSession
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProviderDetailsParseTest {
    @Test
    fun internetArchiveIsFirstAndDefaultCatalogueProvider() {
        assertEquals(ArchiveCatalogue.InternetArchive, ArchiveCatalogue.entries.first())
        assertEquals(
            listOf(
                ArchiveCatalogue.InternetArchive,
                ArchiveCatalogue.OpenLibrary,
                ArchiveCatalogue.Gutenberg,
                ArchiveCatalogue.Arxiv,
                ArchiveCatalogue.ZLibrary,
            ),
            ArchiveCatalogue.entries,
        )
    }

    @Test
    fun downloadFormatRankPrioritizesReadableFormats() {
        val epubRank = downloadFormatRank("EPUB (1.1 MB)", "https://z-library.sk/dl/123/epub")
        val pdfRank = downloadFormatRank("PDF (2.4 MB)", "https://z-library.sk/dl/123/pdf")
        val mobiRank = downloadFormatRank("MOBI", "https://z-library.sk/dl/123/mobi")
        assertTrue(epubRank < pdfRank)
        assertTrue(pdfRank < mobiRank)
    }

    @Test
    fun injectsStyleAndScriptCleanlyIntoHtml() {
        val raw = "<html><head><title>Book</title></head><body><p>Hello</p></body></html>"
        val out = ReaderWebSession.injectStyleAndScript(raw, "<style>body{}</style>", "<script>init()</script>")
        assertTrue(out.contains("<style>body{}</style></head>"))
        assertTrue(out.contains("<script>init()</script></body>"))
    }

    @Test
    fun stripsWebViewTokenFromUserAgent() {
        val raw =
            "Mozilla/5.0 (Linux; Android 15; 22041216I Build/AP3A; wv) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
        val cleaned = stripWebViewAgentToken(raw)
        assertTrue(!cleaned.contains("; wv"))
        assertTrue(cleaned.contains("Build/AP3A)"))
    }

    @Test
    fun archiveCatalogueZLibrarySupportsOfficialMirrorsAndRejectsExternal() {
        assertEquals("z-library.sk", ArchiveCatalogue.ZLibrary.host)
        assertTrue(zLibraryMirrors.contains("1lib.sk"))
        assertFalse(zLibraryMirrors.isEmpty())
        assertEquals("1lib.sk", nextZLibraryMirror("z-library.sk", emptySet()))
        assertEquals(null, nextZLibraryMirror("1lib.sk", setOf("z-library.sk")))
    }

    @Test
    fun rejectsLiteraPromoStreamsAndHtmlConvertedFormats() {
        assertTrue(isBlockedScrapedStream("https://reader.litera.io/open", "Litera Reader"))
        assertTrue(isBlockedScrapedStream("https://1lib.sk/login", "Read online"))
        assertFalse(isBlockedScrapedStream("https://1lib.sk/read/123", "Read online"))
        assertTrue(isUnsupportedScrapedFormat("HTML", "HTML", "https://1lib.sk/converted/123"))
        assertTrue(isUnsupportedScrapedFormat("", "Convert to HTML", "https://1lib.sk/converted/123"))
        assertFalse(isUnsupportedScrapedFormat("EPUB", "EPUB (398 KB)", "https://1lib.sk/dl/123"))
    }
}
