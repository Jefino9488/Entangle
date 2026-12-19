package dev.entangle.app.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class EpubHtmlTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun spineFollowsItemrefOrderAndManifestHrefs() {
        val opf =
            """
            <opf:manifest>
              <opf:item href="Text/ch2.xhtml" id="c2" media-type="application/xhtml+xml"/>
              <opf:item id="c1" href="Text/ch1.xhtml" media-type="application/xhtml+xml"/>
              <opf:item id="img1" href="Images/pic.jpg" media-type="image/jpeg"/>
            </opf:manifest>
            <opf:spine><opf:itemref idref="c1"/><opf:itemref idref="c2"/></opf:spine>
            """.trimIndent()
        val (manifest, spine) = EpubHtml.opfSpine(opf)
        assertEquals("Text/ch1.xhtml", manifest["c1"])
        assertEquals(listOf("c1", "c2"), spine)
    }

    @Test
    fun rootFileAndZipPathResolution() {
        assertEquals(
            "OEBPS/content.opf",
            EpubHtml.rootFilePath("""<ocf:rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>"""),
        )
        assertEquals("OEBPS/Text/ch1.xhtml", EpubHtml.resolveZipPath("OEBPS/", "Text/ch1.xhtml"))
        assertEquals("OEBPS/Images/pic.jpg", EpubHtml.resolveZipPath("OEBPS/Text/", "../Images/pic.jpg"))
        assertEquals("OEBPS/Text/my ch.xhtml", EpubHtml.resolveZipPath("OEBPS/Text/", "my%20ch.xhtml"))
        assertNull(EpubHtml.resolveZipPath("OEBPS/", "../../etc/passwd"))
    }

    @Test
    fun expandsSelfClosingNonVoidXhtmlTags() {
        val raw = """<div class="break"/><p>Hello <span id="m1"/>world</p><img src="a.jpg"/><br/>"""
        val out = EpubHtml.expandSelfClosingHtmlTags(raw)
        assertTrue(out.contains("""<div class="break"></div>"""))
        assertTrue(out.contains("""<span id="m1"></span>"""))
        assertTrue(out.contains("""<img src="a.jpg"/>"""))
        assertTrue(out.contains("""<br/>"""))
    }

    @Test
    fun generatesRenditionWithVirtualImageAssetsAndToc() =
        runBlocking {
            val epub = tempFolder.newFile("sample.epub")
            val cacheDir = tempFolder.newFolder("cache")
            ZipOutputStream(FileOutputStream(epub)).use { zip ->
                fun put(
                    name: String,
                    bytes: ByteArray,
                ) {
                    zip.putNextEntry(ZipEntry(name))
                    zip.write(bytes)
                    zip.closeEntry()
                }
                put(
                    "META-INF/container.xml",
                    """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>"""
                        .toByteArray(),
                )
                put(
                    "OEBPS/content.opf",
                    """
                    <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                      <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>Test Book</dc:title></metadata>
                      <manifest>
                        <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                        <item id="c1" href="Text/ch1.xhtml" media-type="application/xhtml+xml"/>
                        <item id="img" href="Images/cover.png" media-type="image/png" properties="cover-image"/>
                      </manifest>
                      <spine><itemref idref="c1"/></spine>
                    </package>
                    """.trimIndent().toByteArray(),
                )
                put(
                    "OEBPS/nav.xhtml",
                    """<html xmlns="http://www.w3.org/1999/xhtml"><nav epub:type="toc"><ol><li><a href="Text/ch1.xhtml">Prologue</a></li></ol></nav></html>"""
                        .toByteArray(),
                )
                put(
                    "OEBPS/Text/ch1.xhtml",
                    """<html xmlns="http://www.w3.org/1999/xhtml"><head><script src="bad.js"/></head><body><div class="sp"/><p>Opening paragraph.</p><img src="../Images/cover.png"/></body></html>"""
                        .toByteArray(),
                )
                put("OEBPS/Images/cover.png", byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))
            }
            val rendition = EpubHtml.generateRenditionIfNeeded(epub, cacheDir, "test-key")
            assertNotNull(rendition)
            val html = File(rendition!!.htmlPath).readText()
            assertTrue(html.contains("Opening paragraph."))
            assertTrue(html.contains("""<div class="sp"></div>"""))
            assertTrue(html.contains("epub-asset?path=OEBPS%2FImages%2Fcover.png"))
            assertFalse(html.contains("data:image/png;base64"))
            assertFalse(html.contains("bad.js"))
            assertEquals(listOf(EpubChapter("ch-0", "Prologue")), rendition.chapters)
        }
}
