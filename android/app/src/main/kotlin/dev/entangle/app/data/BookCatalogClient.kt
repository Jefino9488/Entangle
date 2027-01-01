package dev.entangle.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.InputSource
import java.io.File
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.Normalizer
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

internal data class CatalogLookupResult(
    val author: String? = null,
    val primaryCategory: String? = null,
    val subjects: List<String> = emptyList(),
    val isbn: String? = null,
    val source: String = "",
)

data class DiscoverCatalogHint(
    val author: String? = null,
    val category: String? = null,
    val subjects: List<String> = emptyList(),
    val isbn: String? = null,
)

internal object BookCatalogClient {
    private const val USER_AGENT = "EntangleReader/1.0 (+https://entangle.dev)"
    private val ignoredCatalogTags =
        setOf(
            "general",
            "accessible book",
            "protected daisy",
            "in library",
            "overdrive",
            "large type books",
            "lending library",
            "internet archive wishlist",
            "new york times bestseller",
            "new york times reviewed",
            "fiction, general",
            "nonfiction",
            "books",
            "ebooks",
            "ebook",
            "reading level-grade 11",
            "reading level-grade 12",
            "open syllabus project",
            "juvenile",
        )
    private val broadBisacContainers =
        setOf(
            "fiction",
            "juvenile fiction",
            "young adult fiction",
            "nonfiction",
            "juvenile nonfiction",
            "medical",
            "science",
            "history",
            "technology & engineering",
            "social science",
            "comics & graphic novels",
        )

    suspend fun resolveBookCatalog(
        title: String,
        localFile: File?,
        mediaType: String,
        discoverHint: DiscoverCatalogHint? = null,
        onlineLookupEnabled: Boolean = true,
        fetcher: (String) -> String? = ::httpGetText,
        extractPdfMetadata: (suspend (File) -> ExtractedBookMetadata?)? = null,
        indexedText: String? = null,
    ): CatalogLookupResult? =
        withContext(Dispatchers.IO) {
            val extracted =
                if (mediaType == "application/pdf" && extractPdfMetadata != null) {
                    extractPdfMetadata(localFile ?: File("")) ?: BookMetadataExtractor.extractFromFile(localFile, mediaType, title)
                } else {
                    BookMetadataExtractor.extractFromFile(localFile, mediaType, title)
                }
            val pageHint = parseCatalogPageHint(indexedText.orEmpty())
            val authors =
                buildList {
                    discoverHint
                        ?.author
                        ?.trim()
                        ?.takeIf { it.isNotBlank() }
                        ?.let(::add)
                    extracted.authors.filter(::isCatalogAuthor).forEach { if (it !in this) add(it) }
                    BookMetadataExtractor
                        .authorHintsFromTitle(title)
                        .filter(::isCatalogAuthor)
                        .forEach { if (it !in this) add(it) }
                    pageHint
                        ?.authors
                        .orEmpty()
                        .filter(::isCatalogAuthor)
                        .forEach { if (it !in this) add(it) }
                }.map(String::trim)
                    .filter { it.isNotBlank() }
                    .distinctBy { it.lowercase() }
            val isbn =
                discoverHint?.isbn?.let(BookMetadataExtractor::normalizeIsbn)
                    ?: extracted.isbn
                    ?: BookMetadataExtractor.normalizeIsbn("${title}\n${indexedText.orEmpty()}")
            val fileTitle = BookMetadataExtractor.cleanSearchTitle(title)
            val extractedTitle =
                extracted.title
                    .takeIf { it.isNotBlank() && !looksLikeToolMetadata(it) }
                    ?.let(BookMetadataExtractor::cleanSearchTitle)
            val expectedTitles =
                listOfNotNull(extractedTitle, fileTitle, pageHint?.title)
                    .map(String::trim)
                    .filter { it.isNotBlank() && !looksLikeToolMetadata(it) }
                    .distinctBy(::normalizeIdentityText)
            val searchTitle = expectedTitles.firstOrNull().orEmpty()

            val localHintSubjects =
                buildList {
                    discoverHint
                        ?.category
                        ?.trim()
                        ?.takeIf { it.isNotBlank() }
                        ?.let(::add)
                    discoverHint?.subjects?.forEach(::add)
                    extracted.subjects.filterNot(::isToolMetadataSubject).forEach(::add)
                }
            val cleanedLocal = cleanCatalogSubjects(localHintSubjects)
            val localPrimary = pickPrimaryShelfCategory(localHintSubjects)
            if (localPrimary != null) {
                return@withContext CatalogLookupResult(
                    author = authors.firstOrNull(),
                    primaryCategory = localPrimary,
                    subjects = cleanedLocal,
                    isbn = isbn,
                    source = if (discoverHint != null) "discover" else "embedded_metadata",
                )
            }

            if (!onlineLookupEnabled) {
                return@withContext if (authors.isNotEmpty() || isbn != null) {
                    CatalogLookupResult(
                        author = authors.firstOrNull(),
                        primaryCategory = null,
                        subjects = emptyList(),
                        isbn = isbn,
                        source = "embedded",
                    )
                } else {
                    null
                }
            }

            if (expectedTitles.isEmpty()) return@withContext null

            var verifiedWithoutCategory: CatalogLookupResult? = null
            val lookups: List<() -> CatalogLookupResult?> =
                listOf(
                    { lookupGoogleBooks(expectedTitles, authors, isbn, indexedText, fetcher) },
                    { lookupOpenLibrary(expectedTitles, authors, isbn, indexedText, fetcher) },
                    { lookupGoogleBooksFeed(expectedTitles, authors, isbn, indexedText, fetcher) },
                    { lookupAppleBooks(expectedTitles, authors, isbn, indexedText, fetcher) },
                )
            for (lookup in lookups) {
                val result = lookup() ?: continue
                val normalized =
                    result.copy(
                        author = result.author ?: authors.firstOrNull(),
                        isbn = result.isbn ?: isbn,
                    )
                if (normalized.primaryCategory != null) return@withContext normalized
                if (verifiedWithoutCategory == null) verifiedWithoutCategory = normalized
            }
            if (verifiedWithoutCategory != null) return@withContext verifiedWithoutCategory

            if (authors.isNotEmpty() || isbn != null) {
                CatalogLookupResult(
                    author = authors.firstOrNull(),
                    primaryCategory = null,
                    subjects = emptyList(),
                    isbn = isbn,
                    source = "embedded",
                )
            } else {
                null
            }
        }

    internal fun lookupGoogleBooks(
        expectedTitles: List<String>,
        authors: List<String>,
        isbn: String?,
        indexedText: String?,
        fetcher: (String) -> String?,
    ): CatalogLookupResult? {
        val primaryAuthor = authors.firstOrNull()?.trim().orEmpty()
        val queries =
            buildList {
                if (!isbn.isNullOrBlank()) add("isbn:$isbn")
                catalogSearchTitles(expectedTitles).take(3).forEach { title ->
                    if (primaryAuthor.isNotBlank()) {
                        add("intitle:\"$title\" inauthor:\"$primaryAuthor\"")
                    }
                    add(title)
                    if (primaryAuthor.isNotBlank()) add("$title $primaryAuthor")
                }
            }.distinct()
        var fallback: CatalogLookupResult? = null
        for (query in queries.take(7)) {
            val encoded = URLEncoder.encode(query, Charsets.UTF_8.name())
            val url =
                "https://www.googleapis.com/books/v1/volumes?q=$encoded&maxResults=4&fields=items(volumeInfo(title,authors,categories,industryIdentifiers))"
            val body = fetcher(url) ?: continue
            val parsed =
                parseGoogleBooksJson(
                    json = body,
                    expectedTitles = expectedTitles,
                    expectedAuthors = authors,
                    expectedIsbn = isbn,
                    indexedText = indexedText,
                ) ?: continue
            if (parsed.primaryCategory != null) return parsed
            if (fallback == null) fallback = parsed
        }
        return fallback
    }

    internal fun lookupOpenLibrary(
        expectedTitles: List<String>,
        authors: List<String>,
        isbn: String?,
        indexedText: String?,
        fetcher: (String) -> String?,
    ): CatalogLookupResult? {
        val normalizedIsbn = isbn?.let(BookMetadataExtractor::normalizeIsbn)
        if (!normalizedIsbn.isNullOrBlank()) {
            val editionBody = fetcher("https://openlibrary.org/isbn/$normalizedIsbn.json")
            if (editionBody != null) {
                val (workKeys, editionSubjects) = parseOpenLibraryEditionWorkRefs(editionBody)
                val allSubjects = editionSubjects.toMutableList()
                for (workKey in workKeys.take(1)) {
                    val path = if (workKey.startsWith("/")) workKey else "/works/$workKey"
                    fetcher("https://openlibrary.org$path.json")?.let { workBody ->
                        allSubjects += parseOpenLibraryWorkSubjects(workBody)
                    }
                }
                val primary = pickPrimaryShelfCategory(allSubjects)
                if (primary != null) {
                    return CatalogLookupResult(
                        author = authors.firstOrNull(),
                        primaryCategory = primary,
                        subjects = cleanCatalogSubjects(allSubjects),
                        isbn = normalizedIsbn,
                        source = "open_library",
                    )
                }
            }

            val searchBody =
                fetcher(
                    "https://openlibrary.org/search.json?isbn=${URLEncoder.encode(normalizedIsbn, Charsets.UTF_8.name())}" +
                        "&fields=title,author_name,subject,isbn&limit=4",
                )
            if (searchBody != null) {
                parseOpenLibrarySearchJson(
                    json = searchBody,
                    expectedTitles = expectedTitles,
                    expectedAuthors = authors,
                    expectedIsbn = normalizedIsbn,
                    indexedText = indexedText,
                )?.let { parsed ->
                    if (parsed.primaryCategory != null) {
                        return parsed.copy(
                            author = parsed.author ?: authors.firstOrNull(),
                            isbn = parsed.isbn ?: normalizedIsbn,
                        )
                    }
                }
            }
        }

        val primaryAuthor = authors.firstOrNull()?.trim()?.takeIf { it.isNotBlank() }
        val titleQueries = catalogSearchTitles(expectedTitles).take(3)
        val attempts =
            buildList {
                if (primaryAuthor != null) {
                    titleQueries.forEach { add(it to primaryAuthor) }
                }
                titleQueries.forEach { add(it to null) }
            }.distinct()
        var fallback: CatalogLookupResult? = null
        for ((candidateTitle, candidateAuthor) in attempts.take(6)) {
            val params =
                buildList {
                    add("q=${URLEncoder.encode(candidateTitle, Charsets.UTF_8.name())}")
                    if (candidateAuthor != null) {
                        add("author=${URLEncoder.encode(candidateAuthor, Charsets.UTF_8.name())}")
                    }
                    add("fields=title,author_name,subject,isbn")
                    add("limit=4")
                }
            val body = fetcher("https://openlibrary.org/search.json?${params.joinToString("&")}") ?: continue
            val parsed =
                parseOpenLibrarySearchJson(
                    json = body,
                    expectedTitles = expectedTitles,
                    expectedAuthors = authors,
                    expectedIsbn = isbn,
                    indexedText = indexedText,
                ) ?: continue
            if (parsed.primaryCategory != null) return parsed
            if (fallback == null) fallback = parsed
        }
        return fallback
    }

    internal fun lookupGoogleBooksFeed(
        expectedTitles: List<String>,
        authors: List<String>,
        isbn: String?,
        indexedText: String?,
        fetcher: (String) -> String?,
    ): CatalogLookupResult? {
        val primaryAuthor = authors.firstOrNull()?.trim().orEmpty()
        val queries =
            buildList {
                if (!isbn.isNullOrBlank()) add("isbn:$isbn")
                catalogSearchTitles(expectedTitles).take(3).forEach { title ->
                    if (primaryAuthor.isNotBlank()) add("$title $primaryAuthor")
                    add(title)
                }
            }.distinct()
        var fallback: CatalogLookupResult? = null
        for (query in queries.take(7)) {
            val encoded = URLEncoder.encode(query, Charsets.UTF_8.name())
            val url = "https://books.google.com/books/feeds/volumes?q=$encoded&max-results=4"
            val body = fetcher(url) ?: continue
            val parsed =
                parseGoogleBooksFeedXml(
                    xml = body,
                    expectedTitles = expectedTitles,
                    expectedAuthors = authors,
                    expectedIsbn = isbn,
                    indexedText = indexedText,
                ) ?: continue
            if (parsed.primaryCategory != null) return parsed
            if (fallback == null) fallback = parsed
        }
        return fallback
    }

    internal fun lookupAppleBooks(
        expectedTitles: List<String>,
        authors: List<String>,
        isbn: String?,
        indexedText: String?,
        fetcher: (String) -> String?,
    ): CatalogLookupResult? {
        if (!isbn.isNullOrBlank()) {
            fetcher("https://itunes.apple.com/lookup?isbn=${URLEncoder.encode(isbn, Charsets.UTF_8.name())}")?.let { body ->
                val parsed =
                    parseAppleBooksJson(
                        json = body,
                        expectedTitles = expectedTitles,
                        expectedAuthors = authors,
                        expectedIsbn = isbn,
                        indexedText = indexedText,
                        exactIsbnLookup = true,
                    )
                if (parsed?.primaryCategory != null) return parsed
            }
        }
        val primaryAuthor = authors.firstOrNull()?.trim().orEmpty()
        val terms =
            catalogSearchTitles(expectedTitles)
                .take(2)
                .flatMap { title ->
                    listOfNotNull(
                        title,
                        primaryAuthor.takeIf { it.isNotBlank() }?.let { "$title $it" },
                    )
                }.distinct()
        var fallback: CatalogLookupResult? = null
        for (term in terms.take(4)) {
            val encoded = URLEncoder.encode(term, Charsets.UTF_8.name())
            val body = fetcher("https://itunes.apple.com/search?term=$encoded&media=ebook&limit=5") ?: continue
            val parsed =
                parseAppleBooksJson(
                    json = body,
                    expectedTitles = expectedTitles,
                    expectedAuthors = authors,
                    expectedIsbn = isbn,
                    indexedText = indexedText,
                ) ?: continue
            if (parsed.primaryCategory != null) return parsed
            if (fallback == null) fallback = parsed
        }
        return fallback
    }

    private fun catalogSearchTitles(expectedTitles: List<String>): List<String> =
        expectedTitles
            .flatMap { raw ->
                val cleaned = BookMetadataExtractor.cleanSearchTitle(raw)
                val short = stripSubtitle(cleaned)
                val leading =
                    titleCoreTokens(cleaned)
                        .take(8)
                        .joinToString(" ")
                        .takeIf { it.length >= 12 }
                listOfNotNull(cleaned, short.takeIf { it.isNotBlank() }, leading)
            }.map(String::trim)
            .filter { it.isNotBlank() }
            .distinctBy { it.lowercase() }

    private fun parseCatalogPageHint(text: String): CatalogPageHint? {
        if (text.isBlank()) return null
        val lines =
            text
                .replace('\r', '\n')
                .replace('\u00a0', ' ')
                .lineSequence()
                .map { it.replace(Regex("""\s+"""), " ").trim() }
                .filter { it.isNotBlank() }
                .take(100)
                .toList()
        val title =
            lines
                .firstNotNullOfOrNull { line ->
                    Regex("""^(?:book\s+)?title\s*[:–—-]\s*(.+)$""", RegexOption.IGNORE_CASE)
                        .matchEntire(line)
                        ?.groupValues
                        ?.getOrNull(1)
                        ?.trim()
                        ?.takeIf { it.length in 3..160 && !looksLikeToolMetadata(it) }
                }
        val authors =
            lines
                .mapNotNull(::parsePageAuthor)
                .filter(::isCatalogAuthor)
                .distinct()
                .take(6)
        return CatalogPageHint(
            title = title,
            authors = authors,
        )
    }

    private data class CatalogPageHint(
        val title: String?,
        val authors: List<String>,
    )

    private fun parsePageAuthor(rawLine: String): String? {
        val line =
            rawLine
                .replace(Regex("""\s*\([^)]*\d[^)]*\)\s*"""), " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
        if (line.length !in 4..80) return null
        Regex("""^(?:authors?|written\s+by|by)\s*[:–—-]\s*(.+)$""", RegexOption.IGNORE_CASE)
            .matchEntire(line)
            ?.groupValues
            ?.getOrNull(1)
            ?.trim()
            ?.takeIf { it.length in 4..80 }
            ?.let { return it.takeIf(::isCatalogAuthor) }

        val honorific = Regex("""^(?:dr|prof|professor)\.?\s+""", RegexOption.IGNORE_CASE)
        if (honorific.containsMatchIn(line)) {
            val candidate =
                line
                    .replace(honorific, "")
                    .substringBefore(" was ")
                    .substringBefore(" is ")
                    .trim()
            val words = candidate.split(Regex("""\s+""")).filter { it.isNotBlank() }
            if (candidate.none(Char::isDigit) && words.size in 2..5 && candidate.length <= 60) return candidate
        }

        if (!line.any(Char::isDigit) &&
            Regex(
                """\b(?:MD|PhD|MBBS|MS|MCh|DM|FRCPath|FAMS|FACS|DSc|MPH)\b""",
                RegexOption.IGNORE_CASE,
            ).containsMatchIn(line)
        ) {
            val beforeCredentials =
                line
                    .substringBefore(" - ")
                    .substringBefore(',')
                    .replace(
                        Regex(
                            """\b(?:MD|PhD|MBBS|MS|MCh|DM|FRCPath|FAMS|FACS|DSc|MPH)\b""",
                            RegexOption.IGNORE_CASE,
                        ),
                        " ",
                    ).replace(Regex("""\s+"""), " ")
                    .trim()
            val words = beforeCredentials.split(Regex("""\s+""")).filter { it.isNotBlank() }
            if (words.size in 2..5 && beforeCredentials.length <= 60) return beforeCredentials
        }
        return null
    }

    private fun isToolMetadataSubject(raw: String): Boolean {
        val lower = raw.trim().lowercase()
        return lower in setOf("aspopdf", "aspose", "aspopdf.epubtopdfconverter") ||
            lower.startsWith("aspopdf.")
    }

    private fun isCatalogAuthor(raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.length !in 3..120) return false
        val lower = trimmed.lowercase()
        if (lower.startsWith("aspose") || lower.contains("epubtopdfconverter")) return false
        if (lower in setOf("unknown", "anonymous", "author", "authors")) return false
        return trimmed.any(Char::isLetter)
    }

    private fun looksLikeToolMetadata(title: String): Boolean {
        val lower = title.trim().lowercase()
        if (lower.isEmpty()) return true
        if (lower.startsWith("microsoft word")) return true
        if (lower.startsWith("untitled")) return true
        return lower in setOf("aspopdf", "aspose", "document", "ebook")
    }

    private fun stripSubtitle(title: String): String {
        val beforeColon = title.substringBefore(':').trim()
        val beforeDash = beforeColon.substringBefore(" - ").trim()
        return if (beforeDash.length >= 3) beforeDash else beforeColon
    }

    internal fun parseGoogleBooksJson(
        json: String,
        expectedTitles: List<String>,
        expectedAuthors: List<String>,
        expectedIsbn: String?,
        indexedText: String? = null,
    ): CatalogLookupResult? {
        val root = MiniJson.parseObject(json) ?: return null
        val items = MiniJson.list(root["items"])
        var fallback: CatalogLookupResult? = null
        for (itemAny in items) {
            val item = MiniJson.obj(itemAny) ?: continue
            val volumeInfo = MiniJson.obj(item["volumeInfo"]) ?: continue
            val authors = MiniJson.stringList(volumeInfo["authors"])
            val title =
                listOfNotNull(
                    volumeInfo["title"]?.toString()?.trim()?.takeIf { it.isNotBlank() },
                    volumeInfo["subtitle"]?.toString()?.trim()?.takeIf { it.isNotBlank() },
                ).joinToString(": ")
            val identifiers = MiniJson.list(volumeInfo["industryIdentifiers"])
            val isbns =
                identifiers
                    .mapNotNull { MiniJson.obj(it)?.get("identifier")?.toString() }
                    .mapNotNull(BookMetadataExtractor::normalizeIsbn)
            if (!catalogRecordMatches(
                    expectedTitles = expectedTitles,
                    expectedAuthors = expectedAuthors,
                    expectedIsbn = expectedIsbn,
                    indexedText = indexedText,
                    candidateTitle = title,
                    candidateAuthors = authors,
                    candidateIsbns = isbns,
                )
            ) {
                continue
            }
            val isbn = selectCatalogIsbn(isbns, expectedIsbn)
            val categories = MiniJson.stringList(volumeInfo["categories"])
            val cleaned = cleanCatalogSubjects(categories)
            val primary = pickPrimaryShelfCategory(categories)
            val result =
                CatalogLookupResult(
                    author = authors.firstOrNull(),
                    primaryCategory = primary,
                    subjects = cleaned,
                    isbn = isbn,
                    source = "google_books",
                )
            if (primary != null) return result
            if (fallback == null && (result.author != null || result.isbn != null)) {
                fallback = result
            }
        }
        return fallback
    }

    internal fun parseGoogleBooksFeedXml(
        xml: String,
        expectedTitles: List<String>,
        expectedAuthors: List<String>,
        expectedIsbn: String?,
        indexedText: String? = null,
    ): CatalogLookupResult? {
        val document =
            runCatching {
                newSafeDocumentBuilder().parse(InputSource(StringReader(xml)))
            }.getOrNull() ?: return null
        val entries = document.documentElement.descendantsByLocalName("entry")
        var fallback: CatalogLookupResult? = null
        for (entry in entries) {
            val title = entry.dcTexts("title").joinToString(": ").trim()
            val authors = entry.dcTexts("creator").map(String::trim).filter(::isCatalogAuthor)
            val subjects = entry.dcTexts("subject").map(String::trim).filter { it.isNotBlank() }
            val isbns =
                entry
                    .dcTexts("identifier")
                    .mapNotNull(BookMetadataExtractor::normalizeIsbn)
            if (!catalogRecordMatches(
                    expectedTitles = expectedTitles,
                    expectedAuthors = expectedAuthors,
                    expectedIsbn = expectedIsbn,
                    indexedText = indexedText,
                    candidateTitle = title,
                    candidateAuthors = authors,
                    candidateIsbns = isbns,
                )
            ) {
                continue
            }
            val cleaned = cleanCatalogSubjects(subjects)
            val primary = pickPrimaryShelfCategory(subjects)
            val result =
                CatalogLookupResult(
                    author = authors.firstOrNull(),
                    primaryCategory = primary,
                    subjects = cleaned,
                    isbn = selectCatalogIsbn(isbns, expectedIsbn),
                    source = "google_books_feed",
                )
            if (primary != null) return result
            if (fallback == null && (result.author != null || result.isbn != null)) {
                fallback = result
            }
        }
        return fallback
    }

    internal fun parseAppleBooksJson(
        json: String,
        expectedTitles: List<String>,
        expectedAuthors: List<String>,
        expectedIsbn: String?,
        indexedText: String? = null,
        exactIsbnLookup: Boolean = false,
    ): CatalogLookupResult? {
        val root = MiniJson.parseObject(json) ?: return null
        val results = MiniJson.list(root["results"])
        var fallback: CatalogLookupResult? = null
        for (entryAny in results) {
            val item = MiniJson.obj(entryAny) ?: continue
            val kind = item["kind"]?.toString().orEmpty()
            if (kind.isNotBlank() && !kind.equals("ebook", ignoreCase = true)) continue
            val candidateTitle = item["trackName"]?.toString().orEmpty()
            val author = item["artistName"]?.toString()?.trim()?.takeIf(::isCatalogAuthor)
            val isbns =
                buildList {
                    item["isbn"]?.toString()?.let(BookMetadataExtractor::normalizeIsbn)?.let(::add)
                    if (exactIsbnLookup) expectedIsbn?.let(BookMetadataExtractor::normalizeIsbn)?.let(::add)
                }
            if (!catalogRecordMatches(
                    expectedTitles = expectedTitles,
                    expectedAuthors = expectedAuthors,
                    expectedIsbn = expectedIsbn,
                    indexedText = indexedText,
                    candidateTitle = candidateTitle,
                    candidateAuthors = listOfNotNull(author),
                    candidateIsbns = isbns,
                )
            ) {
                continue
            }
            val genres = MiniJson.stringList(item["genres"])
            val cleaned = cleanCatalogSubjects(genres)
            val primary = pickPrimaryShelfCategory(genres)
            val result =
                CatalogLookupResult(
                    author = author,
                    primaryCategory = primary,
                    subjects = cleaned,
                    isbn = selectCatalogIsbn(isbns, expectedIsbn),
                    source = "apple_books",
                )
            if (primary != null) return result
            if (fallback == null && (result.author != null || result.isbn != null)) {
                fallback = result
            }
        }
        return fallback
    }

    internal fun parseOpenLibraryEditionWorkRefs(json: String): Pair<List<String>, List<String>> {
        val root = MiniJson.parseObject(json) ?: return emptyList<String>() to emptyList()
        val works =
            MiniJson
                .list(root["works"])
                .mapNotNull {
                    MiniJson
                        .obj(it)
                        ?.get("key")
                        ?.toString()
                        ?.trim()
                }.filter { it.isNotBlank() }
        val subjects = MiniJson.stringList(root["subjects"])
        return works to subjects
    }

    internal fun parseOpenLibraryWorkSubjects(json: String): List<String> {
        val root = MiniJson.parseObject(json) ?: return emptyList()
        return MiniJson.stringList(root["subjects"])
    }

    internal fun parseOpenLibrarySearchJson(
        json: String,
        expectedTitles: List<String>,
        expectedAuthors: List<String>,
        expectedIsbn: String?,
        indexedText: String? = null,
    ): CatalogLookupResult? {
        val root = MiniJson.parseObject(json) ?: return null
        val docs = MiniJson.list(root["docs"])
        var fallback: CatalogLookupResult? = null
        for (docAny in docs) {
            val doc = MiniJson.obj(docAny) ?: continue
            val authors = MiniJson.stringList(doc["author_name"])
            val title =
                listOfNotNull(
                    doc["title"]?.toString()?.trim()?.takeIf { it.isNotBlank() },
                    doc["subtitle"]?.toString()?.trim()?.takeIf { it.isNotBlank() },
                ).joinToString(": ")
            val isbns =
                MiniJson
                    .stringList(doc["isbn"])
                    .mapNotNull(BookMetadataExtractor::normalizeIsbn)
            if (!catalogRecordMatches(
                    expectedTitles = expectedTitles,
                    expectedAuthors = expectedAuthors,
                    expectedIsbn = expectedIsbn,
                    indexedText = indexedText,
                    candidateTitle = title,
                    candidateAuthors = authors,
                    candidateIsbns = isbns,
                )
            ) {
                continue
            }
            val subjects = MiniJson.stringList(doc["subject"])
            val cleaned = cleanCatalogSubjects(subjects)
            val primary = pickPrimaryShelfCategory(subjects)
            val result =
                CatalogLookupResult(
                    author = authors.firstOrNull(),
                    primaryCategory = primary,
                    subjects = cleaned,
                    isbn = selectCatalogIsbn(isbns, expectedIsbn),
                    source = "open_library",
                )
            if (primary != null) return result
            if (fallback == null && (result.author != null || result.isbn != null)) {
                fallback = result
            }
        }
        return fallback
    }

    private fun catalogRecordMatches(
        expectedTitles: List<String>,
        expectedAuthors: List<String>,
        expectedIsbn: String?,
        indexedText: String?,
        candidateTitle: String,
        candidateAuthors: List<String>,
        candidateIsbns: List<String>,
    ): Boolean {
        val expectedCanonicalIsbn = canonicalIsbn(expectedIsbn)
        if (expectedCanonicalIsbn != null &&
            candidateIsbns.any { canonicalIsbn(it) == expectedCanonicalIsbn }
        ) {
            return true
        }
        if (expectedTitles.isEmpty() || candidateTitle.isBlank()) return false

        val cleanExpectedAuthors = expectedAuthors.filter(::isCatalogAuthor)
        val cleanCandidateAuthors = candidateAuthors.filter(::isCatalogAuthor)
        if (cleanExpectedAuthors.isNotEmpty() && cleanCandidateAuthors.isEmpty()) return false

        val authorEvidence =
            if (cleanExpectedAuthors.isNotEmpty()) {
                val explicitMatch =
                    cleanExpectedAuthors.firstNotNullOfOrNull { expected ->
                        cleanCandidateAuthors.firstOrNull { candidate -> authorsMatch(expected, candidate) }
                    }
                val implicitMatch =
                    cleanCandidateAuthors.firstOrNull { authorMatchesExpectedTitles(it, expectedTitles) }
                (explicitMatch ?: implicitMatch ?: return false).let(::authorNameTokens)
            } else {
                cleanCandidateAuthors
                    .firstOrNull { authorMatchesExpectedTitles(it, expectedTitles) }
                    ?.let(::authorNameTokens)
                    .orEmpty()
            }

        val candidateTokens = titleCoreTokens(candidateTitle)
        if (candidateTokens.isEmpty()) return false
        val evidenceTokens = authorEvidence.filter { it.length >= 2 }.toSet()
        val candidateCore = candidateTokens.filterNot { it in evidenceTokens }
        if (candidateCore.isEmpty()) return false
        for (expectedTitle in expectedTitles) {
            val expectedCore =
                titleCoreTokens(expectedTitle)
                    .filterNot { it in evidenceTokens }
            if (titlesEquivalent(expectedCore, candidateCore)) return true
        }
        return containsIndexedTitlePhrase(indexedText, candidateCore)
    }

    private fun authorsMatch(
        expected: String,
        candidate: String,
    ): Boolean {
        val expectedTokens = authorSignificantTokens(expected)
        val candidateTokens = authorSignificantTokens(candidate)
        return expectedTokens.isNotEmpty() && expectedTokens == candidateTokens
    }

    private fun authorMatchesExpectedTitles(
        author: String,
        expectedTitles: List<String>,
    ): Boolean {
        val authorTokens = authorSignificantTokens(author)
        if (authorTokens.isEmpty()) return false
        val titleTokens =
            expectedTitles
                .flatMap(::titleCoreTokens)
                .toSet()
        return authorTokens.all { it in titleTokens }
    }

    private fun authorNameTokens(raw: String): List<String> {
        val words = identityWords(raw).filterNot { it in authorNoiseTokens }
        val names = words.filter { it.length > 1 }.toMutableList()
        val initials = words.filter { it.length == 1 }.joinToString("")
        if (initials.length >= 2) names += initials
        return names.distinct()
    }

    private fun authorSignificantTokens(raw: String): Set<String> =
        authorNameTokens(raw)
            .filter { it.length >= 3 }
            .toSet()

    private fun titlesEquivalent(
        expected: List<String>,
        candidate: List<String>,
    ): Boolean {
        if (expected.isEmpty() || candidate.isEmpty()) return false
        if (expected == candidate) return true
        if (expected.sorted() == candidate.sorted()) return true
        val shorter = if (expected.size <= candidate.size) expected else candidate
        val longer = if (expected.size <= candidate.size) candidate else expected
        if (shorter.size >= 2 && longer.take(shorter.size) == shorter) return true
        if (candidate.size >= 3 &&
            expected.size > candidate.size &&
            expected.size - candidate.size <= 2 &&
            candidate.first() == expected.first() &&
            isSubsequence(candidate, expected)
        ) {
            return true
        }
        val expectedWords = expected.toSet()
        val candidateWords = candidate.toSet()
        if (minOf(expectedWords.size, candidateWords.size) >= 5) {
            val shared = expectedWords.intersect(candidateWords).size
            val union = expectedWords.union(candidateWords).size
            if (union > 0 && shared.toDouble() / union.toDouble() >= 0.70) return true
        }
        return false
    }

    private fun isSubsequence(
        needle: List<String>,
        haystack: List<String>,
    ): Boolean {
        var index = 0
        for (token in haystack) {
            if (index < needle.size && needle[index] == token) index++
        }
        return index == needle.size
    }

    private fun containsIndexedTitlePhrase(
        indexedText: String?,
        candidateTokens: List<String>,
    ): Boolean {
        if (indexedText.isNullOrBlank() || candidateTokens.size < 3) return false
        val source = titleCoreTokens(indexedText)
        if (source.size < candidateTokens.size) return false
        return source.windowed(candidateTokens.size).any { it == candidateTokens }
    }

    private fun titleCoreTokens(text: String): List<String> =
        identityWords(text).filter { token ->
            token.length >= 2 &&
                token !in titleStopWords &&
                token !in editionTokens &&
                !ordinalEditionPattern.matches(token) &&
                !(token.all(Char::isDigit) && token.length <= 2)
        }

    private fun identityWords(text: String): List<String> =
        normalizeIdentityText(text)
            .replace("&", " and ")
            .split(Regex("""[^\p{L}\p{N}]+"""))
            .filter { it.isNotBlank() }

    private fun normalizeIdentityText(text: String): String =
        Normalizer
            .normalize(text, Normalizer.Form.NFKD)
            .replace(Regex("""\p{M}+"""), "")
            .lowercase()
            .trim()

    private fun selectCatalogIsbn(
        candidates: List<String>,
        expectedIsbn: String?,
    ): String? {
        val expectedCanonical = canonicalIsbn(expectedIsbn)
        if (expectedCanonical != null) {
            candidates.firstOrNull { canonicalIsbn(it) == expectedCanonical }?.let { return it }
        }
        return candidates.firstOrNull { it.length == 13 } ?: candidates.firstOrNull()
    }

    private fun canonicalIsbn(raw: String?): String? {
        val normalized = raw?.let(BookMetadataExtractor::normalizeIsbn) ?: return null
        if (normalized.length == 13) return normalized
        val body = "978" + normalized.take(9)
        val sum =
            body
                .mapIndexed { index, digit ->
                    digit.digitToInt() * if (index % 2 == 0) 1 else 3
                }.sum()
        val check = (10 - sum % 10) % 10
        return "$body$check"
    }

    private fun Element.dcTexts(localName: String): List<String> {
        val values = mutableListOf<String>()
        val nodes = getElementsByTagName("*")
        for (index in 0 until nodes.length) {
            val node = nodes.item(index)
            if (node.nodeType != Node.ELEMENT_NODE) continue
            if (node.namespaceURI != DC_NAMESPACE && node.nodeName != "dc:$localName") continue
            if (localTagName(node).substringAfter(':') != localName) continue
            node.textContent
                ?.trim()
                ?.takeIf { it.isNotBlank() }
                ?.let(values::add)
        }
        return values
    }

    private fun Node.descendantsByLocalName(localName: String): List<Element> {
        val elements = mutableListOf<Element>()
        val nodes = (this as? Element)?.getElementsByTagName("*") ?: return emptyList()
        for (index in 0 until nodes.length) {
            val element = nodes.item(index) as? Element ?: continue
            if (localTagName(element).equals(localName, ignoreCase = true)) elements += element
        }
        return elements
    }

    private fun newSafeDocumentBuilder() =
        DocumentBuilderFactory
            .newInstance()
            .apply {
                isNamespaceAware = true
                runCatching { setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true) }
                runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
                runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
                runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            }.newDocumentBuilder()

    private fun localTagName(node: Node): String = node.localName ?: node.nodeName.substringAfter(':')

    private const val DC_NAMESPACE = "http://purl.org/dc/terms/"

    private val titleStopWords =
        setOf(
            "a",
            "an",
            "and",
            "as",
            "at",
            "by",
            "for",
            "from",
            "in",
            "of",
            "on",
            "or",
            "the",
            "to",
            "was",
            "with",
        )
    private val editionTokens =
        setOf(
            "book",
            "ed",
            "edition",
            "eighth",
            "eleventh",
            "epub",
            "fifth",
            "first",
            "fourth",
            "kindle",
            "mobi",
            "ninth",
            "part",
            "pdf",
            "second",
            "seventh",
            "sixth",
            "tenth",
            "third",
            "twelfth",
            "vol",
            "volume",
        )
    private val ordinalEditionPattern = Regex("""^\d{1,2}(?:st|nd|rd|th|e|ed)$""")
    private val authorNoiseTokens =
        setOf(
            "al",
            "by",
            "dr",
            "et",
            "facs",
            "fams",
            "frcpath",
            "jr",
            "mbbs",
            "mch",
            "md",
            "mph",
            "ms",
            "phd",
            "prof",
            "professor",
            "sr",
        )

    internal fun cleanCatalogSubjects(rawSubjects: List<String>): List<String> =
        rawSubjects
            .flatMap { raw ->
                val parts = raw.split('/').map { it.trim() }.filter { it.isNotBlank() }
                when {
                    parts.size >= 2 && parts[0].lowercase() in broadBisacContainers -> {
                        val sub = parts[1].takeIf { !it.equals("General", ignoreCase = true) } ?: parts[0]
                        listOf(sub, parts[0])
                    }
                    parts.isNotEmpty() -> listOf(parts.first())
                    else -> emptyList()
                }
            }.mapNotNull(::sanitizeSubjectLabel)
            .distinctBy { it.lowercase() }

    internal fun pickPrimaryShelfCategory(rawSubjects: List<String>): String? = cleanCatalogSubjects(rawSubjects).firstOrNull()

    private fun sanitizeSubjectLabel(raw: String): String? {
        val normalized =
            raw
                .replace('_', ' ')
                .replace(Regex("""\s*\([^)]*\)\s*"""), " ")
                .replace(Regex("""\s+"""), " ")
                .trim()
                .trim(',', ';', '.', ':', '-')
        if (normalized.length < 3 || normalized.length > 60) return null
        val lower = normalized.lowercase()
        if (lower in ignoredCatalogTags) return null
        if (lower.startsWith("nyt:") || lower.startsWith("bisac:") || lower.startsWith("lcsh:")) return null
        if (normalized.all { it.isDigit() || it == '-' || it == ' ' }) return null
        if (lower.contains("reading level") || lower.contains("award") || lower.contains("library of congress")) return null
        val formatted =
            if (normalized == normalized.lowercase() || normalized == normalized.uppercase()) {
                normalized.split(' ').joinToString(" ") { word ->
                    if (word.length <= 2 && word.lowercase() in setOf("of", "and", "in", "to", "for", "&")) {
                        word.lowercase()
                    } else {
                        word.lowercase().replaceFirstChar { ch -> ch.titlecaseChar() }
                    }
                }
            } else {
                normalized
            }
        return formatted.take(80)
    }

    private fun httpGetText(url: String): String? =
        runCatching {
            val connection =
                (URL(url).openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 6_000
                    readTimeout = 8_000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", USER_AGENT)
                    setRequestProperty(
                        "Accept",
                        "application/json, application/atom+xml, application/xml;q=0.9, */*;q=0.8",
                    )
                }
            try {
                if (connection.responseCode !in 200..299) return@runCatching null
                connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } finally {
                connection.disconnect()
            }
        }.getOrNull()
}

internal object MiniJson {
    fun parseObject(json: String): Map<String, Any?>? = obj(parseValue(json))

    fun obj(value: Any?): Map<String, Any?>? =
        @Suppress("UNCHECKED_CAST")
        (value as? Map<String, Any?>)

    fun list(value: Any?): List<Any?> =
        @Suppress("UNCHECKED_CAST")
        (value as? List<Any?>).orEmpty()

    fun stringList(value: Any?): List<String> = list(value).mapNotNull { it as? String }.filter { it.isNotBlank() }

    private fun parseValue(json: String): Any? =
        runCatching {
            Parser(json).parseRoot()
        }.getOrNull()

    private class Parser(
        private val src: String,
    ) {
        private var pos = 0

        fun parseRoot(): Any? {
            skipWhitespace()
            return if (pos < src.length) readValue() else null
        }

        private fun readValue(): Any? {
            skipWhitespace()
            if (pos >= src.length) return null
            return when (src[pos]) {
                '{' -> readObject()
                '[' -> readArray()
                '"' -> readString()
                't', 'f' -> readBoolean()
                'n' -> readNull()
                else -> readNumber()
            }
        }

        private fun readObject(): Map<String, Any?> {
            pos++ // '{'
            val map = linkedMapOf<String, Any?>()
            skipWhitespace()
            if (pos < src.length && src[pos] == '}') {
                pos++
                return map
            }
            while (pos < src.length) {
                skipWhitespace()
                val key = readString()
                skipWhitespace()
                if (pos < src.length && src[pos] == ':') pos++
                map[key] = readValue()
                skipWhitespace()
                if (pos < src.length && src[pos] == ',') {
                    pos++
                } else {
                    if (pos < src.length && src[pos] == '}') pos++
                    break
                }
            }
            return map
        }

        private fun readArray(): List<Any?> {
            pos++ // '['
            val list = mutableListOf<Any?>()
            skipWhitespace()
            if (pos < src.length && src[pos] == ']') {
                pos++
                return list
            }
            while (pos < src.length) {
                list += readValue()
                skipWhitespace()
                if (pos < src.length && src[pos] == ',') {
                    pos++
                } else {
                    if (pos < src.length && src[pos] == ']') pos++
                    break
                }
            }
            return list
        }

        private fun readString(): String {
            if (pos >= src.length || src[pos] != '"') return ""
            pos++
            val sb = StringBuilder()
            while (pos < src.length) {
                val c = src[pos++]
                if (c == '"') return sb.toString()
                if (c == '\\' && pos < src.length) {
                    val esc = src[pos++]
                    when (esc) {
                        '"', '\\', '/' -> sb.append(esc)
                        'b' -> sb.append('\b')
                        'f' -> sb.append('\u000C')
                        'n' -> sb.append('\n')
                        'r' -> sb.append('\r')
                        't' -> sb.append('\t')
                        'u' -> {
                            if (pos + 4 <= src.length) {
                                val hex = src.substring(pos, pos + 4).toIntOrNull(16)
                                if (hex != null) sb.append(hex.toChar())
                                pos += 4
                            }
                        }
                        else -> sb.append(esc)
                    }
                } else {
                    sb.append(c)
                }
            }
            return sb.toString()
        }

        private fun readBoolean(): Boolean =
            if (src.startsWith("true", pos)) {
                pos += 4
                true
            } else {
                pos += 5
                false
            }

        private fun readNull(): Any? {
            if (src.startsWith("null", pos)) pos += 4
            return null
        }

        private fun readNumber(): Number? {
            val start = pos
            while (pos < src.length && src[pos] !in charArrayOf(',', '}', ']', ' ', '\t', '\r', '\n')) {
                pos++
            }
            val token = src.substring(start, pos)
            return token.toLongOrNull() ?: token.toDoubleOrNull()
        }

        private fun skipWhitespace() {
            while (pos < src.length && src[pos].isWhitespace()) pos++
        }
    }
}
