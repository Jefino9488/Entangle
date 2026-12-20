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

private const val USER_AGENT =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"
private val HTML_MIME_SET = setOf("text/html", "application/xhtml+xml")

internal suspend fun fetchCataloguePage(request: CatalogueRequest): CataloguePage =
    when (request.provider) {
        ArchiveCatalogue.InternetArchive -> archiveBooks(request)
        ArchiveCatalogue.Gutenberg -> fetchGutenbergCatalogue(request)
        ArchiveCatalogue.Chikari -> fetchChikariCatalogue(request)
        ArchiveCatalogue.NovelBuddy -> fetchNovelBuddyCatalogue(request)
        ArchiveCatalogue.MVLEMPYR -> fetchMvlempyrCatalogue(request)
        ArchiveCatalogue.NovelBin -> fetchNovelBinCatalogue(request)
        ArchiveCatalogue.FreeWebNovel -> fetchFreeWebNovelCatalogue(request)
        ArchiveCatalogue.LibRead -> fetchLibReadCatalogue(request)
        ArchiveCatalogue.BrightNovel -> fetchBrightNovelCatalogue(request)
        ArchiveCatalogue.WuxiaClick -> fetchWuxiaClickCatalogue(request)
        ArchiveCatalogue.PawRead -> fetchPawReadCatalogue(request)
        ArchiveCatalogue.ReadNovelFreeBook -> fetchReadNovelFreeBookCatalogue(request)
        ArchiveCatalogue.MangaDex -> fetchMangaDexCatalogue(request)
        ArchiveCatalogue.ReadNovelFull -> fetchReadNovelFullCatalogue(request)
        ArchiveCatalogue.RoyalRoad -> fetchRoyalRoadCatalogue(request)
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
        val meta = extractAllNovelMetadata(html, baseHost = "https://readnovelfull.com")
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
        NovelDetails(
            novelId = novelId,
            description = meta.description,
            chapters = chapters,
            author = meta.author,
            coverUrl = meta.coverUrl,
            status = meta.status,
            rating = meta.rating,
            ratingCount = meta.ratingCount,
            tags = meta.tags,
        )
    }

internal suspend fun downloadNovelChaptersAsHtml(
    cacheDir: File,
    title: String,
    author: String,
    chapters: List<RemoteChapter>,
    onProgress: (String) -> Unit,
    source: ArchiveCatalogue = ArchiveCatalogue.ReadNovelFull,
    coverUrl: String? = null,
): File =
    withContext(Dispatchers.IO) {
        require(chapters.isNotEmpty()) { "Select at least one chapter to download." }
        val target = File(cacheDir, "${sanitizeFileStem(title)}_${UUID.randomUUID()}.html")
        val tocBuilder = StringBuilder()
        val bodyBuilder = StringBuilder()
        chapters.forEachIndexed { idx, chapter ->
            onProgress("Downloading ${idx + 1} / ${chapters.size}: ${chapter.title}")
            if (source == ArchiveCatalogue.RoyalRoad && idx > 0) kotlinx.coroutines.delay(400)
            val content = fetchNovelChapterBody(source, chapter)
            val anchor = "ch-$idx"
            tocBuilder.append("""<li><a href="#$anchor">${escapeHtml(chapter.title)}</a></li>""")
            bodyBuilder.append("""<section id="$anchor"><h2>${escapeHtml(chapter.title)}</h2>$content</section><hr/>""")
        }
        val coverImg =
            coverUrl
                ?.takeIf { it.startsWith("https://") }
                ?.let { url ->
                    runCatching {
                        val bytes = readHttpBytes(url)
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

private const val ROYAL_ROAD_API = "https://api.royalroad.com/v1"
private const val ROYAL_ROAD_WEB = "https://www.royalroad.com"

internal fun parseRoyalRoadBooks(root: JSONObject): List<CatalogueBook> {
    val data = root.optJSONArray("data") ?: return emptyList()
    return buildList {
        for (i in 0 until data.length()) {
            val item = data.getJSONObject(i)
            val id = item.optLong("id", -1)
            if (id <= 0) continue
            val title = item.optString("title").trim()
            if (title.isBlank()) continue
            val author = item.optJSONObject("authorInfo")?.optString("username").orEmpty()
            val rating = item.optDouble("averageRating", 0.0)
            val status = item.optString("status").trim()
            val metadata =
                listOf(
                    status.replaceFirstChar { it.uppercase() },
                    if (rating > 0) "★ %.1f".format(rating) else "",
                    "Web Novel",
                ).filter(String::isNotBlank).joinToString(" · ")
            add(
                CatalogueBook(
                    title = title,
                    author = author,
                    cover = item.optString("cover").ifBlank { null },
                    url = "$ROYAL_ROAD_WEB/fiction/$id/",
                    metadata = metadata,
                    kind = "novel",
                    providerId = id.toString(),
                ),
            )
        }
    }
}

internal fun parseRoyalRoadChapters(fiction: JSONObject): List<RemoteChapter> {
    val fictionId = fiction.optLong("id", -1)
    val chapters = fiction.optJSONArray("chapters") ?: return emptyList()
    val sorted =
        (0 until chapters.length())
            .map { chapters.getJSONObject(it) }
            .filter { it.optBoolean("visible", true) && !it.optBoolean("isExclusiveChapter", false) }
            .sortedBy { it.optLong("order", Long.MAX_VALUE) }
    return sorted.mapIndexed { idx, ch ->
        val chapterId = ch.optLong("id", -1)
        RemoteChapter(
            id = chapterId.toString(),
            title = ch.optString("title").trim().ifBlank { "Chapter ${idx + 1}" },
            url = "$ROYAL_ROAD_WEB/fiction/$fictionId/chapter/$chapterId/",
            number = ch.optLong("order", idx + 1L).toString(),
        )
    }
}

private fun royalRoadGuard(body: String): String {
    if ("Just a moment" in body || "challenges.cloudflare.com" in body) {
        throw IOException(
            "Royal Road blocked this request with a bot check. Open royalroad.com in a browser and try again, or browse ReadNovelFull instead.",
        )
    }
    return body
}

private suspend fun fetchRoyalRoadCatalogue(request: CatalogueRequest): CataloguePage =
    withContext(Dispatchers.IO) {
        val query = request.query.trim()
        val root =
            if (query.isNotEmpty()) {
                val payload =
                    JSONObject()
                        .put("Title", query)
                        .put("MinPages", 0)
                        .put("MaxPages", 20000)
                        .put("MinRating", 0.5)
                        .put("MaxRating", 5.0)
                        .put("TagsAdd", org.json.JSONArray())
                        .put("TagsRemove", org.json.JSONArray())
                        .put("OrderBy", "relevance")
                        .put("Dir", "desc")
                        .put("Page", request.page)
                        .put("Type", "All")
                        .put("Advanced", true)
                JSONObject(
                    royalRoadGuard(
                        String(
                            readHttpBytes(
                                "$ROYAL_ROAD_API/fiction/search/advanced",
                                method = "POST",
                                requestBody = payload.toString().toByteArray(Charsets.UTF_8),
                                contentType = "application/json",
                            ),
                            Charsets.UTF_8,
                        ),
                    ),
                )
            } else {
                JSONObject(
                    royalRoadGuard(
                        readHttpText(
                            "$ROYAL_ROAD_API/fiction/list/bestrated?genre=&showStubs=false&page=${request.page}&perPage=20",
                        ),
                    ),
                )
            }
        val books = parseRoyalRoadBooks(root)
        val paginate = root.optJSONObject("paginate")
        val hasNext =
            paginate?.let { it.optInt("page", request.page) * it.optInt("perPage", books.size) < it.optInt("total", 0) }
                ?: (books.size >= 20)
        CataloguePage(books, hasNext)
    }

internal suspend fun loadRoyalRoadDetails(book: CatalogueBook): NovelDetails =
    withContext(Dispatchers.IO) {
        val fictionId =
            book.providerId.toLongOrNull()
                ?: Regex("""fiction/(\d+)""")
                    .find(book.url)
                    ?.groupValues
                    ?.get(1)
                    ?.toLongOrNull()
                ?: throw IOException("Could not find Royal Road fiction ID.")
        val fiction = JSONObject(royalRoadGuard(readHttpText("$ROYAL_ROAD_API/fiction/$fictionId")))
        val tagsArr = fiction.optJSONArray("tags")
        val parsedTags =
            buildList {
                if (tagsArr != null) {
                    for (i in 0 until tagsArr.length()) {
                        val t = tagsArr.optString(i).trim()
                        if (t.isNotBlank()) add(t)
                    }
                }
            }
        val ratingVal = fiction.optDouble("averageRating", 0.0).takeIf { it > 0.0 }?.toFloat()
        NovelDetails(
            novelId = fictionId.toString(),
            description = htmlToPlainText(fiction.optString("description")),
            chapters = parseRoyalRoadChapters(fiction),
            author =
                fiction
                    .optJSONObject("authorInfo")
                    ?.optString("username")
                    .orEmpty()
                    .ifBlank { book.author },
            coverUrl = fiction.optString("cover").ifBlank { book.cover },
            status = fiction.optString("status").trim().replaceFirstChar { it.uppercase() },
            rating = ratingVal,
            ratingCount = fiction.optInt("ratingCount", fiction.optInt("ratingsCount", 0)),
            views = fiction.optInt("views", 0).takeIf { it > 0 },
            tags = parsedTags,
        )
    }

internal suspend fun fetchRoyalRoadChapterBody(chapterId: String): String =
    withContext(Dispatchers.IO) {
        val chapter =
            JSONObject(royalRoadGuard(readHttpText("$ROYAL_ROAD_API/fiction/chapters/$chapterId")))
        val noteSeparator = """<hr/><p><em>Author’s note</em></p>"""
        buildString {
            chapter.optString("preAuthorsNote").trim().ifBlank { null }?.let { note ->
                append(noteSeparator)
                append(sanitizeNovelChapterBody(note))
            }
            append(sanitizeNovelChapterBody(chapter.optString("content")))
            chapter.optString("postAuthorsNote").trim().ifBlank { null }?.let { note ->
                append(noteSeparator)
                append(sanitizeNovelChapterBody(note))
            }
        }.ifBlank { "<p>Unable to extract chapter text.</p>" }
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

/** One chapter's inner HTML body, fetched for the streaming reader (no download/import). */
internal suspend fun fetchNovelChapterBody(
    source: ArchiveCatalogue,
    chapter: RemoteChapter,
): String =
    when (source) {
        ArchiveCatalogue.RoyalRoad -> fetchRoyalRoadChapterBody(chapter.id)
        ArchiveCatalogue.ReadNovelFull, ArchiveCatalogue.NovelBin ->
            withContext(Dispatchers.IO) { extractReadNovelFullChapterBody(readHttpText(chapter.url)) }
        else -> fetchQuickNovelChapterBody(source, chapter)
    }

internal suspend fun loadNovelDetailsForProvider(
    source: ArchiveCatalogue,
    book: CatalogueBook,
): NovelDetails =
    when (source) {
        ArchiveCatalogue.ReadNovelFull -> loadReadNovelFullDetails(book.url)
        ArchiveCatalogue.RoyalRoad -> loadRoyalRoadDetails(book)
        else -> loadQuickNovelDetails(source, book)
    }

internal suspend fun loadNovelReviewsForProvider(
    source: ArchiveCatalogue,
    book: CatalogueBook,
    details: NovelDetails?,
    page: Int = 1,
): List<NovelReview> = loadQuickNovelReviews(source, book, details, page)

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
        for (iaId in book.iaIdentifiers.take(5)) {
            runCatching { archiveFilesForId(iaId, book.title) }.getOrNull()?.let { files ->
                collected += files
            }
            if (collected.any { it.filename.endsWith(".epub", ignoreCase = true) }) break
        }
        collected.distinctBy { it.url }.sortedBy { f ->
            if (f.filename.endsWith(".epub", ignoreCase = true)) 0 else 1
        }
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

internal fun extractReadNovelFullChapterBody(html: String): String {
    val startMarker =
        Regex("""<div[^>]*(?:id=["']chr-content["']|id=["']chapter-content["'])[^>]*>""", RegexOption.IGNORE_CASE).find(html)
            ?: return "<p>Unable to extract chapter text.</p>"
    val afterStart = html.substring(startMarker.range.last + 1)
    val endIdx =
        Regex("""<div[^>]*class=["'][^"']*chr-nav|<hr[^>]*class=["']chr-end""", RegexOption.IGNORE_CASE)
            .find(afterStart)
            ?.range
            ?.first
            ?: findClosingDivOffset(afterStart)
    var body = afterStart.substring(0, endIdx)
    body = body.replace(Regex("""<ins\b[^>]*>.*?</ins>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)), "")
    return sanitizeNovelChapterBody(body)
        .replace(
            " If you find any errors ( broken links, non-standard content, etc.. ), " +
                "Please let us know &lt; report chapter &gt; so we can fix it as soon as possible.",
            " ",
        ).replace("[Updated from F r e e w e b n o v e l. c o m]", "")
}

internal fun decodeHtml(input: String): String =
    runCatching { Html.fromHtml(input, Html.FROM_HTML_MODE_LEGACY).toString() }
        .getOrElse {
            // Pure-JVM unit tests run without Android framework Html.fromHtml stubbed reliably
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
