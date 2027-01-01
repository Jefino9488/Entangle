package dev.entangle.app.features.discover

import android.text.Html
import android.util.Xml
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.w3c.dom.Element
import org.xml.sax.InputSource
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.xml.parsers.DocumentBuilderFactory

internal data class RemoteChapter(
    val id: String,
    val title: String,
    val url: String,
    val number: String = "",
    val dateOfRelease: String = "",
)

internal data class NovelReview(
    val username: String,
    val body: String,
    val date: String = "",
    val rating: Float? = null,
    val avatarUrl: String? = null,
    val containsSpoilers: Boolean = false,
)

internal data class NovelDetails(
    val novelId: String,
    val description: String,
    val chapters: List<RemoteChapter>,
    val author: String = "",
    val coverUrl: String? = null,
    val status: String = "",
    val rating: Float? = null,
    val ratingCount: Int = 0,
    val views: Int? = null,
    val tags: List<String> = emptyList(),
    val reviewsKey: String = "",
)

internal data class MangaPage(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
)

private const val USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
private val HTML_MIME_SET = setOf("text/html", "application/xhtml+xml")
private const val GUTENBERG_BASE = "https://www.gutenberg.org"

internal suspend fun fetchCataloguePage(request: CatalogueRequest): CataloguePage =
    when (request.provider) {
        ArchiveCatalogue.InternetArchive -> archiveBooks(request)
        ArchiveCatalogue.Gutenberg -> fetchGutenbergCatalogue(request)
        ArchiveCatalogue.OpenLibrary -> fetchOpenLibraryCatalogue(request)
        ArchiveCatalogue.Arxiv -> fetchArxivCatalogue(request)
        ArchiveCatalogue.ZLibrary -> CataloguePage(emptyList(), false)
    }

internal suspend fun downloadMangaChaptersAsCbz(
    cacheDir: File,
    title: String,
    chapters: List<RemoteChapter>,
    fetchPages: suspend (RemoteChapter) -> List<MangaPage>,
    defaultCookies: String? = null,
    onProgress: (String) -> Unit,
): File =
    withContext(Dispatchers.IO) {
        require(chapters.isNotEmpty()) { "Select at least one chapter to download." }
        val target = File(cacheDir, "${sanitizeFileStem(title)}_${UUID.randomUUID()}.cbz")
        ZipOutputStream(FileOutputStream(target).buffered()).use { zip ->
            chapters.forEachIndexed { chIndex, chapter ->
                onProgress("Fetching chapter ${chIndex + 1} of ${chapters.size}…")
                val pages = fetchPages(chapter)
                require(pages.isNotEmpty()) { "No pages found for ${chapter.title}" }
                pages.forEachIndexed { pageIdx, page ->
                    val ext =
                        page.url
                            .substringBefore('?')
                            .substringAfterLast('.', "jpg")
                            .lowercase()
                            .takeIf { it in setOf("jpg", "jpeg", "png", "webp", "gif") }
                            ?: "jpg"
                    onProgress("Ch. ${chIndex + 1}/${chapters.size} · Page ${pageIdx + 1}/${pages.size}")
                    val headers =
                        buildMap {
                            putAll(page.headers)
                            if (!defaultCookies.isNullOrBlank() && !containsKey("Cookie")) {
                                put("Cookie", defaultCookies)
                            }
                        }
                    val bytes = readHttpBytes(page.url, headers = headers)
                    val entryName = "ch%04d_p%04d.%s".format(chIndex + 1, pageIdx + 1, ext)
                    zip.putNextEntry(ZipEntry(entryName))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
        }
        target
    }

internal suspend fun downloadNovelChaptersAsHtml(
    cacheDir: File,
    title: String,
    author: String,
    chapters: List<RemoteChapter>,
    fetchChapter: suspend (RemoteChapter) -> String,
    onProgress: (String) -> Unit,
    coverUrl: String? = null,
    coverHeaders: Map<String, String> = emptyMap(),
): File =
    withContext(Dispatchers.IO) {
        require(chapters.isNotEmpty()) { "Select at least one chapter to download." }
        val target = File(cacheDir, "${sanitizeFileStem(title)}_${UUID.randomUUID()}.html")
        val tocBuilder = StringBuilder()
        val bodyBuilder = StringBuilder()
        chapters.forEachIndexed { idx, chapter ->
            onProgress("Downloading ${idx + 1} / ${chapters.size}: ${chapter.title}")
            val content = sanitizeNovelChapterBody(fetchChapter(chapter))
            val anchor = "ch-$idx"
            tocBuilder.append("""<li><a href="#$anchor">${escapeHtml(chapter.title)}</a></li>""")
            bodyBuilder.append("""<section id="$anchor"><h2>${escapeHtml(chapter.title)}</h2>$content</section><hr/>""")
        }
        val coverImg =
            coverUrl
                ?.takeIf { it.startsWith("https://") || it.startsWith("http://") }
                ?.let { url ->
                    runCatching {
                        val bytes = readHttpBytes(url, headers = coverHeaders)
                        if (bytes.size in 1..1_500_000) {
                            val mime =
                                when {
                                    bytes.size > 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "image/jpeg"
                                    bytes.size > 8 && bytes[0] == 0x89.toByte() -> "image/png"
                                    bytes.size > 12 && String(bytes.copyOfRange(0, 4)) == "RIFF" -> "image/webp"
                                    else -> "image/jpeg"
                                }
                            val b64 =
                                java.util.Base64
                                    .getEncoder()
                                    .encodeToString(bytes)
                            """<img class="cover" alt="Cover of ${escapeHtml(title)}" src="data:$mime;base64,$b64"/>"""
                        } else {
                            ""
                        }
                    }.getOrDefault("")
                }.orEmpty()
        val doc =
            """
            <!DOCTYPE html>
            <html lang="en">
            <head>
            <meta charset="utf-8"/>
            <meta name="author" content="${escapeHtml(author)}"/>
            <title>${escapeHtml(title)}</title>
            <style>
            h1 { margin-bottom: 0.25em; }
            .byline { opacity: 0.7; margin-bottom: 1.5em; }
            .toc { margin-bottom: 2em; padding-left: 1.2em; }
            section { margin-bottom: 2.5em; }
            hr { border: none; border-top: 1px solid rgba(128,128,128,0.25); margin: 2em 0; }
            img.cover { display: block; margin: 0 auto 1.5em auto; max-width: 55%; border-radius: 6px; }
            </style>
            </head>
            <body>
            $coverImg
            <h1>${escapeHtml(title)}</h1>
            <div class="byline">${escapeHtml(author.ifBlank { "Web Novel" })} · ${chapters.size} chapters</div>
            <details><summary>Table of Contents (${chapters.size})</summary><ol class="toc">$tocBuilder</ol></details>
            <hr/>
            $bodyBuilder
            </body>
            </html>
            """.trimIndent()
        target.writeText(doc, Charsets.UTF_8)
        target
    }

internal fun sanitizeNovelChapterBody(body: String): String =
    body
        .replace(Regex("""<(?:script|style|iframe|object|embed|form)\b[^>]*/>""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""<script\b[^>]*>.*?</script\s*>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), "")
        .replace(Regex("""<style\b[^>]*>.*?</style\s*>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), "")
        .replace(
            Regex("""<(iframe|object|embed|form)\b[^>]*>.*?</\1\s*>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)),
            "",
        ).replace(Regex("""\son\w+\s*=\s*("[^"]*"|'[^']*'|[^\s>]+)""", RegexOption.IGNORE_CASE), "")
        .replace(Regex("""(href|src)\s*=\s*(["'])\s*(?:javascript|vbscript):[^"']*\2""", RegexOption.IGNORE_CASE), """$1="#"""")
        .trim()

internal suspend fun loadOpenLibraryFiles(book: CatalogueBook): List<CatalogueFile> =
    withContext(Dispatchers.IO) {
        val collected = mutableListOf<CatalogueFile>()
        for (iaId in book.iaIdentifiers.take(5)) {
            runCatching { archiveFilesForId(iaId, book.title) }.getOrNull()?.let { files ->
                collected += files
            }
            if (collected.any { it.filename.endsWith(".epub", ignoreCase = true) }) break
        }
        collected
            .filterNot { it.filename.contains("_lcp", ignoreCase = true) }
            .distinctBy { it.url }
            .sortedBy { f ->
                when {
                    f.filename.endsWith(".epub", ignoreCase = true) -> 0
                    f.filename.endsWith(".pdf", ignoreCase = true) -> 1
                    else -> 2
                }
            }
    }

internal fun hasExpectedFileMagic(
    header: ByteArray,
    length: Int,
    extension: String,
): Boolean {
    if (length <= 0) return false
    return when (extension.lowercase()) {
        "epub", "cbz", "zip" ->
            length >= 2 && header[0] == 'P'.code.toByte() && header[1] == 'K'.code.toByte()
        "pdf" ->
            length >= 4 &&
                header[0] == '%'.code.toByte() &&
                header[1] == 'P'.code.toByte() &&
                header[2] == 'D'.code.toByte() &&
                header[3] == 'F'.code.toByte()
        else -> true
    }
}

internal fun hasPdfEncryptDictionary(file: File): Boolean =
    runCatching {
        if (!file.isFile || file.length() < 32L) return@runCatching false
        RandomAccessFile(file, "r").use { raf ->
            val window = minOf(raf.length(), 16_384L).toInt()
            raf.seek(raf.length() - window)
            val tail = ByteArray(window)
            raf.readFully(tail)
            val text = String(tail, Charsets.ISO_8859_1)
            Regex("""/Encrypt\s+\d+\s+\d+\s+R""").containsMatchIn(text) || text.contains("/Encrypt<<")
        }
    }.getOrDefault(false)

internal suspend fun downloadDirectFileToTemp(
    cacheDir: File,
    url: String,
    filename: String,
    cookies: String? = null,
    userAgent: String? = null,
    referer: String? = null,
    onProgress: (Int?) -> Unit = {},
): File =
    withContext(Dispatchers.IO) {
        val safeName = if (usableFilename(filename)) filename else "EntangleBook_${UUID.randomUUID()}.epub"
        val ext = safeName.substringAfterLast('.', "bin").lowercase()
        val dest = File(cacheDir, "${UUID.randomUUID()}_$safeName")
        var currentUrl = url
        var redirects = 0
        while (redirects < 8) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection)
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 15000
                conn.readTimeout = 30000
                conn.setRequestProperty("User-Agent", userAgent ?: USER_AGENT)
                if (!cookies.isNullOrBlank()) conn.setRequestProperty("Cookie", cookies)
                if (!referer.isNullOrBlank()) conn.setRequestProperty("Referer", referer)
                val code = conn.responseCode
                if (code in 300..399) {
                    val location = conn.getHeaderField("Location") ?: throw IOException("Redirect without Location")
                    currentUrl = URL(URL(currentUrl), location).toString()
                    redirects++
                    continue
                }
                if (code !in 200..299) throw IOException("HTTP error $code")
                val contentType =
                    conn.contentType
                        ?.substringBefore(';')
                        ?.trim()
                        ?.lowercase()
                if (contentType in HTML_MIME_SET && ext !in setOf("html", "htm", "xhtml")) {
                    throw IOException(WEB_PAGE_MESSAGE)
                }
                val total = conn.contentLengthLong
                BufferedInputStream(conn.inputStream).use { input ->
                    val header = ByteArray(1024)
                    val firstCount = input.read(header)
                    if (firstCount <= 0) throw IOException("Downloaded file was empty")
                    if (ext !in setOf("html", "htm", "xhtml") && beginsWithWebPage(header.copyOf(firstCount).inputStream())) {
                        throw IOException(WEB_PAGE_MESSAGE)
                    }
                    if (!hasExpectedFileMagic(header, firstCount, ext)) {
                        throw IOException("The downloaded file is not a valid ${ext.uppercase()} document.")
                    }
                    FileOutputStream(dest).buffered().use { out ->
                        out.write(header, 0, firstCount)
                        var received = firstCount.toLong()
                        val buf = ByteArray(16384)
                        while (true) {
                            val read = input.read(buf)
                            if (read < 0) break
                            out.write(buf, 0, read)
                            received += read
                            if (total > 0) {
                                onProgress(((received * 100) / total).toInt().coerceIn(0, 100))
                            }
                        }
                    }
                }
                if (ext == "pdf" && hasPdfEncryptDictionary(dest)) {
                    dest.delete()
                    throw IOException("This edition is password- or lender-protected and cannot be opened offline.")
                }
                return@withContext dest
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("Too many redirects")
    }

internal suspend fun fetchGutenbergCatalogue(request: CatalogueRequest): CataloguePage =
    withContext(Dispatchers.IO) {
        val q = request.query.trim()
        val url =
            if (q.isNotEmpty()) {
                "$GUTENBERG_BASE/ebooks/search.opds/?query=${URLEncoder.encode(q, "UTF-8")}"
            } else {
                val startIdx = (request.page - 1).coerceAtLeast(0) * 25 + 1
                if (request.page > 1) {
                    "$GUTENBERG_BASE/ebooks/search.opds/?sort_order=downloads&start_index=$startIdx"
                } else {
                    "$GUTENBERG_BASE/ebooks/search.opds/?sort_order=downloads"
                }
            }
        val xml = readHttpText(url)
        val books = parseGutenbergOpdsSearch(xml)
        CataloguePage(books, books.size >= 20)
    }

internal fun parseGutenbergOpdsSearch(xml: String): List<CatalogueBook> {
    val doc = parseSafeXml(xml) ?: return emptyList()
    val entries = doc.getElementsByTagName("entry")
    return buildList {
        for (i in 0 until entries.length) {
            val entry = entries.item(i) as? Element ?: continue
            val title =
                entry
                    .getElementsByTagName("title")
                    .item(0)
                    ?.textContent
                    ?.trim()
                    .orEmpty()
            val author =
                entry
                    .getElementsByTagName("name")
                    .item(0)
                    ?.textContent
                    ?.trim()
                    .orEmpty()
            var opdsPath = ""
            val links = entry.getElementsByTagName("link")
            for (j in 0 until links.length) {
                val link = links.item(j) as? Element ?: continue
                val rel = link.getAttribute("rel")
                val href = link.getAttribute("href")
                if (rel == "subsection" && href.endsWith(".opds")) {
                    opdsPath = href
                    break
                }
            }
            val id = Regex("""/ebooks/(\d+)\.opds""").find(opdsPath)?.groupValues?.get(1)
            if (!id.isNullOrBlank() && title.isNotBlank()) {
                val coverUrl = "$GUTENBERG_BASE/cache/epub/$id/pg$id.cover.medium.jpg"
                val stem = sanitizeFileStem(title)
                add(
                    CatalogueBook(
                        title = title,
                        author = formatGutenbergAuthor(author),
                        cover = coverUrl,
                        url = "$GUTENBERG_BASE/ebooks/$id.opds",
                        metadata = "Project Gutenberg · Public Domain EPUB",
                        kind = "book",
                        providerId = id,
                        directFile =
                            CatalogueFile(
                                url = "$GUTENBERG_BASE/ebooks/$id.epub3.images",
                                filename = "$stem.epub",
                                label = "Download EPUB3 (with images)",
                            ),
                    ),
                )
            }
        }
    }
}

internal suspend fun loadGutenbergFiles(opdsUrl: String): List<CatalogueFile> =
    withContext(Dispatchers.IO) {
        val doc = parseSafeXml(readHttpText(opdsUrl)) ?: return@withContext emptyList()
        val title =
            doc
                .getElementsByTagName("title")
                .item(0)
                ?.textContent
                ?.trim()
                ?.substringBefore(" by ")
                ?.trim()
                .orEmpty()
        val links = mutableListOf<Triple<Int, String, String>>()
        val linkNodes = doc.getElementsByTagName("link")
        for (i in 0 until linkNodes.length) {
            val link = linkNodes.item(i) as? Element ?: continue
            val type = link.getAttribute("type")
            val href = link.getAttribute("href")
            val label = link.getAttribute("title")
            if (type == "application/epub+zip" && href.isNotBlank()) {
                val quality =
                    when {
                        ".epub3." in href -> 0
                        href.endsWith(".images") -> 1
                        else -> 2
                    }
                val fullUrl = fixAbsoluteUrl(GUTENBERG_BASE, href) ?: href
                links += Triple(quality, fullUrl, label.ifBlank { "Download EPUB" })
            }
        }
        val stem = sanitizeFileStem(title.ifBlank { "gutenberg_book" })
        links
            .sortedBy { it.first }
            .distinctBy { it.second }
            .map { (_, url, label) -> CatalogueFile(url, "$stem.epub", label) }
    }

private suspend fun fetchOpenLibraryCatalogue(request: CatalogueRequest): CataloguePage =
    withContext(Dispatchers.IO) {
        val q = request.query.trim().ifBlank { "subject:fiction" }
        val url =
            "https://openlibrary.org/search.json"
                .toUri()
                .buildUpon()
                .appendQueryParameter("q", q)
                .appendQueryParameter("has_fulltext", "true")
                .appendQueryParameter("limit", "24")
                .appendQueryParameter("page", request.page.toString())
                .build()
                .toString()
        val json = JSONObject(readHttpText(url))
        val docs = json.optJSONArray("docs") ?: return@withContext CataloguePage(emptyList(), false)
        val books =
            buildList {
                for (i in 0 until docs.length()) {
                    val row = docs.getJSONObject(i)
                    val iaArr = row.optJSONArray("ia") ?: continue
                    val iaIds = (0 until iaArr.length()).mapNotNull { idx -> iaArr.optString(idx).takeIf { it.isNotBlank() } }
                    if (iaIds.isEmpty()) continue
                    val title = row.optString("title").trim()
                    if (title.isEmpty()) continue
                    val key = row.optString("key")
                    val authorsArr = row.optJSONArray("author_name")
                    val author =
                        authorsArr?.let { (0 until it.length()).joinToString(", ") { idx -> authorsArr.optString(idx) } }.orEmpty()
                    val coverId = row.optInt("cover_i", 0)
                    val cover = if (coverId > 0) "https://covers.openlibrary.org/b/id/$coverId-M.jpg" else null
                    val year =
                        row
                            .optInt("first_publish_year", 0)
                            .takeIf { it > 0 }
                            ?.toString()
                            .orEmpty()
                    add(
                        CatalogueBook(
                            title = title,
                            author = author,
                            cover = cover,
                            url = "https://openlibrary.org$key",
                            metadata = listOf(year, "Readable Archive").filter { it.isNotBlank() }.joinToString(" · "),
                            kind = "book",
                            iaIdentifiers = iaIds,
                        ),
                    )
                }
            }
        val numFound = json.optInt("numFound", 0)
        val start = json.optInt("start", 0)
        CataloguePage(books, start + docs.length() < numFound)
    }

private suspend fun fetchArxivCatalogue(request: CatalogueRequest): CataloguePage =
    withContext(Dispatchers.IO) {
        val q = request.query.trim().ifBlank { "cat:cs.AI OR cat:q-bio" }
        val start = ((request.page - 1).coerceAtLeast(0)) * 20
        val searchQuery = if (q.contains(":")) q else "all:$q"
        val url =
            "https://export.arxiv.org/api/query"
                .toUri()
                .buildUpon()
                .appendQueryParameter("search_query", searchQuery)
                .appendQueryParameter("start", start.toString())
                .appendQueryParameter("max_results", "20")
                .build()
                .toString()
        val xml = readHttpText(url)
        val books = parseArxivAtom(xml)
        CataloguePage(books, books.size >= 20)
    }

private fun parseArxivAtom(xml: String): List<CatalogueBook> {
    val parser = Xml.newPullParser()
    parser.setInput(StringReader(xml))
    val items = mutableListOf<CatalogueBook>()
    var inEntry = false
    var currentTag = ""
    var title = ""
    var entryId = ""
    var published = ""
    val authors = mutableListOf<String>()
    var event = parser.eventType
    while (event != XmlPullParser.END_DOCUMENT) {
        when (event) {
            XmlPullParser.START_TAG -> {
                currentTag = parser.name
                if (currentTag == "entry") {
                    inEntry = true
                    title = ""
                    entryId = ""
                    published = ""
                    authors.clear()
                }
            }
            XmlPullParser.TEXT -> {
                if (inEntry) {
                    when (currentTag) {
                        "title" -> title += parser.text
                        "id" -> entryId += parser.text
                        "name" -> authors += parser.text.trim()
                        "published" -> published += parser.text.take(10)
                    }
                }
            }
            XmlPullParser.END_TAG -> {
                if (parser.name == "entry" && inEntry) {
                    inEntry = false
                    val cleanTitle = title.replace(Regex("""\s+"""), " ").trim()
                    val cleanId = entryId.trim()
                    val arxivId = cleanId.substringAfter("/abs/").trim()
                    if (cleanTitle.isNotBlank() && arxivId.isNotBlank()) {
                        val pdfUrl = "https://arxiv.org/pdf/$arxivId.pdf"
                        val filename = "${sanitizeFileStem(cleanTitle)}.pdf"
                        items +=
                            CatalogueBook(
                                title = cleanTitle,
                                author = authors.take(3).joinToString(", "),
                                cover = null,
                                url = cleanId,
                                metadata = listOf("arXiv PDF", published).filter { it.isNotBlank() }.joinToString(" · "),
                                kind = "paper",
                                directFile = CatalogueFile(pdfUrl, filename, "Download PDF"),
                            )
                    }
                }
                currentTag = ""
            }
        }
        event = parser.next()
    }
    return items
}

internal fun fixAbsoluteUrl(
    baseHost: String,
    rawUrl: String?,
): String? {
    val s = rawUrl?.trim().orEmpty()
    if (s.isEmpty() || s.startsWith("data:", ignoreCase = true)) return null
    if (s.startsWith("//")) return "https:$s"
    if (s.startsWith("http://") || s.startsWith("https://")) return s
    val cleanBase = baseHost.trimEnd('/')
    return if (s.startsWith("/")) "$cleanBase$s" else "$cleanBase/$s"
}

private fun parseSafeXml(xml: String) =
    runCatching {
        val factory =
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = false
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            }
        factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
    }.getOrNull()

private fun formatGutenbergAuthor(raw: String): String {
    val parts = raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
    if (parts.size < 2) return raw
    val second = parts[1]
    if (second.firstOrNull()?.isDigit() == true || second.contains(" ")) return parts[0]
    return "$second ${parts[0]}"
}

internal fun decodeHtml(input: String): String =
    runCatching { Html.fromHtml(input, Html.FROM_HTML_MODE_LEGACY).toString() }
        .getOrElse {
            input
                .replace(Regex("<[^>]+>"), " ")
                .replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&#39;", "'")
                .replace("&nbsp;", " ")
        }

internal fun htmlToPlainText(input: String): String = decodeHtml(input).replace(Regex("""\s+"""), " ").trim()

internal fun escapeHtml(input: String): String =
    input
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

internal fun readHttpText(
    url: String,
    headers: Map<String, String> = emptyMap(),
): String = String(readHttpBytes(url, headers = headers), Charsets.UTF_8)

internal fun readHttpBytes(
    url: String,
    method: String = "GET",
    requestBody: ByteArray? = null,
    contentType: String? = null,
    headers: Map<String, String> = emptyMap(),
): ByteArray {
    var currentUrl = url
    var redirects = 0
    while (redirects < 6) {
        val conn = URL(currentUrl).openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 12000
            conn.readTimeout = 25000
            conn.requestMethod = method
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", "*/*")
            headers.forEach { (k, v) -> conn.setRequestProperty(k, v) }
            if (requestBody != null) {
                conn.doOutput = true
                if (contentType != null) conn.setRequestProperty("Content-Type", contentType)
                conn.setFixedLengthStreamingMode(requestBody.size)
                conn.outputStream.use { it.write(requestBody) }
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val location = conn.getHeaderField("Location") ?: throw IOException("Redirect without Location")
                currentUrl = URL(URL(currentUrl), location).toString()
                redirects++
                continue
            }
            if (code !in 200..299) throw IOException("HTTP response $code for $currentUrl")
            return conn.inputStream.use { input ->
                val out = ByteArrayOutputStream()
                input.copyTo(out)
                out.toByteArray()
            }
        } finally {
            conn.disconnect()
        }
    }
    throw IOException("Too many redirects for $url")
}
