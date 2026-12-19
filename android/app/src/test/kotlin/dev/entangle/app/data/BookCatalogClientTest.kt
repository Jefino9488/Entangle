package dev.entangle.app.data

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class BookCatalogClientTest {
    @Test
    fun resolveBookCatalogUsesDiscoverHintAndFallsBackFromGoogleBooksToOpenLibrary() =
        runBlocking {
            val fromDiscover =
                BookCatalogClient.resolveBookCatalog(
                    title = "Some Novel",
                    localFile = null,
                    mediaType = "application/epub+zip",
                    discoverHint = DiscoverCatalogHint(author = "Author A", category = "Fantasy"),
                    onlineLookupEnabled = true,
                    fetcher = { error("Should not hit network when Discover category exists") },
                )!!
            assertEquals("Fantasy", fromDiscover.primaryCategory)
            assertEquals("Author A", fromDiscover.author)
            assertEquals("discover", fromDiscover.source)

            val fromFallback =
                BookCatalogClient.resolveBookCatalog(
                    title = "The Pragmatic Programmer",
                    localFile = null,
                    mediaType = "application/epub+zip",
                    discoverHint = null,
                    onlineLookupEnabled = true,
                    fetcher = { url ->
                        when {
                            url.contains("googleapis.com") -> """{"items":[]}"""
                            url.contains("openlibrary.org/search.json") ->
                                """{"docs":[{"title":"The Pragmatic Programmer","author_name":["David Thomas"],"subject":["Computer programming"]}]}"""
                            else -> null
                        }
                    },
                )!!
            assertEquals("Computer programming", fromFallback.primaryCategory)
            assertEquals("David Thomas", fromFallback.author)
            assertEquals("open_library", fromFallback.source)
        }

    @Test
    fun parsesEpubContainerAndOpfMetadataIncludingIsbnAndSubjects() {
        val containerXml =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
              <rootfiles>
                <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
              </rootfiles>
            </container>
            """.trimIndent()
        val opfXml =
            """
            <?xml version="1.0" encoding="utf-8"?>
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
              <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:title>Atomic Habits</dc:title>
                <dc:creator>James Clear</dc:creator>
                <dc:subject>Self-Help, Habit formation</dc:subject>
                <dc:identifier>urn:isbn:978-0735211292</dc:identifier>
              </metadata>
            </package>
            """.trimIndent()

        val rootPath = BookMetadataExtractor.parseContainerRootfile(ByteArrayInputStream(containerXml.toByteArray()))
        assertEquals("OEBPS/content.opf", rootPath)

        val meta = BookMetadataExtractor.parseOpfMetadata(ByteArrayInputStream(opfXml.toByteArray()))!!
        assertEquals("Atomic Habits", meta.title)
        assertEquals(listOf("James Clear"), meta.authors)
        assertEquals(listOf("Self-Help", "Habit formation"), meta.subjects)
        assertEquals("9780735211292", meta.isbn)
    }

    @Test
    fun cleansBookTitlesAndNormalizesIsbn10And13() {
        assertEquals(
            "American Hagwon",
            BookMetadataExtractor.cleanSearchTitle("American Hagwon (Z-Library) [EPUB]"),
        )
        assertEquals("9780143127741", BookMetadataExtractor.normalizeIsbn("978-0-14-312774-1"))
        assertEquals("0735211299", BookMetadataExtractor.normalizeIsbn("ISBN 0735211299"))
        assertNull(BookMetadataExtractor.normalizeIsbn("not-an-isbn"))
    }

    @Test
    fun googleBooksJsonExtractsCleanBisacShelfAndAuthors() {
        val sampleJson =
            """
            {
              "items": [
                {
                  "volumeInfo": {
                    "title": "American Hagwon",
                    "authors": ["Min Jin Lee"],
                    "categories": ["Fiction / Literary", "Accessible book"],
                    "industryIdentifiers": [
                      {"type": "ISBN_13", "identifier": "9781538700001"}
                    ]
                  }
                }
              ]
            }
            """.trimIndent()

        val parsed = BookCatalogClient.parseGoogleBooksJson(sampleJson)!!
        assertEquals("Min Jin Lee", parsed.author)
        assertEquals("Literary", parsed.primaryCategory)
        assertEquals("9781538700001", parsed.isbn)
        assertTrue(parsed.subjects.none { it.equals("Accessible book", ignoreCase = true) })
    }

    @Test
    fun openLibrarySearchFiltersDigitalArchiveNoiseAndKeepsRealSubject() {
        val openLibJson =
            """
            {
              "docs": [
                {
                  "title": "Gray's Anatomy",
                  "author_name": ["Henry Gray"],
                  "isbn": ["9780443066849"],
                  "subject": [
                    "Accessible book",
                    "Protected DAISY",
                    "In library",
                    "open_syllabus_project",
                    "Human anatomy",
                    "Physiology"
                  ]
                }
              ]
            }
            """.trimIndent()

        val parsed = BookCatalogClient.parseOpenLibrarySearchJson(openLibJson)!!
        assertEquals("Henry Gray", parsed.author)
        assertEquals("Human anatomy", parsed.primaryCategory)
        assertEquals("9780443066849", parsed.isbn)
        assertEquals(listOf("Human anatomy", "Physiology"), parsed.subjects)
    }

    @Test
    fun catalogCacheEncodeAndDecodePreservesSpecialCharacters() {
        val original =
            BookCatalogEntry(
                author = "Min Jin Lee",
                primaryCategory = "Literary Fiction",
                subjects = listOf("Fiction", "Korean Fiction"),
                isbn = "9781538700001",
                source = "google_books",
                updatedAtMs = 1_797_650_000_000L,
            )
        val encoded = BookCatalogCache.encodeEntry(original)
        val decoded = BookCatalogCache.decodeEntry(encoded)
        assertEquals(original, decoded)
    }

    @Test
    fun googleBooksQueryUsesSpacesInsteadOfLiteralPlusAndRetriesWithoutSubtitle() =
        runBlocking {
            val capturedUrls = mutableListOf<String>()
            val resolved =
                BookCatalogClient.resolveBookCatalog(
                    title = "Atomic Habits: An Easy & Proven Way to Build Good Habits & Break Bad Ones (Z-Library)",
                    localFile = null,
                    mediaType = "application/epub+zip",
                    discoverHint = DiscoverCatalogHint(author = "James Clear", category = null),
                    onlineLookupEnabled = true,
                    fetcher = { url ->
                        capturedUrls += url
                        when {
                            url.contains("googleapis.com") && url.contains("Easy") -> """{"items":[]}"""
                            url.contains("googleapis.com") && url.contains("Atomic") ->
                                """
                                {
                                  "items": [
                                    {
                                      "volumeInfo": {
                                        "title": "Atomic Habits",
                                        "authors": ["James Clear"],
                                        "categories": ["Self-Help / Personal Growth"]
                                      }
                                    }
                                  ]
                                }
                                """.trimIndent()
                            else -> null
                        }
                    },
                )!!

            assertTrue(capturedUrls.any { it.contains("googleapis.com") })
            assertTrue(
                "Google Books query must not encode literal '+' (%2B) between intitle and inauthor: $capturedUrls",
                capturedUrls.filter { it.contains("googleapis.com") }.none { it.contains("%2B") },
            )
            assertTrue(
                "Expected subtitle-stripped retry query in $capturedUrls",
                capturedUrls.count { it.contains("googleapis.com") } >= 2,
            )
            assertEquals("Self-Help", resolved.primaryCategory)
            assertEquals("James Clear", resolved.author)
            assertEquals("google_books", resolved.source)
        }

    @Test
    fun fallsBackToAppleBooksWhenGoogleBooksAndOpenLibraryLackSubjects() =
        runBlocking {
            val resolved =
                BookCatalogClient.resolveBookCatalog(
                    title = "American Hagwon",
                    localFile = null,
                    mediaType = "application/epub+zip",
                    discoverHint = DiscoverCatalogHint(author = "Min Jin Lee"),
                    onlineLookupEnabled = true,
                    fetcher = { url ->
                        when {
                            url.contains("googleapis.com") -> null // e.g. HTTP 429 rate-limited
                            url.contains("openlibrary.org") ->
                                """{"docs":[{"title":"American Hagwon","author_name":["Min Jin Lee"]}]}"""
                            url.contains("itunes.apple.com") ->
                                """
                                {
                                  "resultCount": 1,
                                  "results": [
                                    {
                                      "kind": "ebook",
                                      "trackName": "American Hagwon",
                                      "artistName": "Min Jin Lee",
                                      "genres": ["Literary Fiction", "Books", "Fiction & Literature"]
                                    }
                                  ]
                                }
                                """.trimIndent()
                            else -> null
                        }
                    },
                )!!

            assertEquals("Literary Fiction", resolved.primaryCategory)
            assertEquals("Min Jin Lee", resolved.author)
            assertEquals("apple_books", resolved.source)
        }
}
