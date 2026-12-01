package dev.entangle.app.features.discover

import android.net.Uri
import androidx.core.net.toUri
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
)

internal data class CataloguePage(
    val books: List<CatalogueBook>,
    val hasNext: Boolean,
)

internal data class CatalogueFile(
    val url: String,
    val filename: String,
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
                    val creator = authors?.let { (0 until it.length()).joinToString(", ") { i -> authors.optString(i) } } ?: row.optString("creator")
                    add(
                        CatalogueBook(
                            row.getString("title"),
                            creator,
                            "https://archive.org/services/img/$id",
                            "https://archive.org/details/$id",
                            row.optString("language"),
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
        val data = readArchiveJson("https://archive.org/metadata/".toUri().buildUpon().appendPath(id).build())
        archiveFiles(id, data.getJSONArray("files")).map { file ->
            val extension = file.filename.substringAfterLast('.')
            val stem = book.title.map { c -> if (c.isISOControl() || c in "/\\:*?\\\"<>|") ' ' else c }.joinToString("").trim(' ', '.')
            val name = "$stem.$extension"
            if (usableFilename(name)) file.copy(filename = name) else file
        }
    }

internal fun archiveFiles(
    id: String,
    files: JSONArray,
): List<CatalogueFile> {
    val result = mutableMapOf<String, CatalogueFile>()
    val order = listOf("epub", "pdf", "txt", "html", "htm")
    for (i in 0 until files.length()) {
        val file = files.getJSONObject(i)
        val path = file.optString("name")
        val name = path.substringAfterLast('/')
        val ext = name.substringAfterLast('.').lowercase()
        if (ext !in order ||
            file.optBoolean("private") ||
            !usableFilename(name) ||
            name.endsWith("_meta.txt") ||
            path.split('/').any { it.isEmpty() || it == ".." || it == "." }
        ) {
            continue
        }
        val uri = "https://archive.org/download".toUri().buildUpon().appendPath(id)
        path.split('/').forEach { uri.appendPath(it) }
        result.putIfAbsent(ext, CatalogueFile(uri.build().toString(), name))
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
        val prefix = if (provider == ArchiveCatalogue.Anna) "md5" else "book"
        if (!provider.owns(uri) || uri.pathSegments.firstOrNull() != prefix || title.isEmpty()) continue
        val cover = item.optString("cover").takeIf { it.toUri().scheme == "https" && !it.toUri().host.isNullOrBlank() }
        val downloadUri = item.optString("downloadPage").toUri()
        val downloadPage =
            downloadUri.toString().takeIf {
                provider == ArchiveCatalogue.ZLibrary && provider.owns(downloadUri) && downloadUri.pathSegments.firstOrNull() == "dl"
            }
        byUrl.putIfAbsent(
            uri.toString(),
            CatalogueBook(title, item.optString("author"), cover, uri.toString(), item.optString("metadata"), downloadPage),
        )
    }
    return CataloguePage(byUrl.values.toList(), json.optBoolean("hasNext"))
}
