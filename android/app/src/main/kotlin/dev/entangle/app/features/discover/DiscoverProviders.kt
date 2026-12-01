package dev.entangle.app.features.discover

import android.text.Html
import android.util.Xml
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

internal data class RemoteChapter(
    val id: String,
    val title: String,
    val url: String,
    val number: String = "",
)

internal data class NovelDetails(
    val novelId: String,
    val description: String,
    val chapters: List<RemoteChapter>,
)

private const val USER_AGENT = "Entangle/1.0 (Android Book & Manga Reader)"
private val HTML_MIME_SET = setOf("text/html", "application/xhtml+xml")

internal suspend fun fetchCataloguePage(request: CatalogueRequest): CataloguePage =
    when (request.provider) {
        ArchiveCatalogue.InternetArchive -> archiveBooks(request)
        ArchiveCatalogue.MangaDex -> fetchMangaDexCatalogue(request)
        ArchiveCatalogue.ReadNovelFull -> fetchReadNovelFullCatalogue(request)
        ArchiveCatalogue.StandardEbooks -> fetchStandardEbooksCatalogue(request)
        ArchiveCatalogue.OpenLibrary -> fetchOpenLibraryCatalogue(request)
        ArchiveCatalogue.Arxiv -> fetchArxivCatalogue(request)
        ArchiveCatalogue.ZLibrary, ArchiveCatalogue.Anna -> CataloguePage(emptyList(), false)
    }

internal suspend fun loadMangaDexChapters(mangaId: String): List<RemoteChapter> =
    withContext(Dispatchers.IO) {
        val enUrl =
            "https://api.mangadex.org/manga/$mangaId/feed" +
                "?translatedLanguage[]=en&order[chapter]=asc&limit=100"
        val enJson = JSONObject(readHttpText(enUrl))
        val data = enJson.optJSONArray("data")
        val finalData =
            if (data != null && data.length() > 0) {
                data
            } else {
                val anyUrl = "https://api.mangadex.org/manga/$mangaId/feed?order[chapter]=asc&limit=100"
                JSONObject(readHttpText(anyUrl)).optJSONArray("data") ?: return@withContext emptyList()
            }
        buildList {
            for (i in 0 until finalData.length()) {
                val item = finalData.getJSONObject(i)
                val attrs = item.optJSONObject("attributes") ?: continue
                if (attrs.optInt("pages", 0) <= 0) continue
                val id = item.getString("id")
                val ch = attrs.optString("chapter").ifBlank { "${i + 1}" }
                val rawTitle = attrs.optString("title").trim()
                val label =
                    if (rawTitle.isNotBlank()) "Ch. $ch · $rawTitle" else "Chapter $ch"
                add(
                    RemoteChapter(
                        id = id,
                        title = label,
                        url = "https://mangadex.org/chapter/$id",
                        number = ch,
                    ),
                )
            }
        }
    }

internal suspend fun downloadMangaDexChaptersAsCbz(
    cacheDir: File,
    title: String,
    chapters: List<RemoteChapter>,
    onProgress: (String) -> Unit,
): File =
    withContext(Dispatchers.IO) {
        require(chapters.isNotEmpty()) { "Select at least one chapter to download." }
        val target = File(cacheDir, "${sanitizeFileStem(title)}_${UUID.randomUUID()}.cbz")
        ZipOutputStream(FileOutputStream(target).buffered()).use { zip ->
            chapters.forEachIndexed { chIndex, chapter ->
                onProgress("Fetching chapter ${chIndex + 1} of ${chapters.size}…")
                val server = JSONObject(readHttpText("https://api.mangadex.org/at-home/server/${chapter.id}"))
                val baseUrl = server.getString("baseUrl").trimEnd('/')
                val chObj = server.getJSONObject("chapter")
                val hash = chObj.getString("hash")
                val useSaver = chObj.optJSONArray("dataSaver")?.takeIf { it.length() > 0 }
                val files = useSaver ?: chObj.getJSONArray("data")
                val qualityPath = if (useSaver != null) "data-saver" else "data"
                for (p in 0 until files.length()) {
                    val fileName = files.getString(p)
                    val ext = fileName.substringAfterLast('.', "jpg").lowercase()
                    val imageUrl = "$baseUrl/$qualityPath/$hash/$fileName"
                    onProgress("Ch. ${chIndex + 1}/${chapters.size} · Page ${p + 1}/${files.length()}")
                    val bytes = readHttpBytes(imageUrl)
                    val entryName =
                        "ch%04d_p%04d.%s".format(chIndex + 1, p + 1, ext)
                    zip.putNextEntry(ZipEntry(entryName))
                    zip.write(bytes)
                    zip.closeEntry()
                }
            }
        }
        target
    }

internal suspend fun loadReadNovelFullDetails(novelUrl: String): NovelDetails =
    withContext(Dispatchers.IO) {
        val html = readHttpText(novelUrl)
        val novelId =
            Regex("""data-novel-id=["'](\d+)["']""")
                .find(html)
                ?.groupValues
                ?.get(1)
                ?: throw IOException("Could not find novel ID for $novelUrl")
        val descRaw =
            Regex("""<div class="desc-text"[^>]*>(.*?)</div>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                .find(html)
                ?.groupValues
                ?.get(1)
                .orEmpty()
        val description = htmlToPlainText(descRaw)
        val archiveHtml = readHttpText("https://readnovelfull.com/ajax/chapter-archive?novelId=$novelId")
        val chapters =
            Regex("""<a\s+[^>]*href=["']([^"']+)["'][^>]*title=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                .findAll(archiveHtml)
                .mapIndexed { idx, m ->
                    val rawHref = m.groupValues[1]
                    val fullUrl =
                        if (rawHref.startsWith("http")) rawHref else "https://readnovelfull.com$rawHref"
                    val chTitle = decodeHtml(m.groupValues[2]).trim()
                    RemoteChapter(
                        id = fullUrl,
                        title = chTitle,
                        url = fullUrl,
                        number = "${idx + 1}",
                    )
                }.toList()
        NovelDetails(novelId, description, chapters)
    }

internal suspend fun downloadNovelChaptersAsHtml(
    cacheDir: File,
    title: String,
    author: String,
    chapters: List<RemoteChapter>,
    onProgress: (String) -> Unit,
): File =
    withContext(Dispatchers.IO) {
        require(chapters.isNotEmpty()) { "Select at least one chapter to download." }
        val target = File(cacheDir, "${sanitizeFileStem(title)}_${UUID.randomUUID()}.html")
        val tocBuilder = StringBuilder()
        val bodyBuilder = StringBuilder()
        chapters.forEachIndexed { idx, chapter ->
            onProgress("Downloading ${idx + 1} / ${chapters.size}: ${chapter.title}")
            val html = readHttpText(chapter.url)
            val content = extractReadNovelFullChapterBody(html)
            val anchor = "ch-$idx"
            tocBuilder.append("""<li><a href="#$anchor">${escapeHtml(chapter.title)}</a></li>""")
            bodyBuilder.append("""<section id="$anchor"><h2>${escapeHtml(chapter.title)}</h2>$content</section><hr/>""")
        }
        val doc =
            """
            <!DOCTYPE html>
            <html lang="en">
            <head>
            <meta charset="utf-8"/>
            <title>${escapeHtml(title)}</title>
            <style>
            h1 { margin-bottom: 0.25em; }
            .byline { opacity: 0.7; margin-bottom: 1.5em; }
            .toc { margin-bottom: 2em; padding-left: 1.2em; }
            section { margin-bottom: 2.5em; }
            hr { border: none; border-top: 1px solid rgba(128,128,128,0.25); margin: 2em 0; }
            </style>
            </head>
            <body>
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

internal suspend fun loadStandardEbooksFiles(bookUrl: String): List<CatalogueFile> =
    withContext(Dispatchers.IO) {
        val html = readHttpText(bookUrl)
        val matches =
            Regex("""href=["'](/ebooks/[^"']+?/downloads/[^"']+\.epub(?:\?source=download)?)["']""", RegexOption.IGNORE_CASE)
                .findAll(html)
                .toList()
        val preferred =
            matches
                .map { it.groupValues[1] }
                .distinct()
                .sortedBy { path ->
                    when {
                        path.contains("kepub") -> 2
                        path.contains("advanced") -> 1
                        else -> 0
                    }
                }
        preferred.map { path ->
            val cleanName = path.substringAfterLast('/').substringBefore('?')
            val label =
                when {
                    path.contains("kepub") -> "Download Kobo EPUB"
                    path.contains("advanced") -> "Download Advanced EPUB"
                    else -> "Download Compatible EPUB"
                }
            CatalogueFile("https://standardebooks.org$path", cleanName, label)
        }
    }

internal suspend fun loadOpenLibraryFiles(book: CatalogueBook): List<CatalogueFile> =
    withContext(Dispatchers.IO) {
        val collected = mutableListOf<CatalogueFile>()
        for (iaId in book.iaIdentifiers.take(3)) {
            runCatching { archiveFilesForId(iaId, book.title) }.getOrNull()?.let { files ->
                collected += files
            }
            if (collected.isNotEmpty()) break
        }
        collected.distinctBy { it.url }
    }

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
                return@withContext dest
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("Too many redirects")
    }

private suspend fun fetchMangaDexCatalogue(request: CatalogueRequest): CataloguePage =
    withContext(Dispatchers.IO) {
        val offset = ((request.page - 1).coerceAtLeast(0)) * 24
        val builder =
            "https://api.mangadex.org/manga"
                .toUri()
                .buildUpon()
                .appendQueryParameter("limit", "24")
                .appendQueryParameter("offset", offset.toString())
                .appendQueryParameter("includes[]", "cover_art")
                .appendQueryParameter("includes[]", "author")
                .appendQueryParameter("contentRating[]", "safe")
                .appendQueryParameter("contentRating[]", "suggestive")
                .appendQueryParameter("hasAvailableChapters", "true")
        val q = request.query.trim()
        if (q.isNotEmpty()) {
            builder.appendQueryParameter("title", q)
        } else {
            builder.appendQueryParameter("order[followedCount]", "desc")
        }
        val json = JSONObject(readHttpText(builder.build().toString()))
        val data = json.optJSONArray("data") ?: return@withContext CataloguePage(emptyList(), false)
        val books =
            buildList {
                for (i in 0 until data.length()) {
                    val item = data.getJSONObject(i)
                    val id = item.getString("id")
                    val attrs = item.getJSONObject("attributes")
                    val titles = attrs.optJSONObject("title")
                    val title =
                        titles?.optString("en")?.takeIf { it.isNotBlank() }
                            ?: titles
                                ?.keys()
                                ?.asSequence()
                                ?.firstOrNull()
                                ?.let { titles.optString(it) }
                            ?: "Untitled Manga"
                    var coverFile = ""
                    var author = ""
                    val rels = item.optJSONArray("relationships")
                    if (rels != null) {
                        for (r in 0 until rels.length()) {
                            val rel = rels.getJSONObject(r)
                            when (rel.optString("type")) {
                                "cover_art" -> coverFile = rel.optJSONObject("attributes")?.optString("fileName").orEmpty()
                                "author" -> if (author.isEmpty()) author = rel.optJSONObject("attributes")?.optString("name").orEmpty()
                            }
                        }
                    }
                    val status = attrs.optString("status")
                    val year =
                        attrs
                            .optInt("year", 0)
                            .takeIf { it > 0 }
                            ?.toString()
                            .orEmpty()
                    val coverUrl =
                        if (coverFile.isNotBlank()) "https://uploads.mangadex.org/covers/$id/$coverFile.256.jpg" else null
                    add(
                        CatalogueBook(
                            title = title,
                            author = author,
                            cover = coverUrl,
                            url = "https://mangadex.org/title/$id",
                            metadata = listOf(status, year, "CBZ Manga").filter { it.isNotBlank() }.joinToString(" · "),
                            kind = "manga",
                            providerId = id,
                        ),
                    )
                }
            }
        val total = json.optInt("total", 0)
        CataloguePage(books, offset + books.size < total)
    }

private suspend fun fetchReadNovelFullCatalogue(request: CatalogueRequest): CataloguePage =
    withContext(Dispatchers.IO) {
        val q = request.query.trim()
        val url =
            if (q.isNotEmpty()) {
                "https://readnovelfull.com/novel-list/search"
                    .toUri()
                    .buildUpon()
                    .appendQueryParameter("keyword", q)
                    .appendQueryParameter("page", request.page.toString())
                    .build()
                    .toString()
            } else {
                "https://readnovelfull.com/novel-list/most-popular-novel"
                    .toUri()
                    .buildUpon()
                    .appendQueryParameter("page", request.page.toString())
                    .build()
                    .toString()
            }
        val html = readHttpText(url)
        val rows = html.split("""<div class="row">""").drop(1)
        val books =
            rows.mapNotNull { chunk ->
                val titleMatch =
                    Regex("""<h3 class="novel-title"[^>]*>\s*<a[^>]*href=["']([^"']+)["'][^>]*>([^<]+)</a>""", RegexOption.IGNORE_CASE)
                        .find(chunk)
                        ?: return@mapNotNull null
                val href = titleMatch.groupValues[1]
                val fullUrl = if (href.startsWith("http")) href else "https://readnovelfull.com$href"
                val title = decodeHtml(titleMatch.groupValues[2]).trim()
                val cover =
                    Regex("""<img[^>]*src=["']([^"']+)["'][^>]*class=["']cover["']""", RegexOption.IGNORE_CASE)
                        .find(chunk)
                        ?.groupValues
                        ?.get(1)
                val author =
                    Regex("""<span class="author"[^>]*>(.*?)</span>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                        .find(chunk)
                        ?.groupValues
                        ?.get(1)
                        ?.let(::htmlToPlainText)
                        .orEmpty()
                val latest =
                    Regex("""<span class="chr-text"[^>]*>([^<]+)</span>""", RegexOption.IGNORE_CASE)
                        .find(chunk)
                        ?.groupValues
                        ?.get(1)
                        ?.let(::decodeHtml)
                        ?.trim()
                        .orEmpty()
                CatalogueBook(
                    title = title,
                    author = author,
                    cover = cover,
                    url = fullUrl,
                    metadata = listOf("Web Novel · HTML", latest).filter { it.isNotBlank() }.joinToString(" · "),
                    kind = "novel",
                )
            }
        val hasNext = html.contains("""rel="next"""") || html.contains("page=${request.page + 1}")
        CataloguePage(books.distinctBy { it.url }, hasNext)
    }

private suspend fun fetchStandardEbooksCatalogue(request: CatalogueRequest): CataloguePage =
    withContext(Dispatchers.IO) {
        val builder = "https://standardebooks.org/ebooks".toUri().buildUpon()
        if (request.query.isNotBlank()) builder.appendQueryParameter("query", request.query.trim())
        if (request.page > 1) builder.appendQueryParameter("page", request.page.toString())
        val html = readHttpText(builder.build().toString())
        val blocks = html.split("""<li typeof="schema:Book"""").drop(1)
        val books =
            blocks.mapNotNull { block ->
                val path =
                    Regex("""about=["'](/ebooks/[^"']+)["']""")
                        .find(block)
                        ?.groupValues
                        ?.get(1)
                        ?: return@mapNotNull null
                val coverPath =
                    Regex("""<img\s+src=["'](/images/covers/[^"']+)["']""")
                        .find(block)
                        ?.groupValues
                        ?.get(1)
                val names =
                    Regex("""<span property="schema:name">([^<]+)</span>""")
                        .findAll(block)
                        .map { decodeHtml(it.groupValues[1]).trim() }
                        .toList()
                val title = names.firstOrNull() ?: return@mapNotNull null
                val author = names.drop(1).joinToString(", ")
                CatalogueBook(
                    title = title,
                    author = author,
                    cover = coverPath?.let { "https://standardebooks.org$it" },
                    url = "https://standardebooks.org$path",
                    metadata = "EPUB · Public Domain",
                    kind = "book",
                )
            }
        val hasNext = html.contains("""rel="next"""")
        CataloguePage(books.distinctBy { it.url }, hasNext)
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

private fun extractReadNovelFullChapterBody(html: String): String {
    val startMarker =
        Regex("""<div[^>]*id=["']chr-content["'][^>]*>""", RegexOption.IGNORE_CASE).find(html)
            ?: return "<p>Unable to extract chapter text.</p>"
    val afterStart = html.substring(startMarker.range.last + 1)
    val endIdx =
        Regex("""<div[^>]*class=["'][^"']*chr-nav|<hr[^>]*class=["']chr-end""", RegexOption.IGNORE_CASE)
            .find(afterStart)
            ?.range
            ?.first
            ?: (afterStart.indexOf("</div>").takeIf { it >= 0 } ?: afterStart.length)
    var body = afterStart.substring(0, endIdx)
    body = body.replace(Regex("""<script\b[^>]*>.*?</script>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), "")
    body = body.replace(Regex("""<style\b[^>]*>.*?</style>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), "")
    body = body.replace(Regex("""<ins\b[^>]*>.*?</ins>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), "")
    return body.trim()
}

private fun decodeHtml(input: String): String = Html.fromHtml(input, Html.FROM_HTML_MODE_LEGACY).toString()

private fun htmlToPlainText(input: String): String = decodeHtml(input).replace(Regex("""\s+"""), " ").trim()

private fun escapeHtml(input: String): String =
    input
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")

private fun readHttpText(url: String): String = String(readHttpBytes(url), Charsets.UTF_8)

private fun readHttpBytes(url: String): ByteArray {
    var currentUrl = url
    var redirects = 0
    while (redirects < 6) {
        val conn = URL(currentUrl).openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 10000
            conn.readTimeout = 25000
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept", "*/*")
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
