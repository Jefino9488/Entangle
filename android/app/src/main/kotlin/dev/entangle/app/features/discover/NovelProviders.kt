package dev.entangle.app.features.discover

import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.IOException
import java.io.StringReader
import java.math.BigInteger
import java.net.URLEncoder
import javax.xml.parsers.DocumentBuilderFactory

internal data class ExtractedNovelMeta(
    val author: String = "",
    val coverUrl: String? = null,
    val description: String = "",
    val status: String = "",
    val rating: Float? = null,
    val ratingCount: Int = 0,
    val views: Int? = null,
    val tags: List<String> = emptyList(),
)

/**
 * Balanced `<div>` depth scanner so nested `<div>` inside chapter bodies (translator notes,
 * system boxes, litRPG status panels) never truncate the chapter early.
 */
internal fun findClosingDivOffset(afterOpenTag: String): Int {
    val tokenRegex = Regex("""<(/?)div\b[^>]*>""", RegexOption.IGNORE_CASE)
    var depth = 1
    for (match in tokenRegex.findAll(afterOpenTag)) {
        val raw = match.value
        if (raw.endsWith("/>")) continue
        val isClosing = match.groupValues[1] == "/"
        if (isClosing) {
            depth--
            if (depth == 0) return match.range.first
        } else {
            depth++
        }
    }
    return afterOpenTag.length
}

internal fun extractDivContentByIdOrClass(
    html: String,
    markerRegex: Regex,
): String? {
    val start = markerRegex.find(html) ?: return null
    val tail = html.substring(start.range.last + 1)
    val endIdx = findClosingDivOffset(tail)
    return tail.substring(0, endIdx)
}

internal fun extractNextDataJson(html: String): JSONObject? {
    val raw =
        Regex("""<script[^>]*id=["']__NEXT_DATA__["'][^>]*>(.*?)</script>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .find(html)
            ?.groupValues
            ?.get(1)
            ?: return null
    return runCatching { JSONObject(raw) }.getOrNull()
}

internal fun extractInertiaDataPage(html: String): JSONObject? {
    val attr =
        Regex("""<div[^>]*id=["']app["'][^>]*data-page=(["'])(.*?)\1""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .find(html)
            ?.groupValues
            ?.get(2)
            ?: Regex("""data-page=(["'])(.*?)\1""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                .find(html)
                ?.groupValues
                ?.get(2)
            ?: return null
    val decoded =
        attr
            .replace("&quot;", "\"")
            .replace("&#039;", "'")
            .replace("&#39;", "'")
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
    return runCatching { JSONObject(decoded) }.getOrNull()
}

internal fun fixAbsoluteUrl(
    baseHost: String,
    rawUrl: String?,
): String? {
    val clean = rawUrl?.trim()?.takeIf { it.isNotBlank() } ?: return null
    return when {
        clean.startsWith("https://") || clean.startsWith("http://") -> clean
        clean.startsWith("//") -> "https:$clean"
        clean.startsWith("/") -> "${baseHost.trimEnd('/')}$clean"
        else -> "${baseHost.trimEnd('/')}/$clean"
    }
}

internal fun extractAllNovelMetadata(
    html: String,
    baseHost: String,
): ExtractedNovelMeta {
    val descRaw =
        Regex(
            """<div[^>]*class=["'][^"']*desc-text[^"']*["'][^>]*>(.*?)</div>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        ).find(html)
            ?.groupValues
            ?.get(1)
            ?: Regex(
                """<div[^>]*id=["']novel-summary-inner["'][^>]*>(.*?)</div>""",
                setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
            ).find(html)
                ?.groupValues
                ?.get(1)
                .orEmpty()
    val infoBlock =
        extractDivContentByIdOrClass(html, Regex("""<div[^>]*class=["'][^"']*\binfo\b[^"']*["'][^>]*>""", RegexOption.IGNORE_CASE))
            ?: Regex(
                """<ul[^>]*class=["'][^"']*\binfo\b[^"']*["'][^>]*>(.*?)</ul>""",
                setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
            ).find(html)
                ?.groupValues
                ?.get(1)
                .orEmpty()
    val author =
        Regex("""Author:.*?(?:<a[^>]*>([^<]+)</a>|</h3>\s*([^<]+))""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .find(infoBlock)
            ?.let { m -> m.groupValues[1].ifBlank { m.groupValues[2] } }
            ?.let(::htmlToPlainText)
            .orEmpty()
    val genreChunk =
        Regex("""Genre[s]?:(.*?)(?:</div>|</li>)""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .find(infoBlock)
            ?.groupValues
            ?.get(1)
            .orEmpty()
    val tags =
        Regex("""<a[^>]*>([^<]+)</a>""", RegexOption.IGNORE_CASE)
            .findAll(genreChunk)
            .map { htmlToPlainText(it.groupValues[1]) }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()
    val status =
        Regex("""Status:.*?<a[^>]*>([^<]+)</a>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .find(infoBlock)
            ?.groupValues
            ?.get(1)
            ?.let(::htmlToPlainText)
            ?.replaceFirstChar { it.uppercase() }
            .orEmpty()
    val coverRaw =
        Regex(
            """<div[^>]*class=["'][^"']*(?:book|pic)[^"']*["'][^>]*>.*?<img[^>]+(?:data-src|src)=["']([^"']+)["']""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        ).find(html)
            ?.groupValues
            ?.get(1)
    val scoreText =
        Regex("""<span[^>]*itemprop=["']ratingValue["'][^>]*>([^<]+)</span>""", RegexOption.IGNORE_CASE)
            .find(html)
            ?.groupValues
            ?.get(1)
            ?.trim()
    val votesText =
        Regex("""<span[^>]*itemprop=["']reviewCount["'][^>]*>(\d+)</span>""", RegexOption.IGNORE_CASE)
            .find(html)
            ?.groupValues
            ?.get(1)
            ?: Regex("""\(\s*(\d+)\s+vote[sd]?\s*\)""", RegexOption.IGNORE_CASE)
                .find(html)
                ?.groupValues
                ?.get(1)
    val rawScore = scoreText?.toFloatOrNull()
    val normalizedRating =
        rawScore?.let { value ->
            when {
                value > 5f -> value / 2f
                value > 0f -> value
                else -> null
            }
        }
    return ExtractedNovelMeta(
        author = author,
        coverUrl = fixAbsoluteUrl(baseHost, coverRaw),
        description = htmlToPlainText(descRaw),
        status = status,
        rating = normalizedRating,
        ratingCount = votesText?.toIntOrNull() ?: 0,
        tags = tags,
    )
}

internal suspend fun loadQuickNovelDetails(
    source: ArchiveCatalogue,
    book: CatalogueBook,
): NovelDetails =
    withContext(Dispatchers.IO) {
        when (source) {
            ArchiveCatalogue.Chikari -> loadChikariDetails(book)
            ArchiveCatalogue.NovelBuddy -> loadNovelBuddyDetails(book)
            ArchiveCatalogue.MVLEMPYR -> loadMvlempyrDetails(book)
            ArchiveCatalogue.NovelBin -> loadNovelBinDetails(book.url)
            ArchiveCatalogue.FreeWebNovel -> loadFreeWebNovelFamilyDetails(book.url, isLibRead = false)
            ArchiveCatalogue.LibRead -> loadFreeWebNovelFamilyDetails(book.url, isLibRead = true)
            ArchiveCatalogue.BrightNovel -> loadBrightNovelDetails(book.url)
            ArchiveCatalogue.WuxiaClick -> loadWuxiaClickDetails(book.url)
            ArchiveCatalogue.PawRead -> loadPawReadDetails(book.url)
            ArchiveCatalogue.ReadNovelFreeBook -> loadReadNovelFreeBookDetails(book.url)
            else -> throw IOException("Unsupported novel source: ${source.label}")
        }
    }

internal suspend fun loadQuickNovelReviews(
    source: ArchiveCatalogue,
    book: CatalogueBook,
    details: NovelDetails?,
    page: Int = 1,
): List<NovelReview> =
    withContext(Dispatchers.IO) {
        when (source) {
            ArchiveCatalogue.Chikari -> loadChikariReviews(details?.reviewsKey.orEmpty().ifBlank { slugFromUrl(book.url) }, page)
            ArchiveCatalogue.NovelBuddy ->
                details
                    ?.reviewsKey
                    ?.takeIf { it.isNotBlank() }
                    ?.let {
                        loadNovelBuddyReviews(
                            it,
                            page,
                        )
                    }.orEmpty()
            ArchiveCatalogue.NovelBin -> loadNovelBinReviews(book.url, page)
            ArchiveCatalogue.FreeWebNovel, ArchiveCatalogue.LibRead ->
                details
                    ?.reviewsKey
                    ?.takeIf { it.isNotBlank() }
                    ?.let {
                        loadFreeWebNovelReviews(
                            if (source ==
                                ArchiveCatalogue.LibRead
                            ) {
                                "https://libread.com"
                            } else {
                                "https://freewebnovel.com"
                            },
                            it,
                            page,
                        )
                    }.orEmpty()
            ArchiveCatalogue.BrightNovel ->
                details
                    ?.reviewsKey
                    ?.takeIf { it.isNotBlank() }
                    ?.let {
                        loadBrightNovelReviews(
                            it,
                            page,
                        )
                    }.orEmpty()
            ArchiveCatalogue.WuxiaClick ->
                details
                    ?.reviewsKey
                    ?.takeIf { it.isNotBlank() }
                    ?.let {
                        loadWuxiaClickReviews(
                            it,
                            page,
                        )
                    }.orEmpty()
            ArchiveCatalogue.PawRead ->
                details
                    ?.reviewsKey
                    ?.takeIf { it.isNotBlank() }
                    ?.let { loadPawReadReviews(it) }
                    .orEmpty()
            else -> emptyList()
        }
    }

internal suspend fun fetchQuickNovelChapterBody(
    source: ArchiveCatalogue,
    chapter: RemoteChapter,
): String =
    withContext(Dispatchers.IO) {
        when (source) {
            ArchiveCatalogue.Chikari -> {
                val obj = JSONObject(readHttpText(chapter.url))
                val body = obj.optString("body")
                if (body.isBlank()) return@withContext "<p>Unable to extract chapter text.</p>"
                body
                    .trim()
                    .split(Regex("""\n\n+"""))
                    .joinToString("") { p -> "<p>${escapeHtml(p).replace("\n", "<br/>")}</p>" }
            }
            ArchiveCatalogue.NovelBuddy -> {
                val html = readHttpText(chapter.url)
                extractNovelBuddyChapterBody(html)
            }
            ArchiveCatalogue.MVLEMPYR -> {
                val html = readHttpText(chapter.url)
                extractMvlempyrChapterBody(html)
            }
            ArchiveCatalogue.FreeWebNovel, ArchiveCatalogue.LibRead -> {
                val html = readHttpText(chapter.url)
                extractFreeWebNovelChapterBody(html)
            }
            ArchiveCatalogue.BrightNovel -> {
                val html = readHttpText(chapter.url)
                extractBrightNovelChapterBody(html)
            }
            ArchiveCatalogue.WuxiaClick -> {
                val html = readHttpText(chapter.url)
                extractWuxiaClickChapterBody(html)
            }
            ArchiveCatalogue.PawRead -> {
                val html = readHttpText(chapter.url)
                extractPawReadChapterBody(html)
            }
            ArchiveCatalogue.ReadNovelFreeBook -> {
                val html = readHttpText(chapter.url)
                extractReadNovelFreeBookChapterBody(html)
            }
            else -> extractReadNovelFullChapterBody(readHttpText(chapter.url))
        }
    }

// ---------------------------------------------------------------------------
// 1. Chikari (https://chikari.moe)
// ---------------------------------------------------------------------------
private const val CHIKARI_BASE = "https://chikari.moe"
private const val CHIKARI_API = "$CHIKARI_BASE/api"

internal fun parseChikariSearch(
    jsonText: String,
    isArray: Boolean,
): List<CatalogueBook> {
    val arr =
        if (isArray) {
            JSONArray(jsonText)
        } else {
            JSONObject(jsonText).optJSONArray("items") ?: return emptyList()
        }
    return buildList {
        for (i in 0 until arr.length()) {
            val item = arr.getJSONObject(i)
            val slug = item.optString("slug").trim()
            val title = item.optString("title").trim()
            if (slug.isBlank() || title.isBlank()) continue
            val id = item.optInt("id", 0)
            val cover =
                item.optString("cover_url").takeIf { it.isNotBlank() }
                    ?: if (id > 0) "https://cdn.chikari.moe/novels/$id/cover.webp" else null
            val status = item.optString("status").trim().replaceFirstChar { it.uppercase() }
            add(
                CatalogueBook(
                    title = title,
                    author = "",
                    cover = cover,
                    url = "$CHIKARI_BASE/novels/$slug/",
                    metadata = listOf(status, "Chikari").filter { it.isNotBlank() }.joinToString(" · "),
                    kind = "novel",
                    providerId = slug,
                ),
            )
        }
    }
}

internal suspend fun fetchChikariCatalogue(request: CatalogueRequest): CataloguePage =
    withContext(Dispatchers.IO) {
        val q = request.query.trim()
        if (q.isNotEmpty()) {
            val encoded = URLEncoder.encode(q, "UTF-8")
            val json = readHttpText("$CHIKARI_API/novels/search?q=$encoded&limit=40")
            val books = parseChikariSearch(json, isArray = true)
            CataloguePage(books, hasNext = false)
        } else {
            val limit = 24
            val offset = (request.page - 1).coerceAtLeast(0) * limit
            val json = readHttpText("$CHIKARI_API/series?type=novel&sort=popular&limit=$limit&offset=$offset")
            val obj = JSONObject(json)
            val books = parseChikariSearch(json, isArray = false)
            val total = obj.optInt("total", 0)
            CataloguePage(books, offset + books.size < total)
        }
    }

private suspend fun loadChikariDetails(book: CatalogueBook): NovelDetails {
    val slug = book.providerId.ifBlank { slugFromUrl(book.url) }
    val detailObj = JSONObject(readHttpText("$CHIKARI_API/novels/$slug"))
    val id = detailObj.optInt("id", 0)
    val titleAuthors = detailObj.optJSONArray("authors")
    val author =
        buildList {
            if (titleAuthors != null) {
                for (i in 0 until titleAuthors.length()) {
                    val name = titleAuthors.getJSONObject(i).optString("name").trim()
                    if (name.isNotBlank()) add(name)
                }
            }
        }.joinToString(", ")
    val genres = detailObj.optJSONArray("genres")
    val tagArr = detailObj.optJSONArray("tags")
    val allTags =
        buildList {
            if (genres != null) {
                for (i in 0 until genres.length()) {
                    genres
                        .getJSONObject(i)
                        .optString("name")
                        .trim()
                        .takeIf { it.isNotBlank() }
                        ?.let(::add)
                }
            }
            if (tagArr != null) {
                for (i in 0 until tagArr.length()) {
                    tagArr
                        .getJSONObject(i)
                        .optString("name")
                        .trim()
                        .takeIf { it.isNotBlank() }
                        ?.let(::add)
                }
            }
        }.distinct()
    val rawRating = detailObj.optDouble("rating", 0.0)
    val score5 = rawRating.takeIf { it > 0.0 }?.let { (it / 2.0).toFloat() }
    val chRoot = JSONObject(readHttpText("$CHIKARI_API/novels/$slug/chapters?limit=100&offset=0"))
    val items = chRoot.optJSONArray("items")
    var maxNum = 0
    if (items != null) {
        for (i in 0 until items.length()) {
            val n = items.getJSONObject(i).optDouble("number", 0.0).toInt()
            if (n > maxNum) maxNum = n
        }
    }
    if (maxNum <= 0) {
        maxNum = chRoot.optInt("total", 0)
    }
    val chapters =
        (1..maxNum).map { n ->
            RemoteChapter(
                id = "$slug:$n",
                title = "Chapter $n",
                url = "$CHIKARI_API/novels/$slug/chapters/$n/read",
                number = n.toString(),
            )
        }
    val cover =
        detailObj.optString("cover_url").takeIf { it.isNotBlank() }
            ?: if (id > 0) "https://cdn.chikari.moe/novels/$id/cover.webp" else book.cover
    return NovelDetails(
        novelId = slug,
        description = detailObj.optString("description").trim(),
        chapters = chapters,
        author = author.ifBlank { book.author },
        coverUrl = cover,
        status = detailObj.optString("status").trim().replaceFirstChar { it.uppercase() },
        rating = score5,
        ratingCount = detailObj.optInt("rating_count", detailObj.optInt("ratings_count", 0)),
        views = detailObj.optInt("views", 0).takeIf { it > 0 },
        tags = allTags,
        reviewsKey = slug,
    )
}

private fun loadChikariReviews(
    slug: String,
    page: Int,
): List<NovelReview> {
    val limit = 20
    val offset = (page - 1).coerceAtLeast(0) * limit
    val root = JSONObject(readHttpText("$CHIKARI_API/novels/$slug/comments?limit=$limit&offset=$offset&sort=new"))
    val arr = root.optJSONArray("comments") ?: return emptyList()
    return buildList {
        for (i in 0 until arr.length()) {
            val c = arr.getJSONObject(i)
            val body = c.optString("body").trim()
            if (body.isBlank()) continue
            val author = c.optJSONObject("author")
            add(
                NovelReview(
                    username = author?.optString("username")?.ifBlank { "Reader" } ?: "Reader",
                    body = htmlToPlainText(body),
                    date = c.optString("created_at").substringBefore('T'),
                    avatarUrl = author?.optString("avatar_url")?.takeIf { it.isNotBlank() && it != "null" },
                ),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 2. NovelBuddy (https://novelbuddy.me)
// ---------------------------------------------------------------------------
private const val NOVELBUDDY_WEB = "https://novelbuddy.me"
private const val NOVELBUDDY_API = "https://api.novelbuddy.me"

internal suspend fun fetchNovelBuddyCatalogue(request: CatalogueRequest): CataloguePage =
    withContext(Dispatchers.IO) {
        val q = request.query.trim()
        val limit = 24
        val url =
            if (q.isNotEmpty()) {
                "$NOVELBUDDY_API/titles/search?page=${request.page}&limit=$limit&q=${Uri.encode(q.take(200))}"
            } else {
                "$NOVELBUDDY_API/titles/search?sort=popular&page=${request.page}&limit=$limit"
            }
        val obj = JSONObject(readHttpText(url))
        val data = obj.optJSONObject("data") ?: return@withContext CataloguePage(emptyList(), false)
        val items = data.optJSONArray("items") ?: return@withContext CataloguePage(emptyList(), false)
        val books =
            buildList {
                for (i in 0 until items.length()) {
                    val item = items.getJSONObject(i)
                    val title = item.optString("name").trim()
                    val rawUrl = item.optString("url").trim().replace("novelbuddy.com", "novelbuddy.me")
                    val fullUrl = fixAbsoluteUrl(NOVELBUDDY_WEB, rawUrl) ?: continue
                    if (title.isBlank()) continue
                    add(
                        CatalogueBook(
                            title = title,
                            author = "",
                            cover = fixAbsoluteUrl(NOVELBUDDY_WEB, item.optString("cover")),
                            url = fullUrl,
                            metadata = "Novel Buddy · Web Novel",
                            kind = "novel",
                            providerId = item.optString("id"),
                        ),
                    )
                }
            }
        CataloguePage(books, books.size >= limit)
    }

private fun loadNovelBuddyDetails(book: CatalogueBook): NovelDetails {
    val webUrl = book.url.replace("novelbuddy.com", "novelbuddy.me")
    val html = readHttpText(webUrl)
    val next = extractNextDataJson(html) ?: throw IOException("Unable to load Novel Buddy book data.")
    val manga =
        next.optJSONObject("props")?.optJSONObject("pageProps")?.optJSONObject("initialManga")
            ?: throw IOException("Missing initialManga metadata.")
    val id = manga.optString("id").ifBlank { book.providerId }
    val chaptersRoot = JSONObject(readHttpText("$NOVELBUDDY_API/titles/$id/chapters"))
    val rawCh = chaptersRoot.optJSONObject("data")?.optJSONArray("chapters") ?: JSONArray()
    val reversedList =
        buildList {
            for (i in rawCh.length() - 1 downTo 0) {
                val item = rawCh.getJSONObject(i)
                val name = item.optString("name").trim().ifBlank { "Chapter ${rawCh.length() - i}" }
                val rawUrl = item.optString("url").trim().replace("novelbuddy.com", "novelbuddy.me")
                val chUrl = fixAbsoluteUrl(NOVELBUDDY_WEB, rawUrl) ?: continue
                add(
                    RemoteChapter(
                        id = chUrl,
                        title = name,
                        url = chUrl,
                        number = (rawCh.length() - i).toString(),
                    ),
                )
            }
        }
    val authorsArr = manga.optJSONArray("authors")
    val author =
        buildList {
            if (authorsArr != null) {
                for (i in 0 until authorsArr.length()) {
                    authorsArr
                        .getJSONObject(i)
                        .optString("name")
                        .trim()
                        .takeIf { it.isNotBlank() }
                        ?.let(::add)
                }
            }
        }.joinToString(", ")
    val genresArr = manga.optJSONArray("genres")
    val tags =
        buildList {
            if (genresArr != null) {
                for (i in 0 until genresArr.length()) {
                    genresArr
                        .getJSONObject(i)
                        .optString("name")
                        .trim()
                        .takeIf { it.isNotBlank() }
                        ?.let(::add)
                }
            }
        }
    return NovelDetails(
        novelId = id,
        description = htmlToPlainText(manga.optString("summary")),
        chapters = reversedList,
        author = author.ifBlank { book.author },
        coverUrl = fixAbsoluteUrl(NOVELBUDDY_WEB, manga.optString("cover")) ?: book.cover,
        status = manga.optString("status").trim().replaceFirstChar { it.uppercase() },
        tags = tags,
        reviewsKey = id,
    )
}

private fun loadNovelBuddyReviews(
    bookId: String,
    page: Int,
): List<NovelReview> {
    val root = JSONObject(readHttpText("$NOVELBUDDY_API/comments/title/$bookId?page=$page&limit=15&sort=newest&skip_reactions=1"))
    val items = root.optJSONObject("data")?.optJSONArray("items") ?: return emptyList()
    return buildList {
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            val txt = htmlToPlainText(item.optString("content"))
            if (txt.isBlank()) continue
            val user = item.optJSONObject("user")
            add(
                NovelReview(
                    username = user?.optString("name")?.ifBlank { "Reader" } ?: "Reader",
                    body = txt,
                    date = item.optString("createdAt").replace("T", " ").take(16),
                    avatarUrl = fixAbsoluteUrl(NOVELBUDDY_WEB, user?.optString("avatar")),
                ),
            )
        }
    }
}

internal fun extractNovelBuddyChapterBody(html: String): String {
    val body =
        extractDivContentByIdOrClass(html, Regex("""<div[^>]*class=["'][^"']*novel-tts-content[^"']*["'][^>]*>""", RegexOption.IGNORE_CASE))
            ?: return "<p>Unable to extract chapter text.</p>"
    return sanitizeNovelChapterBody(body)
}

// ---------------------------------------------------------------------------
// 3. MVLEMPYR (https://www.mvlempyr.io)
// ---------------------------------------------------------------------------
private const val MVLEMPYR_WEB = "https://www.mvlempyr.io"
private const val MVLEMPYR_API = "https://chap.heliosarchive.online/"

private fun convertMvlempyrNovelId(id: BigInteger): BigInteger {
    val exponent = id
    val base = BigInteger.valueOf(7L)
    val modulus = BigInteger.valueOf(1999999997L)
    return base.modPow(exponent, modulus)
}

internal suspend fun fetchMvlempyrCatalogue(request: CatalogueRequest): CataloguePage =
    withContext(Dispatchers.IO) {
        val q = request.query.trim()
        val books = mutableListOf<CatalogueBook>()
        var hasNext = false
        if (q.isNotEmpty()) {
            val raw = readHttpText("${MVLEMPYR_API}wp-json/wp/v2/mvl-novels?per_page=1000&page=1")
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val item = arr.getJSONObject(i)
                val title = item.optString("name").trim()
                if (!title.contains(q, ignoreCase = true)) continue
                mvlempyrBookFromJson(item)?.let { books += it }
            }
        } else {
            val raw = readHttpText("${MVLEMPYR_API}wp-json/wp/v2/mvl-novels?per_page=36&page=${request.page}")
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                mvlempyrBookFromJson(arr.getJSONObject(i))?.let { books += it }
            }
            hasNext = books.size >= 36
        }
        CataloguePage(books, hasNext)
    }

private fun mvlempyrBookFromJson(item: JSONObject): CatalogueBook? {
    val name = item.optString("name").trim()
    val slug = item.optString("slug").trim()
    if (name.isBlank() || slug.isBlank()) return null
    val code =
        item
            .opt("novel-code")
            ?.toString()
            ?.trim()
            .orEmpty()
    val cover = if (code.isNotBlank()) "https://assets.mvlempyr.app/images/600/$code.webp" else null
    val avg = item.optDouble("average-review", 0.0)
    val chCount = item.optInt("total-chapters", 0)
    val meta =
        listOfNotNull(
            if (avg > 0.0) "★ %.1f".format(avg) else null,
            if (chCount > 0) "$chCount ch" else null,
            "MVLEMPYR",
        ).joinToString(" · ")
    return CatalogueBook(
        title = name,
        author = item.optString("author-name").trim(),
        cover = cover,
        url = "$MVLEMPYR_WEB/novel/$slug",
        metadata = meta,
        kind = "novel",
        providerId = code,
        rating = if (avg > 0.0) "★ %.2f".format(avg) else "",
    )
}

private fun loadMvlempyrDetails(book: CatalogueBook): NovelDetails {
    val html = readHttpText(book.url)
    val codeStr =
        Regex("""id=["']novel-code["'][^>]*>([^<]+)<""", RegexOption.IGNORE_CASE)
            .find(html)
            ?.groupValues
            ?.get(1)
            ?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: book.providerId
    val codeBig = codeStr.toBigIntegerOrNull() ?: throw IOException("MVLEMPYR novel code not found.")
    val convertedId = convertMvlempyrNovelId(codeBig)
    val chapters = mutableListOf<RemoteChapter>()
    var page = 1
    while (page <= 8) {
        val raw =
            runCatching { readHttpText("${MVLEMPYR_API}wp-json/wp/v2/posts?tags=$convertedId&per_page=500&page=$page") }.getOrNull()
                ?: break
        val arr = JSONArray(raw)
        if (arr.length() == 0) break
        for (i in 0 until arr.length()) {
            val post = arr.getJSONObject(i)
            val acf = post.optJSONObject("acf") ?: continue
            val chName = acf.optString("ch_name").trim().ifBlank { "Chapter" }
            val chNum =
                acf
                    .opt("chapter_number")
                    ?.toString()
                    ?.trim()
                    .orEmpty()
                    .ifBlank { "1" }
            val nCode =
                acf
                    .opt("novel_code")
                    ?.toString()
                    ?.trim()
                    .orEmpty()
                    .ifBlank { codeStr }
            val chUrl = "$MVLEMPYR_WEB/chapter/$nCode-$chNum"
            chapters +=
                RemoteChapter(
                    id = chUrl,
                    title = chName,
                    url = chUrl,
                    number = chNum,
                    dateOfRelease = post.optString("date").substringBefore('T'),
                )
        }
        if (arr.length() < 500) break
        page++
    }
    val ordered = chapters.reversed()
    val synopsis =
        extractDivContentByIdOrClass(html, Regex("""<div[^>]*class=["'][^"']*synopsis[^"']*["'][^>]*>""", RegexOption.IGNORE_CASE))
            ?.let(::htmlToPlainText)
            .orEmpty()
    val tags =
        Regex("""<[^>]*class=["'][^"']*genre-tags[^"']*["'][^>]*>([^<]+)</""", RegexOption.IGNORE_CASE)
            .findAll(html)
            .map { htmlToPlainText(it.groupValues[1]) }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()
    val status =
        Regex("""<[^>]*class=["'][^"']*novelstatustextlarge[^"']*["'][^>]*>([^<]+)<""", RegexOption.IGNORE_CASE)
            .find(html)
            ?.groupValues
            ?.get(1)
            ?.let(::htmlToPlainText)
            .orEmpty()
    val cover =
        Regex("""<img[^>]*class=["'][^"']*novel-image[^"']*["'][^>]*src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(html)
            ?.groupValues
            ?.get(1)
            ?: book.cover
    return NovelDetails(
        novelId = codeStr,
        description = synopsis,
        chapters = ordered,
        author = book.author,
        coverUrl = fixAbsoluteUrl(MVLEMPYR_WEB, cover),
        status = status,
        tags = tags,
    )
}

internal fun extractMvlempyrChapterBody(html: String): String {
    val container =
        extractDivContentByIdOrClass(html, Regex("""<div[^>]*id=["']chapter["'][^>]*>""", RegexOption.IGNORE_CASE))
            ?: return "<p>Unable to extract chapter text.</p>"
    val spanMatch =
        Regex("""<span\b[^>]*>(.*)</span>\s*$""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE)).find(container)
    return sanitizeNovelChapterBody(spanMatch?.groupValues?.get(1) ?: container)
}

// ---------------------------------------------------------------------------
// 4. NovelBin (https://novelping.com) — AllNovel family
// ---------------------------------------------------------------------------
private const val NOVELBIN_WEB = "https://novelping.com"

internal suspend fun fetchNovelBinCatalogue(request: CatalogueRequest): CataloguePage =
    withContext(Dispatchers.IO) {
        val q = request.query.trim()
        val url =
            if (q.isNotEmpty()) {
                "$NOVELBIN_WEB/search?keyword=${Uri.encode(q)}"
            } else {
                "$NOVELBIN_WEB/sort/hot?page=${request.page}"
            }
        val html = readHttpText(url)
        val rows = html.split("""<div class="row">""").drop(1)
        val books =
            rows.mapNotNull { chunk ->
                val titleMatch =
                    Regex(
                        """<h3[^>]*class=["'][^"']*(?:novel-title|truyen-title)[^"']*["'][^>]*>""" +
                            """\s*<a[^>]*href=["']([^"']+)["'][^>]*>([^<]+)</a>""",
                        RegexOption.IGNORE_CASE,
                    ).find(chunk)
                        ?: return@mapNotNull null
                val fullUrl = fixAbsoluteUrl(NOVELBIN_WEB, titleMatch.groupValues[1]) ?: return@mapNotNull null
                val title = decodeHtml(titleMatch.groupValues[2]).trim()
                val cover =
                    Regex("""<img[^>]+(?:src|data-src)=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                        .find(chunk)
                        ?.groupValues
                        ?.get(1)
                val author =
                    Regex(
                        """<span[^>]*class=["'][^"']*author[^"']*["'][^>]*>(.*?)</span>""",
                        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
                    ).find(chunk)
                        ?.groupValues
                        ?.get(1)
                        ?.let(::htmlToPlainText)
                        .orEmpty()
                CatalogueBook(
                    title = title,
                    author = author,
                    cover = fixAbsoluteUrl(NOVELBIN_WEB, cover),
                    url = fullUrl,
                    metadata = "NovelBin · Web Novel",
                    kind = "novel",
                )
            }
        val hasNext = q.isEmpty() && (html.contains("""rel="next"""") || html.contains("page=${request.page + 1}"))
        CataloguePage(books.distinctBy { it.url }, hasNext)
    }

private fun loadNovelBinDetails(novelUrl: String): NovelDetails {
    val html = readHttpText(novelUrl)
    val novelId =
        Regex("""data-novel-id=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
            .find(html)
            ?.groupValues
            ?.get(1)
            ?: throw IOException("Could not find NovelBin novel ID.")
    val meta = extractAllNovelMetadata(html, baseHost = NOVELBIN_WEB)
    val archiveHtml = readHttpText("$NOVELBIN_WEB/ajax/chapter-archive?novelId=$novelId")
    var chapters =
        Regex("""<option[^>]*value=["']([^"']+)["'][^>]*>([^<]*)</option>""", RegexOption.IGNORE_CASE)
            .findAll(archiveHtml)
            .mapIndexed { idx, m ->
                val fullUrl = fixAbsoluteUrl(NOVELBIN_WEB, m.groupValues[1]) ?: ""
                val title = decodeHtml(m.groupValues[2]).trim().ifBlank { "Chapter ${idx + 1}" }
                RemoteChapter(fullUrl, title, fullUrl, "${idx + 1}")
            }.filter { it.url.isNotBlank() }
            .toList()
    if (chapters.isEmpty()) {
        chapters =
            Regex("""<a[^>]*href=["']([^"']+)["'][^>]*>(.*?)</a>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                .findAll(archiveHtml)
                .mapIndexed { idx, m ->
                    val fullUrl = fixAbsoluteUrl(NOVELBIN_WEB, m.groupValues[1]) ?: ""
                    val title = htmlToPlainText(m.groupValues[2]).ifBlank { "Chapter ${idx + 1}" }
                    RemoteChapter(fullUrl, title, fullUrl, "${idx + 1}")
                }.filter { it.url.isNotBlank() }
                .toList()
    }
    return NovelDetails(
        novelId = novelId,
        description = meta.description,
        chapters = chapters,
        author = meta.author,
        coverUrl = meta.coverUrl,
        status = meta.status,
        rating = meta.rating,
        ratingCount = meta.ratingCount,
        tags = meta.tags,
        reviewsKey = novelUrl,
    )
}

private fun loadNovelBinReviews(
    novelUrl: String,
    page: Int,
): List<NovelReview> {
    val slug = slugFromUrl(novelUrl)
    val root =
        runCatching {
            JSONObject(
                readHttpText("$NOVELBIN_WEB/api-web/novels/$slug/comments?page=$page&limit=15&sort=most-liked&scope=novel"),
            )
        }.getOrNull() ?: return emptyList()
    val items = root.optJSONArray("items") ?: return emptyList()
    return buildList {
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            val txt = htmlToPlainText(item.optString("content"))
            if (txt.isBlank()) continue
            val user = item.optJSONObject("user")
            add(
                NovelReview(
                    username = user?.optString("account")?.ifBlank { "Reader" } ?: "Reader",
                    body = txt,
                    date = item.optString("created_date").take(16),
                    avatarUrl = fixAbsoluteUrl(NOVELBIN_WEB, user?.optString("avatar")),
                    containsSpoilers = item.optBoolean("isSpoiler", false),
                ),
            )
        }
    }
}

// ---------------------------------------------------------------------------
// 5 & 6. FreeWebNovel & LibRead (FreewebnovelAPI family)
// ---------------------------------------------------------------------------
internal suspend fun fetchFreeWebNovelCatalogue(request: CatalogueRequest): CataloguePage =
    fetchFreeWebNovelFamilyCatalogue(request, baseHost = "https://freewebnovel.com", isLibRead = false)

internal suspend fun fetchLibReadCatalogue(request: CatalogueRequest): CataloguePage =
    fetchFreeWebNovelFamilyCatalogue(request, baseHost = "https://libread.com", isLibRead = true)

private suspend fun fetchFreeWebNovelFamilyCatalogue(
    request: CatalogueRequest,
    baseHost: String,
    isLibRead: Boolean,
): CataloguePage =
    withContext(Dispatchers.IO) {
        val q = request.query.trim()
        val html =
            if (q.isNotEmpty() && isLibRead) {
                val form = "searchkey=${URLEncoder.encode(q, "UTF-8")}".toByteArray(Charsets.UTF_8)
                String(
                    readHttpBytes(
                        "$baseHost/search",
                        method = "POST",
                        requestBody = form,
                        contentType = "application/x-www-form-urlencoded",
                        headers = mapOf("Referer" to baseHost, "X-Requested-With" to "XMLHttpRequest"),
                    ),
                    Charsets.UTF_8,
                )
            } else if (q.isNotEmpty()) {
                val encoded = Uri.encode(q).replace("%20", "+")
                readHttpText("$baseHost/search?keyword=$encoded", headers = mapOf("Referer" to baseHost))
            } else {
                val path = if (isLibRead) "/sort/latest-release/${request.page}" else "/sort/most-popular/${request.page}"
                readHttpText("$baseHost$path")
            }
        val rows = html.split("""<div class="li-row">""").drop(1)
        val books =
            rows.mapNotNull { chunk ->
                val linkMatch =
                    Regex(
                        """<h3[^>]*class=["'][^"']*tit[^"']*["'][^>]*>\s*<a[^>]*href=["']([^"']+)["'][^>]*title=["']([^"']+)["']""",
                        RegexOption.IGNORE_CASE,
                    ).find(chunk)
                        ?: Regex(
                            """<h3[^>]*class=["'][^"']*tit[^"']*["'][^>]*>\s*<a[^>]*href=["']([^"']+)["'][^>]*>(.*?)</a>""",
                            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
                        ).find(chunk)
                        ?: return@mapNotNull null
                val fullUrl = fixAbsoluteUrl(baseHost, linkMatch.groupValues[1]) ?: return@mapNotNull null
                val title = htmlToPlainText(linkMatch.groupValues[2])
                if (title.isBlank()) return@mapNotNull null
                val cover =
                    Regex("""<img[^>]+src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                        .find(chunk)
                        ?.groupValues
                        ?.get(1)
                        ?: Regex("""srcset=["']([^"'\s]+)""", RegexOption.IGNORE_CASE).find(chunk)?.groupValues?.get(1)
                CatalogueBook(
                    title = title,
                    author = "",
                    cover = fixAbsoluteUrl(baseHost, cover),
                    url = fullUrl,
                    metadata = if (isLibRead) "LibRead · Web Novel" else "FreeWebNovel · Web Novel",
                    kind = "novel",
                )
            }
        val hasNext = q.isEmpty() && books.size >= 15
        CataloguePage(books.distinctBy { it.url }, hasNext)
    }

private fun loadFreeWebNovelFamilyDetails(
    novelUrl: String,
    isLibRead: Boolean,
): NovelDetails {
    val baseHost = if (isLibRead) "https://libread.com" else "https://freewebnovel.com"
    val secondHost = "https://freewebnovel.com"
    val html = readHttpText(novelUrl)
    val aid =
        Regex("""data-articleid=["'](\d+)["']""", RegexOption.IGNORE_CASE).find(html)?.groupValues?.get(1)
            ?: Regex("""/(\d+)s\.jpg""", RegexOption.IGNORE_CASE).find(html)?.groupValues?.get(1)
            ?: throw IOException("Could not find novel ID on page.")
    val slugPart = slugFromUrl(novelUrl).removeSuffix(".html")
    val acode = if (isLibRead) slugPart.substringBeforeLast("-") else slugPart
    val form = "aid=$aid&acode=${URLEncoder.encode(acode, "UTF-8")}&cid=1".toByteArray(Charsets.UTF_8)
    val chJson =
        JSONObject(
            String(
                readHttpBytes(
                    "$secondHost/api/chapterlist.php",
                    method = "POST",
                    requestBody = form,
                    contentType = "application/x-www-form-urlencoded",
                    headers = mapOf("Referer" to secondHost, "X-Requested-With" to "XMLHttpRequest"),
                ),
                Charsets.UTF_8,
            ),
        )
    val optHtml = chJson.optString("html")
    val chapters =
        Regex("""<option[^>]*value=["']([^"']+)["'][^>]*>([^<]*)</option>""", RegexOption.IGNORE_CASE)
            .findAll(optHtml)
            .mapIndexed { idx, m ->
                val chSlug = m.groupValues[1].trimEnd('/').substringAfterLast('/')
                val chUrl = "$secondHost/novel/$acode/$chSlug"
                RemoteChapter(
                    id = chUrl,
                    title = decodeHtml(m.groupValues[2]).trim().ifBlank { "Chapter ${idx + 1}" },
                    url = chUrl,
                    number = "${idx + 1}",
                )
            }.toList()
    val author =
        Regex("""href=["']/author/[^"']*["'][^>]*>([^<]+)</a>""", RegexOption.IGNORE_CASE)
            .find(html)
            ?.groupValues
            ?.get(1)
            ?.let(::htmlToPlainText)
            .orEmpty()
    val synopsis =
        extractDivContentByIdOrClass(html, Regex("""<div[^>]*class=["'][^"']*inner[^"']*["'][^>]*>""", RegexOption.IGNORE_CASE))
            ?.let(::htmlToPlainText)
            .orEmpty()
    val coverRaw =
        Regex(
            """<div[^>]*class=["'][^"']*pic[^"']*["'][^>]*>.*?<img[^>]*src=["']([^"']+)["']""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        ).find(html)
            ?.groupValues
            ?.get(1)
    val scoreMatch = Regex("""(\d+(?:\.\d+)?)\s*/\s*5\s*\(\s*(\d+)\s*votes?\)""", RegexOption.IGNORE_CASE).find(html)
    val tagsChunk =
        Regex("""glyphicon-th-list.*?<span[^>]*>(.*?)</span>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .find(html)
            ?.groupValues
            ?.get(1)
            .orEmpty()
    val tags =
        htmlToPlainText(tagsChunk)
            .split(',')
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
    val status =
        Regex(
            """<span[^>]*class=["']s1 s[23]["'][^>]*>.*?<a[^>]*>([^<]+)</a>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        ).find(html)
            ?.groupValues
            ?.get(1)
            ?.let(::htmlToPlainText)
            .orEmpty()
    return NovelDetails(
        novelId = aid,
        description = synopsis,
        chapters = chapters,
        author = author,
        coverUrl = fixAbsoluteUrl(baseHost, coverRaw),
        status = status,
        rating = scoreMatch?.groupValues?.get(1)?.toFloatOrNull(),
        ratingCount = scoreMatch?.groupValues?.get(2)?.toIntOrNull() ?: 0,
        tags = tags,
        reviewsKey = aid,
    )
}

private fun loadFreeWebNovelReviews(
    baseHost: String,
    aid: String,
    page: Int,
): List<NovelReview> {
    val form = "action=list&articleid=$aid&chapterid=0&page=$page".toByteArray(Charsets.UTF_8)
    val obj =
        runCatching {
            JSONObject(
                String(
                    readHttpBytes(
                        "$baseHost/api/comments.php",
                        method = "POST",
                        requestBody = form,
                        contentType = "application/x-www-form-urlencoded",
                    ),
                    Charsets.UTF_8,
                ),
            )
        }.getOrNull() ?: return emptyList()
    val list = obj.optJSONObject("data")?.optJSONArray("data_list") ?: return emptyList()
    return buildList {
        for (i in 0 until list.length()) {
            val item = list.getJSONObject(i)
            val txt = htmlToPlainText(item.optString("content"))
            if (txt.isBlank()) continue
            val user = item.optJSONObject("user_info")
            add(
                NovelReview(
                    username = user?.optString("nickname")?.ifBlank { "Reader" } ?: "Reader",
                    body = txt,
                    date = item.optString("created_at").take(16),
                    avatarUrl = fixAbsoluteUrl(baseHost, user?.optString("picture")),
                ),
            )
        }
    }
}

internal fun extractFreeWebNovelChapterBody(html: String): String {
    val raw =
        extractDivContentByIdOrClass(html, Regex("""<div[^>]*id=["']article["'][^>]*>""", RegexOption.IGNORE_CASE))
            ?: extractDivContentByIdOrClass(html, Regex("""<div[^>]*class=["']txt\b[^"']*["'][^>]*>""", RegexOption.IGNORE_CASE))
            ?: return "<p>Unable to extract chapter text.</p>"
    return sanitizeNovelChapterBody(raw)
        .replace(
            Regex(
                """<div[^>]*class=["'][^"']*(?:slot-frame|reader-ad-skip|notice-text)[^"']*["'][^>]*>.*?</div>""",
                setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
            ),
            "",
        ).replace("New novel chapters are published on Freewebnovel.com.", "")
        .replace("The source of this content is Freewebnᴏvel.com.", "")
}

// ---------------------------------------------------------------------------
// 7. Bright Novel (https://brightnovels.com)
// ---------------------------------------------------------------------------
private const val BRIGHT_BASE = "https://brightnovels.com"

internal suspend fun fetchBrightNovelCatalogue(request: CatalogueRequest): CataloguePage =
    withContext(Dispatchers.IO) {
        val q = request.query.trim()
        val seriesArr =
            if (q.isNotEmpty()) {
                JSONObject(readHttpText("$BRIGHT_BASE/api/search?query=${Uri.encode(q)}"))
                    .optJSONObject("data")
                    ?.optJSONArray("series") ?: JSONArray()
            } else {
                val html = readHttpText("$BRIGHT_BASE/series?page=${request.page}")
                val pageJson = extractInertiaDataPage(html) ?: return@withContext CataloguePage(emptyList(), false)
                pageJson.optJSONObject("props")?.optJSONObject("seriesList")?.optJSONArray("data") ?: JSONArray()
            }
        val books =
            buildList {
                for (i in 0 until seriesArr.length()) {
                    val item = seriesArr.getJSONObject(i)
                    val title = item.optString("title").trim()
                    val slug = item.optString("slug").trim().replace(" ", "-")
                    if (title.isBlank() || slug.isBlank()) continue
                    val cover = item.optJSONObject("cover")?.optString("url")
                    add(
                        CatalogueBook(
                            title = title,
                            author = item.optJSONObject("user")?.optString("username").orEmpty(),
                            cover = fixAbsoluteUrl(BRIGHT_BASE, cover),
                            url = "$BRIGHT_BASE/series/$slug",
                            metadata =
                                listOf(
                                    item.optString("story_state").replaceFirstChar {
                                        it.uppercase()
                                    },
                                    "Bright Novel",
                                ).filter { it.isNotBlank() }.joinToString(" · "),
                            kind = "novel",
                            providerId = slug,
                        ),
                    )
                }
            }
        CataloguePage(books, q.isEmpty() && books.size >= 15)
    }

private fun loadBrightNovelDetails(novelUrl: String): NovelDetails {
    val html = readHttpText(novelUrl)
    val json = extractInertiaDataPage(html) ?: throw IOException("Unable to parse Bright Novel data.")
    val series = json.optJSONObject("props")?.optJSONObject("series") ?: throw IOException("Missing series payload.")
    val slug = series.optString("slug").trim()
    val seriesId = series.optInt("id", 0)
    val chObj = JSONObject(readHttpText("$BRIGHT_BASE/series/$slug/chapters/free?loaded=0&sort_order=desc"))
    val arr = chObj.optJSONArray("chapters") ?: JSONArray()
    val chapters =
        buildList {
            for (i in arr.length() - 1 downTo 0) {
                val ch = arr.getJSONObject(i)
                val chSlug = ch.optString("slug").trim()
                val chTitle = ch.optString("name").trim().ifBlank { "Chapter ${arr.length() - i}" }
                val chUrl = "$BRIGHT_BASE/series/$slug/$chSlug"
                add(
                    RemoteChapter(
                        id = chUrl,
                        title = chTitle,
                        url = chUrl,
                        number = (arr.length() - i).toString(),
                        dateOfRelease = ch.optString("updated_at").substringBefore('T'),
                    ),
                )
            }
        }
    val genres = series.optJSONArray("genres")
    val tags =
        buildList {
            if (genres != null) {
                for (i in 0 until genres.length()) {
                    genres
                        .getJSONObject(i)
                        .optString("name")
                        .trim()
                        .takeIf { it.isNotBlank() }
                        ?.let(::add)
                }
            }
        }
    return NovelDetails(
        novelId = if (seriesId > 0) seriesId.toString() else slug,
        description = htmlToPlainText(series.optString("description")),
        chapters = chapters,
        author = series.optJSONObject("user")?.optString("username").orEmpty(),
        coverUrl = fixAbsoluteUrl(BRIGHT_BASE, series.optJSONObject("cover")?.optString("url")),
        status = series.optString("story_state").trim().replaceFirstChar { it.uppercase() },
        tags = tags,
        reviewsKey = if (seriesId > 0) seriesId.toString() else "",
    )
}

private fun loadBrightNovelReviews(
    seriesId: String,
    page: Int,
): List<NovelReview> {
    val root =
        runCatching { JSONObject(readHttpText("$BRIGHT_BASE/comments/series/$seriesId?page=$page")) }.getOrNull() ?: return emptyList()
    val data = root.optJSONArray("data") ?: return emptyList()
    return buildList {
        for (i in 0 until data.length()) {
            val item = data.getJSONObject(i)
            val txt = htmlToPlainText(item.optString("content"))
            if (txt.isBlank()) continue
            val user = item.optJSONObject("user")
            add(
                NovelReview(
                    username = user?.optString("username")?.ifBlank { "Reader" } ?: "Reader",
                    body = txt,
                    date = item.optString("created_at").substringBefore('T'),
                    avatarUrl = fixAbsoluteUrl(BRIGHT_BASE, user?.optString("avatar")),
                ),
            )
        }
    }
}

internal fun extractBrightNovelChapterBody(html: String): String {
    val json = extractInertiaDataPage(html) ?: return "<p>Unable to extract chapter text.</p>"
    val content =
        json
            .optJSONObject("props")
            ?.optJSONObject("chapter")
            ?.optString("content")
            .orEmpty()
    return if (content.isBlank()) "<p>Unable to extract chapter text.</p>" else sanitizeNovelChapterBody(content)
}

// ---------------------------------------------------------------------------
// 8. WuxiaClick (https://wuxia.click)
// ---------------------------------------------------------------------------
private const val WUXIACLICK_BASE = "https://wuxia.click"

internal suspend fun fetchWuxiaClickCatalogue(request: CatalogueRequest): CataloguePage =
    withContext(Dispatchers.IO) {
        val q = request.query.trim()
        val url =
            if (q.isNotEmpty()) {
                "$WUXIACLICK_BASE/search/${Uri.encode(q)}"
            } else {
                "$WUXIACLICK_BASE/browse?order_by=num_of_chaps&page=${request.page}"
            }
        val html = readHttpText(url)
        val cards =
            Regex("""<a\b[^>]*href=["'](/novel/[^"']+)["'][^>]*>(.*?)</a>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                .findAll(html)
                .mapNotNull { match ->
                    val href = match.groupValues[1]
                    val inner = match.groupValues[2]
                    val title =
                        Regex("""<h3[^>]*>(.*?)</h3>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                            .find(inner)
                            ?.groupValues
                            ?.get(1)
                            ?.let(::htmlToPlainText)
                            ?.takeIf { it.isNotBlank() }
                            ?: return@mapNotNull null
                    val img =
                        Regex("""<img[^>]*src=["']([^"']+)["']""", RegexOption.IGNORE_CASE)
                            .find(inner)
                            ?.groupValues
                            ?.get(1)
                    CatalogueBook(
                        title = title,
                        author = "",
                        cover = fixAbsoluteUrl(WUXIACLICK_BASE, img),
                        url = "$WUXIACLICK_BASE$href",
                        metadata = "WuxiaClick · Web Novel",
                        kind = "novel",
                    )
                }.toList()
        CataloguePage(cards.distinctBy { it.url }, q.isEmpty() && cards.size >= 16)
    }

private fun loadWuxiaClickDetails(novelUrl: String): NovelDetails {
    val html = readHttpText(novelUrl)
    val next = extractNextDataJson(html) ?: throw IOException("Unable to load WuxiaClick data.")
    val novel =
        next.optJSONObject("props")?.optJSONObject("pageProps")?.optJSONObject("novel")
            ?: throw IOException("Missing novel metadata.")
    val slug = novel.optString("slug").trim().ifBlank { slugFromUrl(novelUrl) }
    val count = novel.optInt("chapterCount", 0)
    val chapters =
        (1..count).map { num ->
            val chUrl = "$WUXIACLICK_BASE/chapter/$slug-$num"
            RemoteChapter(chUrl, "Chapter $num", chUrl, num.toString())
        }
    val genres = novel.optJSONArray("genres")
    val tagsArr = novel.optJSONArray("tags")
    val allTags =
        buildList {
            if (genres !=
                null
            ) {
                for (i in 0 until genres.length()) {
                    genres
                        .getJSONObject(
                            i,
                        ).optString("name")
                        .trim()
                        .takeIf { it.isNotBlank() }
                        ?.let(::add)
                }
            }
            if (tagsArr !=
                null
            ) {
                for (i in 0 until tagsArr.length()) {
                    tagsArr
                        .getJSONObject(
                            i,
                        ).optString("name")
                        .trim()
                        .takeIf { it.isNotBlank() }
                        ?.let(::add)
                }
            }
        }.distinct()
    val coverKey = novel.optString("coverKey").trim()
    val cover =
        if (coverKey.isNotBlank()) "https://cdn.wuxiaworld.eu/$coverKey-480.webp" else null
    val idNum = novel.optInt("id", 0)
    return NovelDetails(
        novelId = if (idNum > 0) idNum.toString() else slug,
        description = htmlToPlainText(novel.optString("description")),
        chapters = chapters,
        author = novel.optJSONObject("author")?.optString("name").orEmpty(),
        coverUrl = cover,
        status = novel.optString("status").lowercase().replaceFirstChar { it.uppercase() },
        tags = allTags,
        reviewsKey = if (idNum > 0) idNum.toString() else "",
    )
}

private fun loadWuxiaClickReviews(
    novelId: String,
    page: Int,
): List<NovelReview> {
    if (page > 1) return emptyList()
    val inputJson = """{"0":{"json":{"novelId":$novelId,"sort":"helpful","rating":null,"limit":15,"direction":"forward"}}}"""
    val raw =
        runCatching { readHttpText("$WUXIACLICK_BASE/api/trpc/review.list?batch=1&input=${Uri.encode(inputJson)}") }.getOrNull()
            ?: return emptyList()
    val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
    val items =
        arr
            .optJSONObject(0)
            ?.optJSONObject("result")
            ?.optJSONObject("data")
            ?.optJSONObject("json")
            ?.optJSONArray("items")
            ?: return emptyList()
    return buildList {
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            val txt = htmlToPlainText(item.optString("bodyHtml"))
            if (txt.isBlank()) continue
            val author = item.optJSONObject("author")
            add(
                NovelReview(
                    username = author?.optString("name")?.ifBlank { "Reader" } ?: "Reader",
                    body = txt,
                    date = item.optString("createdAt").substringBefore('T'),
                    rating = item.optDouble("rating", 0.0).takeIf { it > 0 }?.toFloat(),
                    avatarUrl = author?.optString("avatar")?.takeIf { it.isNotBlank() && it != "null" },
                    containsSpoilers = item.optBoolean("isSpoiler", false),
                ),
            )
        }
    }
}

internal fun extractWuxiaClickChapterBody(html: String): String {
    val body =
        extractDivContentByIdOrClass(html, Regex("""<div[^>]*class=["'][^"']*chapter-content[^"']*["'][^>]*>""", RegexOption.IGNORE_CASE))
            ?: extractDivContentByIdOrClass(html, Regex("""<div[^>]*class=["'][^"']*prose[^"']*["'][^>]*>""", RegexOption.IGNORE_CASE))
            ?: Regex(
                """<article\b[^>]*>(.*?)</article>""",
                setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
            ).find(html)?.groupValues?.get(1)
            ?: return "<p>Unable to extract chapter text.</p>"
    return sanitizeNovelChapterBody(body)
}

// ---------------------------------------------------------------------------
// 9. PawRead (https://pawread.com)
// ---------------------------------------------------------------------------
private const val PAWREAD_BASE = "https://pawread.com"

internal suspend fun fetchPawReadCatalogue(request: CatalogueRequest): CataloguePage =
    withContext(Dispatchers.IO) {
        val q = request.query.trim()
        val url =
            if (q.isNotEmpty()) {
                "$PAWREAD_BASE/search/?keywords=${Uri.encode(q)}"
            } else {
                "$PAWREAD_BASE/list/all-All/update/?page=${request.page}"
            }
        val html = readHttpText(url)
        val chunks = html.split("""list-comic-thumbnail""").drop(1)
        val books =
            chunks.mapNotNull { chunk ->
                val link =
                    Regex(
                        """class=["']caption["'][^>]*>.*?<h3[^>]*>\s*<a[^>]*href=["']([^"']+)["'][^>]*>(.*?)</a>""",
                        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
                    ).find(chunk)
                        ?: Regex("""<a[^>]*href=["'](/novel/[^"']+)["'][^>]*>""", RegexOption.IGNORE_CASE).find(chunk)
                        ?: return@mapNotNull null
                val href = link.groupValues[1]
                val title =
                    link.groupValues
                        .getOrNull(2)
                        ?.let(::htmlToPlainText)
                        ?.takeIf { it.isNotBlank() }
                        ?: Regex("""<h3[^>]*>(.*?)</h3>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                            .find(chunk)
                            ?.groupValues
                            ?.get(1)
                            ?.let(::htmlToPlainText)
                        ?: return@mapNotNull null
                val img = Regex("""<img[^>]*src=["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(chunk)?.groupValues?.get(1)
                CatalogueBook(
                    title = title,
                    author = "",
                    cover = fixAbsoluteUrl(PAWREAD_BASE, img),
                    url = fixAbsoluteUrl(PAWREAD_BASE, href) ?: return@mapNotNull null,
                    metadata = "PawRead · Web Novel",
                    kind = "novel",
                )
            }
        CataloguePage(books.distinctBy { it.url }, q.isEmpty() && books.size >= 15)
    }

private fun loadPawReadDetails(novelUrl: String): NovelDetails {
    val html = readHttpText(novelUrl)
    val prefix = "${novelUrl.trimEnd('/')}/"
    val chapters =
        Regex(
            """<div[^>]*class=["'][^"']*item-box[^"']*["'][^>]*onclick=["'][^"']*'(\d+)'[^"']*["'][^>]*>(.*?)</div>\s*</div>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        ).findAll(html)
            .mapIndexedNotNull { idx, m ->
                val chId = m.groupValues[1]
                val block = m.groupValues[2]
                if ("<svg" in block) return@mapIndexedNotNull null
                val title =
                    Regex(
                        """<span[^>]*class=["'][^"']*c_title[^"']*["'][^>]*>(.*?)</span>""",
                        setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
                    ).find(block)
                        ?.groupValues
                        ?.get(1)
                        ?.let(::htmlToPlainText)
                        ?.takeIf { it.isNotBlank() }
                        ?: "Chapter ${idx + 1}"
                val chUrl = "$prefix$chId.html"
                RemoteChapter(chId, title, chUrl, "${idx + 1}")
            }.toList()
            .let { parsed ->
                if (parsed.isNotEmpty()) {
                    parsed
                } else {
                    Regex("""onclick=["'][^"']*'(\d+)'[^"']*["']""")
                        .findAll(html)
                        .mapIndexed { idx, m ->
                            val chId = m.groupValues[1]
                            val chUrl = "$prefix$chId.html"
                            RemoteChapter(chId, "Chapter ${idx + 1}", chUrl, "${idx + 1}")
                        }.distinctBy { it.id }
                        .toList()
                }
            }
    val synopsis =
        Regex("""id=["']simple-des["'][^>]*>(.*?)</div>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .find(html)
            ?.groupValues
            ?.get(1)
            ?.let(::htmlToPlainText)
            .orEmpty()
    val tags =
        Regex("""<a[^>]*class=["'][^"']*btn[^"']*["'][^>]*>#?\s*([^<]+)</a>""", RegexOption.IGNORE_CASE)
            .findAll(html)
            .map { htmlToPlainText(it.groupValues[1]).removePrefix("#").trim() }
            .filter { it.isNotBlank() }
            .distinct()
            .toList()
    val views =
        Regex("""(\d+)\s*Views""", RegexOption.IGNORE_CASE)
            .find(html)
            ?.groupValues
            ?.get(1)
            ?.toIntOrNull()
    val score =
        Regex(
            """class=["']comic-score["'][^>]*>.*?<span[^>]*>.*?</span>\s*<span[^>]*>([^<]+)</span>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        ).find(html)?.groupValues?.get(1)?.trim()?.toFloatOrNull()
    val votes =
        Regex("""id=["']scoreCount["'][^>]*>(\d+)<""")
            .find(html)
            ?.groupValues
            ?.get(1)
            ?.toIntOrNull() ?: 0
    val cover =
        Regex("""image:url\(([^)]+)\)""")
            .find(html)
            ?.groupValues
            ?.get(1)
            ?.trim('"', '\'', ' ')
    val novelId =
        Regex("""name=["']novel_id["'][^>]*value=["'](\d+)["']""")
            .find(html)
            ?.groupValues
            ?.get(1)
            .orEmpty()
    return NovelDetails(
        novelId = novelId.ifBlank { slugFromUrl(novelUrl) },
        description = synopsis,
        chapters = chapters,
        coverUrl = fixAbsoluteUrl(PAWREAD_BASE, cover),
        rating = score,
        ratingCount = votes,
        views = views,
        tags = tags,
        reviewsKey = novelId,
    )
}

private fun loadPawReadReviews(novelId: String): List<NovelReview> {
    val root =
        runCatching {
            JSONObject(readHttpText("https://api.pawread.com/user/review/list?access-token=undefined&novel_id=$novelId&chapter_id=0"))
        }.getOrNull()
            ?: return emptyList()
    val items = root.optJSONArray("items") ?: return emptyList()
    return buildList {
        for (i in 0 until items.length()) {
            val item = items.getJSONObject(i)
            val contentArr = item.optJSONArray("content") ?: continue
            val text =
                (0 until contentArr.length()).joinToString("\n") { idx -> contentArr.optString(idx) }.trim()
            if (text.isBlank()) continue
            val user = item.optJSONObject("user")
            add(
                NovelReview(
                    username = user?.optString("username")?.ifBlank { "Reader" } ?: "Reader",
                    body = text,
                    date = item.optString("created_at").take(16),
                    rating = item.optDouble("rating", 0.0).takeIf { it > 0 }?.toFloat(),
                    avatarUrl = fixAbsoluteUrl(PAWREAD_BASE, user?.optString("avatar")),
                ),
            )
        }
    }
}

internal fun extractPawReadChapterBody(html: String): String {
    val body =
        extractDivContentByIdOrClass(html, Regex("""<div[^>]*id=["']chapter_item["'][^>]*>""", RegexOption.IGNORE_CASE))
            ?: return "<p>Unable to extract chapter text.</p>"
    return sanitizeNovelChapterBody(body)
}

// ---------------------------------------------------------------------------
// 10. ReadNovelFreeBook (https://readonlinefreebook.com)
// ---------------------------------------------------------------------------
private const val ROFB_BASE = "https://readonlinefreebook.com"

internal suspend fun fetchReadNovelFreeBookCatalogue(request: CatalogueRequest): CataloguePage =
    withContext(Dispatchers.IO) {
        val q = request.query.trim()
        val url =
            if (q.isNotEmpty()) {
                "$ROFB_BASE/index/search/q/${Uri.encode(q)}"
            } else if (request.page > 1) {
                "$ROFB_BASE/fantasy-c1/p/${request.page}"
            } else {
                "$ROFB_BASE/fantasy-c1"
            }
        val html = readHttpText(url)
        val blocks = html.split("""<div class="item">""").drop(1)
        val books =
            blocks.mapNotNull { chunk ->
                val href =
                    Regex("""<a[^>]*href=["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(chunk)?.groupValues?.get(1)
                        ?: return@mapNotNull null
                val title =
                    Regex("""<div[^>]*class=["']title["'][^>]*>(.*?)</div>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
                        .find(chunk)
                        ?.groupValues
                        ?.get(1)
                        ?.let(::htmlToPlainText)
                        ?.takeIf { it.isNotBlank() }
                        ?: return@mapNotNull null
                val img = Regex("""<img[^>]*src=["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(chunk)?.groupValues?.get(1)
                CatalogueBook(
                    title = title,
                    author = "",
                    cover = fixAbsoluteUrl(ROFB_BASE, img),
                    url = fixAbsoluteUrl(ROFB_BASE, href) ?: return@mapNotNull null,
                    metadata = "ReadNovelFreeBook · Completed",
                    kind = "novel",
                )
            }
        CataloguePage(books.distinctBy { it.url }, q.isEmpty() && books.size >= 12)
    }

private fun loadReadNovelFreeBookDetails(novelUrl: String): NovelDetails {
    val html = readHttpText(novelUrl)
    val tableBlock =
        Regex(
            """<div[^>]*class=["'][^"']*list_chapter[^"']*["'][^>]*>(.*?)</table>""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        ).find(html)
            ?.groupValues
            ?.get(1)
            .orEmpty()
    val chapters =
        Regex("""<a[^>]*href=["']([^"']+)["'][^>]*>(.*?)</a>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .findAll(tableBlock)
            .mapIndexed { idx, m ->
                val chUrl = fixAbsoluteUrl(ROFB_BASE, m.groupValues[1]) ?: ""
                val title = htmlToPlainText(m.groupValues[2]).ifBlank { "Chapter ${idx + 1}" }
                RemoteChapter(chUrl, title, chUrl, "${idx + 1}")
            }.filter { it.url.isNotBlank() }
            .toList()
    val synopsis =
        Regex("""<div[^>]*class=["']des_novel["'][^>]*>(.*?)</div>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .find(html)
            ?.groupValues
            ?.get(1)
            ?.let(::htmlToPlainText)
            .orEmpty()
    val author =
        Regex("""Author.*?<a[^>]*>([^<]+)</a>""", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
            .find(html)
            ?.groupValues
            ?.get(1)
            ?.let(::htmlToPlainText)
            .orEmpty()
    val cover =
        Regex(
            """<div[^>]*class=["']images["'][^>]*>.*?<img[^>]*src=["']([^"']+)["']""",
            setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE),
        ).find(html)
            ?.groupValues
            ?.get(1)
    return NovelDetails(
        novelId = slugFromUrl(novelUrl),
        description = synopsis,
        chapters = chapters,
        author = author,
        coverUrl = fixAbsoluteUrl(ROFB_BASE, cover),
        status = "Completed",
    )
}

internal fun extractReadNovelFreeBookChapterBody(html: String): String {
    val body =
        extractDivContentByIdOrClass(html, Regex("""<div[^>]*class=["']content_novel["'][^>]*>""", RegexOption.IGNORE_CASE))
            ?: return "<p>Unable to extract chapter text.</p>"
    return sanitizeNovelChapterBody(body)
}

// ---------------------------------------------------------------------------
// 11. Project Gutenberg (https://www.gutenberg.org) — OPDS Atom + direct EPUB
// ---------------------------------------------------------------------------
private const val GUTENBERG_BASE = "https://www.gutenberg.org"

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

private fun slugFromUrl(url: String): String = url.trimEnd('/').substringAfterLast('/')
