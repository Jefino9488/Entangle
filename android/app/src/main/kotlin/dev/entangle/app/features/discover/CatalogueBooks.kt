package dev.entangle.app.features.discover

import android.net.Uri
import androidx.core.net.toUri
import dev.entangle.app.domain.DocumentFormats
import dev.entangle.app.domain.formatBinarySize
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

internal data class CatalogueBook(
    val title: String,
    val author: String,
    val cover: String?,
    val url: String,
    val metadata: String = "",
    val downloadPage: String? = null,
    val kind: String = "book",
    val providerId: String = "",
    val iaIdentifiers: List<String> = emptyList(),
    val directFile: CatalogueFile? = null,
    val formatLabel: String = "",
    val fileSizeLabel: String = "",
    val rating: String = "",
    val year: String = "",
    val language: String = "",
    val publisher: String = "",
)

internal data class CataloguePage(
    val books: List<CatalogueBook>,
    val hasNext: Boolean,
    val needsLogin: Boolean = false,
    val needsChallenge: Boolean = false,
)

internal data class CatalogueFile(
    val url: String,
    val filename: String,
    val label: String = "",
)

internal suspend fun archiveBooks(request: CatalogueRequest): CataloguePage {
    val uri =
        "https://archive.org/advancedsearch.php"
            .toUri()
            .buildUpon()
            .appendQueryParameter("q", request.archiveQuery())
            .appendQueryParameter("output", "json")
            .appendQueryParameter("rows", "30")
            .appendQueryParameter("page", request.page.toString())
    listOf("identifier", "title", "creator", "language").forEach { uri.appendQueryParameter("fl[]", it) }
    if (request.query.isBlank()) uri.appendQueryParameter("sort[]", "downloads desc")
    return withContext(Dispatchers.IO) {
        val response = readArchiveJson(uri.build()).getJSONObject("response")
        val docs = response.getJSONArray("docs")
        val books =
            buildList {
                for (i in 0 until docs.length()) {
                    val row = docs.getJSONObject(i)
                    val id = Uri.encode(row.getString("identifier"))
                    val authors = row.optJSONArray("creator")
                    val creator =
                        authors?.let { (0 until it.length()).joinToString(", ") { idx -> authors.optString(idx) } }
                            ?: row.optString("creator")
                    add(
                        CatalogueBook(
                            title = row.getString("title"),
                            author = creator,
                            cover = "https://archive.org/services/img/$id",
                            url = "https://archive.org/details/$id",
                            metadata = row.optString("language"),
                            providerId = id,
                        ),
                    )
                }
            }
        CataloguePage(books, response.getInt("start") + docs.length() < response.getInt("numFound"))
    }
}

internal suspend fun archiveFiles(book: CatalogueBook): List<CatalogueFile> =
    withContext(Dispatchers.IO) {
        val id = requireNotNull(book.url.toUri().lastPathSegment)
        archiveFilesForId(id, book.title)
    }

internal suspend fun archiveFilesForId(
    id: String,
    title: String,
): List<CatalogueFile> =
    withContext(Dispatchers.IO) {
        val data = readArchiveJson("https://archive.org/metadata/".toUri().buildUpon().appendPath(id).build())
        val itemMeta = data.optJSONObject("metadata")
        if (itemMeta?.optString("access-restricted-item").equals("true", ignoreCase = true)) {
            return@withContext emptyList()
        }
        val files = data.optJSONArray("files") ?: return@withContext emptyList()
        archiveFiles(id, files).map { file ->
            val extension = file.filename.substringAfterLast('.')
            val stem = sanitizeFileStem(title)
            val name = "$stem.$extension"
            if (usableFilename(name)) file.copy(filename = name) else file
        }
    }

internal fun sanitizeFileStem(title: String): String =
    title
        .map { c -> if (c.isISOControl() || c in "/\\:*?\"<>|") ' ' else c }
        .joinToString("")
        .replace(Regex("""\s+"""), " ")
        .trim(' ', '.')
        .ifBlank { "EntangleBook" }

internal fun archiveFiles(
    id: String,
    files: JSONArray,
): List<CatalogueFile> {
    val result = mutableMapOf<String, CatalogueFile>()
    val order = DocumentFormats.catalogueOrder
    for (i in 0 until files.length()) {
        val file = files.getJSONObject(i)
        val path = file.optString("name")
        val name = path.substringAfterLast('/')
        val ext = name.substringAfterLast('.').lowercase()
        val format = file.optString("format").lowercase()
        val isDrmEncrypted =
            name.endsWith("_lcp.epub", ignoreCase = true) ||
                name.contains(".lcp.", ignoreCase = true) ||
                name.contains("_encrypted", ignoreCase = true) ||
                "encrypted" in format ||
                "drm" in format ||
                "lcp" in format
        if (ext !in order ||
            isDrmEncrypted ||
            file.optBoolean("private") ||
            !usableFilename(name) ||
            name.endsWith("_meta.txt") ||
            path.split('/').any { it.isEmpty() || it == ".." || it == "." }
        ) {
            continue
        }
        val uri = "https://archive.org/download".toUri().buildUpon().appendPath(id)
        path.split('/').forEach { uri.appendPath(it) }
        val sizeBytes = file.optLong("size", 0)
        val sizeLabel =
            if (sizeBytes > 0) " · ${formatBinarySize(sizeBytes)}" else ""
        result.putIfAbsent(
            ext,
            CatalogueFile(
                uri.build().toString(),
                name,
                "Download & Read · ${ext.uppercase()}$sizeLabel",
            ),
        )
    }
    return order.mapNotNull(result::get)
}

private fun readArchiveJson(uri: Uri): JSONObject {
    val connection = URL(uri.toString()).openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 8000
        connection.readTimeout = 16000
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("User-Agent", "Entangle/0.1 (Android book catalogue)")
        if (connection.responseCode != 200) throw IOException("Archive response " + connection.responseCode)
        return connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
    } finally {
        connection.disconnect()
    }
}

internal fun cataloguePage(
    provider: ArchiveCatalogue,
    json: JSONObject,
): CataloguePage {
    val rows = json.getJSONArray("books")
    val byUrl = linkedMapOf<String, CatalogueBook>()
    for (i in 0 until rows.length()) {
        val item = rows.getJSONObject(i)
        val uri = item.optString("url").toUri()
        val title = item.optString("title").trim()
        if (!provider.owns(uri) || uri.pathSegments.firstOrNull() != "book" || title.isEmpty()) continue
        val cover = item.optString("cover").takeIf { it.toUri().scheme == "https" && !it.toUri().host.isNullOrBlank() }
        val downloadUri = item.optString("downloadPage").toUri()
        val downloadPage =
            downloadUri.toString().takeIf {
                provider == ArchiveCatalogue.ZLibrary && provider.owns(downloadUri) && downloadUri.pathSegments.firstOrNull() == "dl"
            }
        byUrl.putIfAbsent(
            uri.toString(),
            CatalogueBook(
                title = title,
                author = item.optString("author"),
                cover = cover,
                url = uri.toString(),
                metadata = item.optString("metadata"),
                downloadPage = downloadPage,
                formatLabel = item.optString("format"),
                fileSizeLabel = item.optString("filesize"),
                rating = item.optString("rating"),
                year = item.optString("year"),
                language = item.optString("language"),
                publisher = item.optString("publisher"),
            ),
        )
    }
    return CataloguePage(
        books = byUrl.values.toList(),
        hasNext = json.optBoolean("hasNext"),
        needsLogin = json.optBoolean("needsLogin"),
        needsChallenge = json.optBoolean("needsChallenge"),
    )
}
