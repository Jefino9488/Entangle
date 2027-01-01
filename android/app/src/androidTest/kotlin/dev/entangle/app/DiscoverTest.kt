package dev.entangle.app

import android.app.Activity
import android.app.DownloadManager
import android.app.Instrumentation
import android.content.Intent
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelProvider
import androidx.test.platform.app.InstrumentationRegistry
import dev.entangle.app.core.EntangleViewModel
import dev.entangle.app.features.discover.ArchiveCatalogue
import dev.entangle.app.features.discover.ArchiveDownload
import dev.entangle.app.features.discover.CatalogueLanguage
import dev.entangle.app.features.discover.CatalogueRequest
import dev.entangle.app.features.discover.archiveFiles
import dev.entangle.app.features.discover.beginsWithWebPage
import dev.entangle.app.features.discover.cataloguePage
import dev.entangle.app.features.discover.directFileUri
import dev.entangle.app.features.discover.parseProviderBookDetails
import dev.entangle.app.features.discover.usableFilename
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class DiscoverTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun discoverOpensEachCatalogueAndReturnsToDownloads() {
        val model = compose.runOnIdle { ViewModelProvider(compose.activity)[EntangleViewModel::class.java] }
        compose.waitUntil(15_000) { !model.state.value.loading }
        if (compose.onAllNodesWithTag("onboardingNext").fetchSemanticsNodes().isNotEmpty()) {
            repeat(3) { compose.onNodeWithTag("onboardingNext").performClick() }
            compose.onNodeWithTag("onboardingFinish").performClick()
        }
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("nav-Discover").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("nav-Discover").performClick()

        val opened = mutableListOf<String>()
        val monitor =
            object : Instrumentation.ActivityMonitor() {
                override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                    if (intent.action != Intent.ACTION_VIEW) return null
                    opened.add(intent.dataString.orEmpty())
                    return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
                }
            }
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.addMonitor(monitor)
        try {
            compose.onNodeWithTag("catalogueProvider").performClick()
            compose.onNodeWithText("Anna’s Archive").performClick()
            compose.onNodeWithContentDescription("Open catalogue website").performClick()
            compose.onNodeWithTag("discoverQuery").performTextInput("Cœur / A&B")
            compose.onNodeWithContentDescription("Open catalogue website").performClick()
            compose.onNodeWithTag("catalogueProvider").performClick()
            compose.onNodeWithText("Z-Library").performClick()
            compose.onNodeWithContentDescription("Open catalogue website").performClick()
            assertEquals(
                listOf(
                    "https://annas-archive.gl/search",
                    "https://annas-archive.gl/search?q=C%C5%93ur%20%2F%20A%26B",
                    "https://z-library.sk/s/C%C5%93ur%20%2F%20A%26B",
                ),
                opened,
            )
        } finally {
            instrumentation.removeMonitor(monitor)
        }
        compose.onNodeWithContentDescription("Downloads").performClick()
        compose.onNodeWithText("Download from link").performScrollTo().performClick()
        compose.onNodeWithTag("directFileLink").performTextInput("https://files.example/download/93a12")
        compose.onNodeWithText("Download").assertIsNotEnabled()
        compose.onNodeWithTag("downloadFilename").performTextInput("My book.epub")
        compose.onNodeWithText("Download").assertIsEnabled()
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Catalogue").performClick()
        compose.onNodeWithTag("discoverQuery").assertExists()
    }

    @Test fun catalogueFiltersAndRowsStayWithTheirProvider() {
        val z = CatalogueRequest(ArchiveCatalogue.ZLibrary, "Gray", CatalogueLanguage.English, "Medicine", 2)
        assertEquals("/category/24/s/Gray", z.siteUri().path)
        assertEquals("english", z.siteUri().getQueryParameter("languages[]"))
        assertEquals("2", z.siteUri().getQueryParameter("page"))
        val ia = z.copy(provider = ArchiveCatalogue.InternetArchive)
        assertTrue(ia.archiveQuery().contains("subject:\"Medicine\""))
        assertTrue(ia.archiveQuery().contains("language:eng"))
        val good =
            JSONObject()
                .put("title", "Anatomy")
                .put("url", "https://z-library.sk/book/123/title")
                .put("downloadPage", "https://z-library.sk/dl/123/abc")
        val other = JSONObject(good.toString()).put("url", "https://other.example/book/123/title")
        val mirrorBook =
            JSONObject(
                good.toString(),
            ).put("url", "https://1lib.sk/book/456/title").put("downloadPage", "https://1lib.sk/dl/456/abc")
        val json =
            JSONObject()
                .put(
                    "books",
                    JSONArray()
                        .put(good)
                        .put(other)
                        .put(good)
                        .put(mirrorBook),
                ).put("hasNext", true)
        val page = cataloguePage(ArchiveCatalogue.ZLibrary, json)
        assertEquals(2, page.books.size)
        assertEquals("Anatomy", page.books.first().title)
        assertEquals("https://z-library.sk/dl/123/abc", page.books.first().downloadPage)
        assertTrue(page.hasNext)
        val files =
            JSONArray()
                .put(JSONObject().put("name", "free/file.pdf"))
                .put(JSONObject().put("name", "../wrong.epub"))
                .put(JSONObject().put("name", "private.txt").put("private", true))
        assertEquals("https://archive.org/download/sample/free/file.pdf", archiveFiles("sample", files).single().url)
    }

    @Test fun directLinksAndDownloadedWebPagesAreRecognized() {
        val link = "https://files.example/book.pdf?sig=a%2Fb%3D"
        assertEquals(link, directFileUri(link)?.toString())
        val mirror = "https://files.example/?id=123"
        assertEquals(mirror, directFileUri(mirror)?.toString())
        listOf(
            "https://z-library.sk/book/1/title",
            "https://1lib.sk/book/1/title",
            "file:///tmp/a.txt",
            "http://files.example/a.txt",
            "https://user:secret@files.example/a.txt",
        ).forEach { assertNull(it, directFileUri(it)) }
        assertTrue(usableFilename("Cœur & brain.PDF"))
        listOf("token", "../book.pdf", ".pdf", "book.", "book.pdf ", "a/b.txt").forEach { assertFalse(it, usableFilename(it)) }
        val download = ArchiveDownload(1, "book.pdf", DownloadManager.STATUS_SUCCESSFUL, 300, 300, "text/html")
        assertTrue(download.webPageInsteadOfFile)
        assertFalse(download.copy(title = "book.html").webPageInsteadOfFile)
        assertTrue(beginsWithWebPage("\uFEFF  <!DOCTYPE html><html>".byteInputStream()))
        assertFalse(beginsWithWebPage("%PDF-1.6".byteInputStream()))
    }

    @Test fun parsesZLibraryBookDetailsPropertiesFormatsAndStreamUrl() {
        val json =
            """
            {
              "title": "The End of Everything",
              "subtitle": "A Novel",
              "author": "M. John Harrison",
              "cover": "https://z-library.sk/covers/end.jpg",
              "description": "An extraordinary exploration of time and space.",
              "rating": "★ 4.9 · Quality 5.0",
              "properties": [
                {"label": "Year", "value": "2023"},
                {"label": "Publisher", "value": "Gollancz"},
                {"label": "Language", "value": "English"},
                {"label": "Pages", "value": "312"}
              ],
              "formats": [
                {"url": "https://z-library.sk/dl/123/pdf", "label": "PDF (2.4 MB)", "format": "PDF", "size": "2.4 MB", "requiresLogin": false},
                {"url": "https://z-library.sk/dl/123/epub", "label": "EPUB (1.1 MB)", "format": "EPUB", "size": "1.1 MB", "requiresLogin": false},
                {"url": "https://z-library.sk/converted/123/html", "label": "HTML", "format": "HTML", "size": "", "requiresLogin": false}
              ],
              "streamUrl": "https://z-library.sk/read/123/token",
              "streamLabel": "Read online",
              "needsLogin": false,
              "needsChallenge": false,
              "quotaMessage": ""
            }
            """.trimIndent()
        val parsed = parseProviderBookDetails(json)
        assertNotNull(parsed)
        assertEquals("The End of Everything", parsed!!.title)
        assertEquals("M. John Harrison", parsed.author)
        assertEquals("https://z-library.sk/covers/end.jpg", parsed.cover)
        assertEquals(4, parsed.properties.size)
        assertEquals(2, parsed.formats.size)
        assertEquals("EPUB", parsed.formats.first().format)
        assertEquals("PDF", parsed.formats.last().format)
        assertEquals("https://z-library.sk/read/123/token", parsed.streamUrl)
        assertFalse(parsed.needsLogin)

        val literaBlocked =
            parseProviderBookDetails(
                """
                {
                  "title": "Some Book",
                  "formats": [],
                  "streamUrl": "https://reader.litera.io/open",
                  "streamLabel": "Litera ReaderOpen and read any files online"
                }
                """.trimIndent(),
            )
        assertNull(literaBlocked?.streamUrl)
    }

    @Test fun excludesLcpEncryptedArchiveFiles() {
        val lcpFiles =
            archiveFiles(
                "carmilla0000lefa",
                JSONArray()
                    .put(JSONObject().put("name", "carmilla0000lefa.epub").put("private", true))
                    .put(JSONObject().put("name", "carmilla0000lefa_lcp.epub").put("size", 960200))
                    .put(JSONObject().put("name", "carmilla0000lefa.pdf").put("size", 12700000)),
            )
        assertEquals(listOf("carmilla0000lefa.pdf"), lcpFiles.map { it.filename })
    }
}
