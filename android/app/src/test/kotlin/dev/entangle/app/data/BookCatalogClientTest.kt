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
        val artTitle =
            "The Art of Being ALONE Solitude Is My HOME, Loneliness Was My Cage " +
                "(Renuka Gavrani) (z-library.sk, 1lib.sk, z-lib.sk).pdf"
        assertEquals(
            setOf("Renuka Gavrani"),
            BookMetadataExtractor.authorHintsFromTitle(artTitle).toSet(),
        )
        assertEquals(
            "The Art of Being ALONE Solitude Is My HOME, Loneliness Was My Cage",
            BookMetadataExtractor.cleanSearchTitle(artTitle),
        )
        assertEquals("9780143127741", BookMetadataExtractor.normalizeIsbn("978-0-14-312774-1"))
        assertEquals("0735211299", BookMetadataExtractor.normalizeIsbn("ISBN 0735211299"))
        assertNull(BookMetadataExtractor.normalizeIsbn("not-an-isbn"))
    }

    @Test
    fun resolveBookCatalogUsesRealPdfMetadataWithoutNetwork() =
        runBlocking {
            val resolved =
                BookCatalogClient.resolveBookCatalog(
                    title = "dokumen.pub_essentials-of-medical-pharmacology-8th-edition.pdf",
                    localFile = null,
                    mediaType = "application/pdf",
                    onlineLookupEnabled = true,
                    fetcher = { error("Should not hit network when PDF metadata has a real subject") },
                    extractPdfMetadata = {
                        ExtractedBookMetadata(
                            title = "Essentials of Medical Pharmacology",
                            authors = listOf("K. D. Tripathi"),
                            subjects = listOf("Pharmacology"),
                            isbn = "9789352704996",
                        )
                    },
                )!!
            assertEquals("K. D. Tripathi", resolved.author)
            assertEquals("Pharmacology", resolved.primaryCategory)
            assertEquals("9789352704996", resolved.isbn)
        }

    @Test
    fun exactIsbnSearchUsesOpenLibrarySubjectAndDoesNotUseTitleOnlySearch() =
        runBlocking {
            val urls = mutableListOf<String>()
            val resolved =
                BookCatalogClient.resolveBookCatalog(
                    title = "Guyton-and-Hall-Textbook-of-Medical-Physiology-PDFDrive.com-.pdf",
                    localFile = null,
                    mediaType = "application/pdf",
                    onlineLookupEnabled = true,
                    indexedText = "ISBN: 978-1-4557-7005-2",
                    fetcher = { url ->
                        urls += url
                        when {
                            url.contains("openlibrary.org/isbn/9781455770052.json") ->
                                """{"works":[{"key":"/works/OL22472185W"}]}"""
                            url.contains("openlibrary.org/works/OL22472185W.json") ->
                                """{"subjects":["Physiology","Human physiology"]}"""
                            else -> null
                        }
                    },
                )!!
            assertEquals("Physiology", resolved.primaryCategory)
            assertEquals("open_library", resolved.source)
            assertTrue(urls.any { it.contains("openlibrary.org/isbn/9781455770052.json") })
        }

    @Test
    fun isbnNormalizationRejectsInvalidNumbersAndFindsTheValidOne() {
        assertEquals("9780143127741", BookMetadataExtractor.normalizeIsbn("9780143127741"))
        assertEquals("9789352704996", BookMetadataExtractor.normalizeIsbn("9741283608 9789352704996"))
        assertNull(BookMetadataExtractor.normalizeIsbn("9741283608"))
        assertNull(BookMetadataExtractor.normalizeIsbn("9780143127740"))
    }

    @Test
    fun indexedPageTextSuppliesRealCatalogQueryHints() =
        runBlocking {
            val captured = mutableListOf<String>()
            val resolved =
                BookCatalogClient.resolveBookCatalog(
                    title = "Ramadas Nayak Patho (4th Ed).pdf",
                    localFile = null,
                    mediaType = "application/pdf",
                    onlineLookupEnabled = true,
                    fetcher = { url ->
                        captured += url
                        when {
                            url.contains("googleapis.com") -> """{"items":[]}"""
                            url.contains("openlibrary.org/search.json") ->
                                """{"docs":[{"title":"Exam Preparatory Manual for Undergraduates PATHOLOGY","author_name":["Ramadas Nayak"],"subject":["Pathology, examinations, questions, etc."]}]}"""
                            else -> null
                        }
                    },
                    indexedText =
                        """
                        Jaypee Brothers Medical Publishers
                        Fourth Edition
                        Exam Preparatory Manual for Undergraduates—Pathology
                        Dr Ramadas Nayak
                        """.trimIndent(),
                )!!
            assertEquals("Pathology, examinations, questions, etc", resolved.primaryCategory)
            assertTrue(captured.any { it.contains("Exam") || it.contains("Ramadas") })
            assertTrue(captured.none { it.contains("Jaypee", ignoreCase = true) || it.contains("Headquarters", ignoreCase = true) })
        }

    @Test
    fun strictIdentityRejectsWrongBooksAndSameTitleByAnotherAuthor() {
        val wrongArt =
            BookCatalogClient.parseOpenLibrarySearchJson(
                json =
                    """
                    {"docs":[{"title":"The Art of Being Alone","author_name":["Shuntarō Tanikawa"],"subject":["Poetry"],"isbn":["9781933947273"]}]}
                    """.trimIndent(),
                expectedTitles = listOf("The Art of Being Alone"),
                expectedAuthors = listOf("Renuka Gavrani"),
                expectedIsbn = null,
            )
        assertNull(wrongArt)

        val wrongAnatomy =
            BookCatalogClient.parseGoogleBooksJson(
                json =
                    """
                    {"items":[{"volumeInfo":{"title":"Management","authors":["Don Hellriegel"],"categories":["Organisatiekunde"]}}]}
                    """.trimIndent(),
                expectedTitles = listOf("Human Anatomy Upper Limb Thorax Regional and Applied Dissection and Clinical"),
                expectedAuthors = listOf("BD Chaurasia"),
                expectedIsbn = null,
            )
        assertNull(wrongAnatomy)

        val wrongRamadas =
            BookCatalogClient.parseOpenLibrarySearchJson(
                json =
                    """
                    {"docs":[{"title":"Al-Anon's Twelve Steps & Twelve Traditions","author_name":["Al-Anon Family Group Headquarters, inc"],"subject":["Twelve-step programs"]}]}
                    """.trimIndent(),
                expectedTitles = listOf("Ramadas Nayak Patho"),
                expectedAuthors = listOf("Ramadas Nayak"),
                expectedIsbn = null,
            )
        assertNull(wrongRamadas)

        val wrongRobbins =
            BookCatalogClient.parseGoogleBooksJson(
                json =
                    """
                    {"items":[{"volumeInfo":{"title":"Legislative Bills","authors":["Canada. Legislature. Legislative Assembly."],"categories":["Legislative Bills"]}}]}
                    """.trimIndent(),
                expectedTitles = listOf("Robbins Cotran Kumar Pathologic Basis of Disease"),
                expectedAuthors = listOf("Vinay Kumar"),
                expectedIsbn = null,
            )
        assertNull(wrongRobbins)
    }

    @Test
    fun googleBooksFeedValidatesIdentityAndExtractsRealSubjects() {
        val atom =
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom" xmlns:dc="http://purl.org/dc/terms/">
              <entry>
                <title>The Art of Being Alone</title>
                <dc:creator>Shuntarō Tanikawa</dc:creator>
                <dc:identifier>ISBN:9781933947273</dc:identifier>
                <dc:subject>Poetry</dc:subject>
                <dc:title>The Art of Being Alone</dc:title>
              </entry>
              <entry>
                <title>The Art of Being Alone</title>
                <dc:creator>Renuka Gavrani</dc:creator>
                <dc:identifier>ISBN:9355434022</dc:identifier>
                <dc:identifier>ISBN:9789355434029</dc:identifier>
                <dc:subject>Social Science</dc:subject>
                <dc:title>The Art of Being Alone</dc:title>
                <dc:title>Loneliness Was My Cage, Solitude Is My Home</dc:title>
              </entry>
            </feed>
            """.trimIndent()

        val parsed =
            BookCatalogClient.parseGoogleBooksFeedXml(
                xml = atom,
                expectedTitles = listOf("The Art of Being Alone"),
                expectedAuthors = listOf("Renuka Gavrani"),
                expectedIsbn = null,
            )!!
        assertEquals("Renuka Gavrani", parsed.author)
        assertEquals("Social Science", parsed.primaryCategory)
        assertEquals("9789355434029", parsed.isbn)
        assertEquals("google_books_feed", parsed.source)
    }

    @Test
    fun resolveBookCatalogFallsBackToGoogleBooksFeedWhenApiAndOpenLibraryHaveNoVerifiedSubject() =
        runBlocking {
            val artTitle =
                "The Art of Being ALONE Solitude Is My HOME, Loneliness Was My Cage " +
                    "(Renuka Gavrani) (z-library.sk, 1lib.sk, z-lib.sk).pdf"
            val resolved =
                BookCatalogClient.resolveBookCatalog(
                    title = artTitle,
                    localFile = null,
                    mediaType = "application/pdf",
                    onlineLookupEnabled = true,
                    fetcher = { url ->
                        when {
                            url.contains("googleapis.com") -> null
                            url.contains("openlibrary.org") -> """{"docs":[]}"""
                            url.contains("books.google.com/books/feeds/volumes") ->
                                """
                                <feed xmlns="http://www.w3.org/2005/Atom" xmlns:dc="http://purl.org/dc/terms/">
                                  <entry>
                                    <dc:creator>Renuka Gavrani</dc:creator>
                                    <dc:identifier>ISBN:9789355434029</dc:identifier>
                                    <dc:subject>Social Science</dc:subject>
                                    <dc:title>The Art of Being Alone</dc:title>
                                  </entry>
                                </feed>
                                """.trimIndent()
                            else -> null
                        }
                    },
                    extractPdfMetadata = {
                        ExtractedBookMetadata(
                            title = "Aspose",
                            authors = listOf("Aspose.Pdf.EpubToPdfConverter"),
                            subjects = listOf("Aspose"),
                        )
                    },
                )!!

            assertEquals("Social Science", resolved.primaryCategory)
            assertEquals("Renuka Gavrani", resolved.author)
            assertEquals("google_books_feed", resolved.source)
        }

    @Test
    fun verifiedAuthorAndStrongTitleOverlapRecoverVerifiedEditionSubject() =
        runBlocking {
            val resolved =
                BookCatalogClient.resolveBookCatalog(
                    title =
                        "human-anatomy-upper-limb-thorax-reginal-and-applied-dissection-and-clinical-" +
                            "10ed-vol-1-tenth-edtion-9349057212-9789349057210.pdf",
                    localFile = null,
                    mediaType = "application/pdf",
                    onlineLookupEnabled = true,
                    fetcher = { url ->
                        when {
                            url.contains("googleapis.com") -> null
                            url.contains("openlibrary.org") -> """{"docs":[]}"""
                            url.contains("books.google.com/books/feeds/volumes") ->
                                """
                                <feed xmlns="http://www.w3.org/2005/Atom" xmlns:dc="http://purl.org/dc/terms/">
                                  <entry>
                                    <dc:creator>B. D. Chaurasia</dc:creator>
                                    <dc:identifier>ISBN:9789388902734</dc:identifier>
                                    <dc:identifier>ISBN:9789388902731</dc:identifier>
                                    <dc:subject>Medical</dc:subject>
                                    <dc:title>BD Chaurasia's Human Anatomy, Volume 1</dc:title>
                                    <dc:title>Regional and Applied Dissection and Clinical: Upper Limb and Thorax</dc:title>
                                  </entry>
                                </feed>
                                """.trimIndent()
                            else -> null
                        }
                    },
                    indexedText =
                        """
                        Competency Based
                        BD Chaurasia’s
                        Human
                        Anatomy
                        Regional and Applied Dissection and Clinical
                        Tenth Edition
                        Volume 1
                        Upper Limb
                        Thorax
                        Dr BD Chaurasia (1937–1985)
                        """.trimIndent(),
                )!!

            assertEquals("Medical", resolved.primaryCategory)
            assertEquals("B. D. Chaurasia", resolved.author)
            assertEquals("google_books_feed", resolved.source)
        }

    @Test
    fun converterMetadataIsIgnoredInsteadOfBecomingAShelf() =
        runBlocking {
            val resolved =
                BookCatalogClient.resolveBookCatalog(
                    title = "The Art of Being ALONE.pdf",
                    localFile = null,
                    mediaType = "application/pdf",
                    onlineLookupEnabled = false,
                    extractPdfMetadata = {
                        ExtractedBookMetadata(
                            title = "Aspose",
                            authors = listOf("Aspose.Pdf.EpubToPdfConverter"),
                            subjects = listOf("Aspose"),
                            isbn = null,
                        )
                    },
                )
            assertNull(resolved?.primaryCategory)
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
                      {"type": "ISBN_13", "identifier": "9781538700006"}
                    ]
                  }
                }
              ]
            }
            """.trimIndent()

        val parsed =
            BookCatalogClient.parseGoogleBooksJson(
                json = sampleJson,
                expectedTitles = listOf("American Hagwon"),
                expectedAuthors = listOf("Min Jin Lee"),
                expectedIsbn = null,
            )!!
        assertEquals("Min Jin Lee", parsed.author)
        assertEquals("Literary", parsed.primaryCategory)
        assertEquals("9781538700006", parsed.isbn)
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

        val parsed =
            BookCatalogClient.parseOpenLibrarySearchJson(
                json = openLibJson,
                expectedTitles = listOf("Gray's Anatomy"),
                expectedAuthors = listOf("Henry Gray"),
                expectedIsbn = null,
            )!!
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
                isbn = "9781538700006",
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
