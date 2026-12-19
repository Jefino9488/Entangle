package dev.entangle.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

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
    ): CatalogLookupResult? =
        withContext(Dispatchers.IO) {
            val extracted = BookMetadataExtractor.extractFromFile(localFile, mediaType, title)
            val authors =
                buildList {
                    discoverHint
                        ?.author
                        ?.trim()
                        ?.takeIf { it.isNotBlank() }
                        ?.let(::add)
                    extracted.authors.forEach { if (it !in this) add(it) }
                }
            val isbn = discoverHint?.isbn?.let(BookMetadataExtractor::normalizeIsbn) ?: extracted.isbn
            val searchTitle = extracted.title.ifBlank { BookMetadataExtractor.cleanSearchTitle(title) }

            val localHintSubjects =
                buildList {
                    discoverHint
                        ?.category
                        ?.trim()
                        ?.takeIf { it.isNotBlank() }
                        ?.let(::add)
                    discoverHint?.subjects?.forEach(::add)
                    extracted.subjects.forEach(::add)
                }
            val cleanedLocal = cleanCatalogSubjects(localHintSubjects)
            val localPrimary = pickPrimaryShelfCategory(localHintSubjects)
            if (localPrimary != null) {
                return@withContext CatalogLookupResult(
                    author = authors.firstOrNull(),
                    primaryCategory = localPrimary,
                    subjects = cleanedLocal,
                    isbn = isbn,
                    source = if (discoverHint != null) "discover" else "epub_opf",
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

            lookupGoogleBooks(searchTitle, authors, isbn, fetcher)?.let { gb ->
                if (gb.primaryCategory != null) {
                    return@withContext gb.copy(
                        author = gb.author ?: authors.firstOrNull(),
                        isbn = gb.isbn ?: isbn,
                    )
                }
            }

            lookupOpenLibrary(searchTitle, authors, isbn, fetcher)?.let { ol ->
                if (ol.primaryCategory != null) {
                    return@withContext ol.copy(
                        author = ol.author ?: authors.firstOrNull(),
                        isbn = ol.isbn ?: isbn,
                    )
                }
            }

            lookupAppleBooks(searchTitle, authors, isbn, fetcher)?.let { ab ->
                if (ab.primaryCategory != null || ab.author != null) {
                    return@withContext ab.copy(
                        author = ab.author ?: authors.firstOrNull(),
                        isbn = ab.isbn ?: isbn,
                    )
                }
            }

            lookupOpenLibrary(searchTitle, authors, isbn, fetcher)?.let { ol ->
                if (ol.author != null || ol.isbn != null) {
                    return@withContext ol.copy(
                        author = ol.author ?: authors.firstOrNull(),
                        isbn = ol.isbn ?: isbn,
                    )
                }
            }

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
        title: String,
        authors: List<String>,
        isbn: String?,
        fetcher: (String) -> String?,
    ): CatalogLookupResult? {
        val queries =
            buildList {
                if (!isbn.isNullOrBlank()) add("isbn:$isbn")
                val cleanedTitle = BookMetadataExtractor.cleanSearchTitle(title)
                if (cleanedTitle.isNotBlank()) {
                    val primaryAuthor = authors.firstOrNull()?.trim().orEmpty()
                    val shortTitle = stripSubtitle(cleanedTitle)
                    if (primaryAuthor.isNotBlank()) {
                        add("intitle:\"$cleanedTitle\" inauthor:\"$primaryAuthor\"")
                        if (shortTitle.isNotBlank() && shortTitle != cleanedTitle) {
                            add("$shortTitle $primaryAuthor")
                        }
                    }
                    add(cleanedTitle)
                    if (shortTitle.isNotBlank() && shortTitle != cleanedTitle) {
                        add(shortTitle)
                    }
                }
            }
        for (query in queries) {
            val encoded = URLEncoder.encode(query, Charsets.UTF_8.name())
            val url =
                "https://www.googleapis.com/books/v1/volumes?q=$encoded&maxResults=4&fields=items(volumeInfo(title,authors,categories,industryIdentifiers))"
            val body = fetcher(url) ?: continue
            val parsed = parseGoogleBooksJson(body) ?: continue
            if (parsed.primaryCategory != null) return parsed
        }
        return null
    }

    internal fun lookupOpenLibrary(
        title: String,
        authors: List<String>,
        isbn: String?,
        fetcher: (String) -> String?,
    ): CatalogLookupResult? {
        if (!isbn.isNullOrBlank()) {
            val editionBody = fetcher("https://openlibrary.org/isbn/$isbn.json")
            if (editionBody != null) {
                val (workKeys, editionSubjects) = parseOpenLibraryEditionWorkRefs(editionBody)
                val allSubjects = editionSubjects.toMutableList()
                for (workKey in workKeys.take(1)) {
                    val path = if (workKey.startsWith("/")) workKey else "/works/$workKey"
                    fetcher("https://openlibrary.org$path.json")?.let { workBody ->
                        allSubjects += parseOpenLibraryWorkSubjects(workBody)
                    }
                }
                val cleaned = cleanCatalogSubjects(allSubjects)
                val primary = pickPrimaryShelfCategory(allSubjects)
                if (primary != null) {
                    return CatalogLookupResult(
                        author = authors.firstOrNull(),
                        primaryCategory = primary,
                        subjects = cleaned,
                        isbn = isbn,
                        source = "open_library",
                    )
                }
            }
        }

        val cleanedTitle = BookMetadataExtractor.cleanSearchTitle(title)
        if (cleanedTitle.isBlank()) return null
        val shortTitle = stripSubtitle(cleanedTitle)
        val primaryAuthor = authors.firstOrNull()?.trim()?.takeIf { it.isNotBlank() }
        val attempts =
            buildList {
                if (primaryAuthor != null) {
                    add(cleanedTitle to primaryAuthor)
                    if (shortTitle.isNotBlank() && shortTitle != cleanedTitle) {
                        add(shortTitle to primaryAuthor)
                    }
                }
                add(cleanedTitle to null)
                if (shortTitle.isNotBlank() && shortTitle != cleanedTitle) {
                    add(shortTitle to null)
                }
            }.distinct()
        var fallback: CatalogLookupResult? = null
        for ((candidateTitle, candidateAuthor) in attempts) {
            val params =
                buildList {
                    add("title=${URLEncoder.encode(candidateTitle, Charsets.UTF_8.name())}")
                    if (candidateAuthor != null) {
                        add("author=${URLEncoder.encode(candidateAuthor, Charsets.UTF_8.name())}")
                    }
                    add("fields=title,author_name,subject,isbn")
                    add("limit=4")
                }
            val body = fetcher("https://openlibrary.org/search.json?${params.joinToString("&")}") ?: continue
            val parsed = parseOpenLibrarySearchJson(body) ?: continue
            if (parsed.primaryCategory != null) return parsed
            if (fallback == null) fallback = parsed
        }
        return fallback
    }

    internal fun lookupAppleBooks(
        title: String,
        authors: List<String>,
        isbn: String?,
        fetcher: (String) -> String?,
    ): CatalogLookupResult? {
        if (!isbn.isNullOrBlank()) {
            fetcher("https://itunes.apple.com/lookup?isbn=${URLEncoder.encode(isbn, Charsets.UTF_8.name())}")?.let { body ->
                val parsed = parseAppleBooksJson(body, expectedTitle = title, expectedIsbn = isbn)
                if (parsed?.primaryCategory != null) return parsed
            }
        }
        val cleanedTitle = BookMetadataExtractor.cleanSearchTitle(title)
        if (cleanedTitle.isBlank()) return null
        val shortTitle = stripSubtitle(cleanedTitle)
        val primaryAuthor = authors.firstOrNull()?.trim().orEmpty()
        val terms =
            buildList {
                if (primaryAuthor.isNotBlank()) {
                    add("$shortTitle $primaryAuthor")
                    if (shortTitle != cleanedTitle) add("$cleanedTitle $primaryAuthor")
                }
                add(shortTitle)
                if (shortTitle != cleanedTitle) add(cleanedTitle)
            }.distinct()
        var fallback: CatalogLookupResult? = null
        for (term in terms) {
            val encoded = URLEncoder.encode(term, Charsets.UTF_8.name())
            val body = fetcher("https://itunes.apple.com/search?term=$encoded&media=ebook&limit=5") ?: continue
            val parsed = parseAppleBooksJson(body, expectedTitle = shortTitle, expectedIsbn = isbn) ?: continue
            if (parsed.primaryCategory != null) return parsed
            if (fallback == null) fallback = parsed
        }
        return fallback
    }

    private fun stripSubtitle(title: String): String {
        val beforeColon = title.substringBefore(':').trim()
        val beforeDash = beforeColon.substringBefore(" - ").trim()
        return if (beforeDash.length >= 3) beforeDash else beforeColon
    }

    internal fun parseGoogleBooksJson(json: String): CatalogLookupResult? {
        val root = MiniJson.parseObject(json) ?: return null
        val items = MiniJson.list(root["items"])
        var fallbackAuthor: String? = null
        var fallbackIsbn: String? = null
        for (itemAny in items) {
            val item = MiniJson.obj(itemAny) ?: continue
            val volumeInfo = MiniJson.obj(item["volumeInfo"]) ?: continue
            val authors = MiniJson.stringList(volumeInfo["authors"])
            if (fallbackAuthor == null) fallbackAuthor = authors.firstOrNull()
            val identifiers = MiniJson.list(volumeInfo["industryIdentifiers"])
            val isbn =
                identifiers
                    .mapNotNull { MiniJson.obj(it)?.get("identifier")?.toString() }
                    .firstNotNullOfOrNull(BookMetadataExtractor::normalizeIsbn)
            if (fallbackIsbn == null) fallbackIsbn = isbn
            val categories = MiniJson.stringList(volumeInfo["categories"])
            val cleaned = cleanCatalogSubjects(categories)
            val primary = pickPrimaryShelfCategory(categories)
            if (primary != null) {
                return CatalogLookupResult(
                    author = authors.firstOrNull() ?: fallbackAuthor,
                    primaryCategory = primary,
                    subjects = cleaned,
                    isbn = isbn ?: fallbackIsbn,
                    source = "google_books",
                )
            }
        }
        return if (fallbackAuthor != null || fallbackIsbn != null) {
            CatalogLookupResult(
                author = fallbackAuthor,
                primaryCategory = null,
                subjects = emptyList(),
                isbn = fallbackIsbn,
                source = "google_books",
            )
        } else {
            null
        }
    }

    internal fun parseAppleBooksJson(
        json: String,
        expectedTitle: String,
        expectedIsbn: String? = null,
    ): CatalogLookupResult? {
        val root = MiniJson.parseObject(json) ?: return null
        val results = MiniJson.list(root["results"])
        val titleTokens =
            expectedTitle
                .lowercase()
                .split(Regex("""\W+"""))
                .filter { it.length >= 3 }
                .toSet()
        var fallbackAuthor: String? = null
        for (entryAny in results) {
            val item = MiniJson.obj(entryAny) ?: continue
            val kind = item["kind"]?.toString().orEmpty()
            if (kind.isNotBlank() && !kind.equals("ebook", ignoreCase = true)) continue
            val candidateTitle = item["trackName"]?.toString().orEmpty()
            if (titleTokens.isNotEmpty() && candidateTitle.isNotBlank()) {
                val candidateLower = candidateTitle.lowercase()
                if (titleTokens.none { it in candidateLower }) continue
            }
            val author = item["artistName"]?.toString()?.trim()?.takeIf { it.isNotBlank() }
            if (fallbackAuthor == null) fallbackAuthor = author
            val genres = MiniJson.stringList(item["genres"])
            val cleaned = cleanCatalogSubjects(genres)
            val primary = pickPrimaryShelfCategory(genres)
            if (primary != null) {
                return CatalogLookupResult(
                    author = author ?: fallbackAuthor,
                    primaryCategory = primary,
                    subjects = cleaned,
                    isbn = expectedIsbn,
                    source = "apple_books",
                )
            }
        }
        return fallbackAuthor?.let { author ->
            CatalogLookupResult(
                author = author,
                primaryCategory = null,
                subjects = emptyList(),
                isbn = expectedIsbn,
                source = "apple_books",
            )
        }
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

    internal fun parseOpenLibrarySearchJson(json: String): CatalogLookupResult? {
        val root = MiniJson.parseObject(json) ?: return null
        val docs = MiniJson.list(root["docs"])
        var fallbackAuthor: String? = null
        var fallbackIsbn: String? = null
        for (docAny in docs) {
            val doc = MiniJson.obj(docAny) ?: continue
            val authors = MiniJson.stringList(doc["author_name"])
            if (fallbackAuthor == null) fallbackAuthor = authors.firstOrNull()
            val isbn =
                MiniJson
                    .stringList(doc["isbn"])
                    .firstNotNullOfOrNull(BookMetadataExtractor::normalizeIsbn)
            if (fallbackIsbn == null) fallbackIsbn = isbn
            val subjects = MiniJson.stringList(doc["subject"])
            val cleaned = cleanCatalogSubjects(subjects)
            val primary = pickPrimaryShelfCategory(subjects)
            if (primary != null) {
                return CatalogLookupResult(
                    author = authors.firstOrNull() ?: fallbackAuthor,
                    primaryCategory = primary,
                    subjects = cleaned,
                    isbn = isbn ?: fallbackIsbn,
                    source = "open_library",
                )
            }
        }
        return if (fallbackAuthor != null || fallbackIsbn != null) {
            CatalogLookupResult(
                author = fallbackAuthor,
                primaryCategory = null,
                subjects = emptyList(),
                isbn = fallbackIsbn,
                source = "open_library",
            )
        } else {
            null
        }
    }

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
                    setRequestProperty("Accept", "application/json")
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
