package dev.entangle.app.features.discover

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Ignore
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BuiltInCatalogueLocalDownloadTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun validatesEpubPdfAndCbzMagicHeadersAndRejectsHtml() {
        val epubHeader = byteArrayOf('P'.code.toByte(), 'K'.code.toByte(), 0x03, 0x04)
        val pdfHeader = "%PDF-1.7".toByteArray()
        val htmlHeader = "<!DOCTYPE html><html><body>Login</body></html>".toByteArray()

        assertTrue(hasExpectedFileMagic(epubHeader, epubHeader.size, "epub"))
        assertTrue(hasExpectedFileMagic(epubHeader, epubHeader.size, "cbz"))
        assertTrue(hasExpectedFileMagic(pdfHeader, pdfHeader.size, "pdf"))
        assertFalse(hasExpectedFileMagic(htmlHeader, htmlHeader.size, "epub"))
        assertFalse(hasExpectedFileMagic(htmlHeader, htmlHeader.size, "pdf"))
    }

    @Test
    fun detectsEncryptedPdfTrailerDictionary() {
        val encrypted = tempFolder.newFile("locked.pdf")
        encrypted.writeText("%PDF-1.5\n1 0 obj\n<<>>\nendobj\ntrailer\n<</Encrypt 12 0 R/Size 13>>\n%%EOF\n")
        val plain = tempFolder.newFile("open.pdf")
        plain.writeText("%PDF-1.5\n1 0 obj\n<<>>\nendobj\ntrailer\n<</Root 1 0 R/Size 2>>\n%%EOF\n")

        assertTrue(hasPdfEncryptDictionary(encrypted))
        assertFalse(hasPdfEncryptDictionary(plain))
    }

    @Ignore("Live network test — verifies local EPUB/PDF acquisition from kept built-in catalogues.")
    @Test
    fun keptBuiltInCataloguesDownloadValidLocalEpubAndPdf(): Unit =
        runBlocking {
            val outDir = tempFolder.newFolder("live_downloads")

            // 1. Internet Archive (default)
            val iaPage = fetchCataloguePage(CatalogueRequest(ArchiveCatalogue.InternetArchive, query = "pride"))
            assertTrue("Internet Archive returned books", iaPage.books.isNotEmpty())
            val iaFile = archiveFiles(iaPage.books.first()).firstOrNull()
            requireNotNull(iaFile)
            val iaLocal = downloadDirectFileToTemp(outDir, iaFile.url, iaFile.filename)
            assertTrue(iaLocal.isFile && iaLocal.length() > 1024)

            // 2. Project Gutenberg
            val gbPage = fetchCataloguePage(CatalogueRequest(ArchiveCatalogue.Gutenberg, query = "austen"))
            assertTrue("Gutenberg returned books", gbPage.books.isNotEmpty())
            val gbFile = gbPage.books.first().directFile!!
            val gbLocal = downloadDirectFileToTemp(outDir, gbFile.url, gbFile.filename)
            assertTrue(gbLocal.isFile && gbLocal.length() > 1024)

            // 3. arXiv Papers
            val axPage = fetchCataloguePage(CatalogueRequest(ArchiveCatalogue.Arxiv, query = "attention"))
            assertTrue("arXiv returned papers", axPage.books.isNotEmpty())
            val axFile = axPage.books.first().directFile!!
            val axLocal = downloadDirectFileToTemp(outDir, axFile.url, axFile.filename)
            assertTrue(axLocal.isFile && axLocal.length() > 1024)
        }
}
