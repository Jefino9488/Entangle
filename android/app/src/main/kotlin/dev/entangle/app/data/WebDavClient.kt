package dev.entangle.app.data

import android.util.Base64
import dev.entangle.app.domain.RemoteCatalogEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.File
import java.io.IOException
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder

/**
 * Pure Kotlin WebDAV client (Nextcloud, Synology, Caddy/Nginx WebDAV, rclone serve webdav).
 */
internal class WebDavClient(
    private val configProvider: () -> WebDavConfig,
) : RemoteSourceClient,
    VaultObjectStorageClient {
    override val providerId: String = "webdav"

    override suspend fun uploadFile(
        remoteName: String,
        file: File,
        mimeType: String,
    ): RemoteCatalogEntry =
        withContext(Dispatchers.IO) {
            require(file.isFile) { "Local file missing for WebDAV upload." }
            val cfg = requireConfig()
            ensureFolder(cfg, "${cfg.remoteFolder}/books")
            val relPath = "${cfg.remoteFolder.trim('/')}/books/$remoteName"
            val url = buildUrl(cfg.baseUrl, relPath)
            val conn =
                openConn(url, "PUT", cfg).apply {
                    doOutput = true
                    readTimeout = 60_000
                    setFixedLengthStreamingMode(file.length())
                    setRequestProperty("Content-Type", mimeType)
                }
            try {
                file.inputStream().use { input ->
                    conn.outputStream.use { out ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val read = input.read(buf)
                            if (read < 0) break
                            out.write(buf, 0, read)
                        }
                    }
                }
                if (conn.responseCode !in 200..299) {
                    throw IOException("WebDAV upload failed (${conn.responseCode})")
                }
                RemoteCatalogEntry(
                    provider = providerId,
                    locator = relPath,
                    name = remoteName,
                    sizeBytes = file.length(),
                    etag = conn.getHeaderField("ETag")?.trim('"'),
                    mimeType = mimeType,
                )
            } finally {
                conn.disconnect()
            }
        }

    override suspend fun downloadFile(
        locator: String,
        destination: File,
    ) {
        withContext(Dispatchers.IO) {
            val cfg = requireConfig()
            val conn =
                openConn(buildUrl(cfg.baseUrl, locator), "GET", cfg).apply {
                    readTimeout = 60_000
                }
            try {
                if (conn.responseCode !in 200..299) {
                    throw IOException("WebDAV download failed (${conn.responseCode})")
                }
                destination.parentFile?.mkdirs()
                val part = File(destination.parentFile, "${destination.name}.part")
                try {
                    conn.inputStream.use { input ->
                        part.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val read = input.read(buf)
                                if (read < 0) break
                                out.write(buf, 0, read)
                            }
                        }
                    }
                    check(part.renameTo(destination)) { "Could not save downloaded WebDAV file." }
                } finally {
                    part.delete()
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    override fun rangeFetcher(
        locator: String,
        knownSize: Long?,
    ): RemoteByteRangeFetcher =
        object : RemoteByteRangeFetcher {
            override fun fetchRange(
                startInclusive: Long,
                endInclusive: Long,
            ): ByteArray {
                val cfg = requireConfig()
                val conn =
                    openConn(buildUrl(cfg.baseUrl, locator), "GET", cfg).apply {
                        readTimeout = 30_000
                        setRequestProperty("Range", "bytes=$startInclusive-$endInclusive")
                    }
                try {
                    if (conn.responseCode == 200) throw RangeUnsupportedException("WebDAV server ignored Range header")
                    if (conn.responseCode != 206 && conn.responseCode !in 200..299) {
                        throw IOException("WebDAV range read failed (${conn.responseCode})")
                    }
                    return conn.inputStream.use { it.readBytes() }
                } finally {
                    conn.disconnect()
                }
            }

            override fun contentLength(): Long? = knownSize ?: headBlocking(locator)?.sizeBytes
        }

    override suspend fun head(locator: String): RemoteCatalogEntry? = withContext(Dispatchers.IO) { headBlocking(locator) }

    override suspend fun delete(locator: String) {
        withContext(Dispatchers.IO) {
            val cfg = requireConfig()
            val conn = openConn(buildUrl(cfg.baseUrl, locator), "DELETE", cfg)
            try {
                if (conn.responseCode !in 200..299 && conn.responseCode != 404) {
                    throw IOException("WebDAV delete failed (${conn.responseCode})")
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    override suspend fun listFiles(): List<RemoteCatalogEntry> =
        withContext(Dispatchers.IO) {
            val cfg = requireConfig()
            val booksPath = "${cfg.remoteFolder.trim('/')}/books"
            val url = buildUrl(cfg.baseUrl, "$booksPath/")
            val conn =
                openConn(url, "PROPFIND", cfg).apply {
                    doOutput = true
                    setRequestProperty("Depth", "1")
                    setRequestProperty("Content-Type", "application/xml; charset=utf-8")
                }
            try {
                val body =
                    """<?xml version="1.0" encoding="utf-8"?><d:propfind xmlns:d="DAV:"><d:prop><d:getcontentlength/><d:getetag/><d:getlastmodified/><d:resourcetype/></d:prop></d:propfind>"""
                conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
                if (conn.responseCode == 404) return@withContext emptyList()
                if (conn.responseCode !in 200..299 && conn.responseCode != 207) {
                    throw IOException("WebDAV PROPFIND failed (${conn.responseCode})")
                }
                val xml = conn.inputStream.bufferedReader().readText()
                parsePropfindXml(xml, cfg.baseUrl, booksPath)
            } finally {
                conn.disconnect()
            }
        }

    override suspend fun putBytes(
        objectPath: String,
        bytes: ByteArray,
        contentType: String,
    ) {
        withContext(Dispatchers.IO) {
            val cfg = requireConfig()
            val relPath = "${cfg.remoteFolder.trim('/')}/${objectPath.trimStart('/')}"
            val parent = relPath.substringBeforeLast('/', "")
            if (parent.isNotEmpty()) ensureFolder(cfg, parent)
            val conn =
                openConn(buildUrl(cfg.baseUrl, relPath), "PUT", cfg).apply {
                    doOutput = true
                    setFixedLengthStreamingMode(bytes.size)
                    setRequestProperty("Content-Type", contentType)
                }
            try {
                conn.outputStream.use { it.write(bytes) }
                if (conn.responseCode !in 200..299) {
                    throw IOException("WebDAV upload failed (${conn.responseCode})")
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    override suspend fun getBytes(objectPath: String): ByteArray =
        withContext(Dispatchers.IO) {
            val cfg = requireConfig()
            val relPath = "${cfg.remoteFolder.trim('/')}/${objectPath.trimStart('/')}"
            val conn = openConn(buildUrl(cfg.baseUrl, relPath), "GET", cfg)
            try {
                if (conn.responseCode !in 200..299) {
                    throw IOException("WebDAV download failed (${conn.responseCode})")
                }
                conn.inputStream.use { it.readBytes() }
            } finally {
                conn.disconnect()
            }
        }

    override suspend fun exists(objectPath: String): Boolean =
        withContext(Dispatchers.IO) {
            val cfg = requireConfig()
            val relPath = "${cfg.remoteFolder.trim('/')}/${objectPath.trimStart('/')}"
            headBlocking(relPath) != null
        }

    private fun headBlocking(relPath: String): RemoteCatalogEntry? {
        val cfg = requireConfig()
        val conn = openConn(buildUrl(cfg.baseUrl, relPath), "HEAD", cfg)
        return try {
            if (conn.responseCode == 404) return null
            if (conn.responseCode !in 200..299) throw IOException("WebDAV HEAD failed (${conn.responseCode})")
            RemoteCatalogEntry(
                provider = providerId,
                locator = relPath,
                name = relPath.substringAfterLast('/'),
                sizeBytes = conn.getHeaderField("Content-Length")?.toLongOrNull() ?: 0L,
                etag = conn.getHeaderField("ETag")?.trim('"'),
                modifiedAt = conn.getHeaderField("Last-Modified"),
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun ensureFolder(
        cfg: WebDavConfig,
        folderPath: String,
    ) {
        val segments = folderPath.trim('/').split('/').filter { it.isNotBlank() }
        var acc = ""
        for (seg in segments) {
            acc = if (acc.isEmpty()) seg else "$acc/$seg"
            val conn = openConn(buildUrl(cfg.baseUrl, "$acc/"), "MKCOL", cfg)
            try {
                val code = conn.responseCode
                // 201 Created, 405 Already Exists, 301/409 depending on server
                if (code !in 200..299 && code != 405 && code != 301) {
                    // Best effort check: some WebDAV servers return 403/409 if parent exists
                    if (code != 409) {
                        throw IOException("WebDAV MKCOL '$acc' failed ($code)")
                    }
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    private fun openConn(
        url: URL,
        method: String,
        cfg: WebDavConfig,
    ): HttpURLConnection =
        (url.openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 15_000
            readTimeout = 20_000
            val token = Base64.encodeToString("${cfg.username}:${cfg.password}".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
            setRequestProperty("Authorization", "Basic $token")
        }

    private fun requireConfig(): WebDavConfig {
        val cfg = configProvider()
        require(cfg.isConfigured) { "Configure WebDAV server, username, and password in Settings first." }
        return cfg
    }

    companion object {
        internal fun buildUrl(
            baseUrl: String,
            relPath: String,
        ): URL {
            val cleanBase = baseUrl.trim().trimEnd('/')
            val encoded =
                relPath
                    .trimStart('/')
                    .split('/')
                    .filter { it.isNotEmpty() }
                    .joinToString("/") { URLEncoder.encode(it, "UTF-8").replace("+", "%20") }
            val trailingSlash = if (relPath.endsWith("/")) "/" else ""
            return URL("$cleanBase/$encoded$trailingSlash")
        }

        internal fun parsePropfindXml(
            xml: String,
            baseUrl: String,
            folderPrefix: String,
        ): List<RemoteCatalogEntry> {
            val parser =
                XmlPullParserFactory
                    .newInstance()
                    .apply { isNamespaceAware = true }
                    .newPullParser()
                    .apply { setInput(StringReader(xml)) }
            val basePath = runCatching { URI(baseUrl).path.trimEnd('/') }.getOrDefault("")
            val entries = mutableListOf<RemoteCatalogEntry>()
            var inResponse = false
            var href: String? = null
            var size = 0L
            var etag: String? = null
            var lastMod: String? = null
            var isCollection = false
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        when (parser.name.lowercase()) {
                            "response" -> {
                                inResponse = true
                                href = null
                                size = 0L
                                etag = null
                                lastMod = null
                                isCollection = false
                            }
                            "href" -> if (inResponse) href = parser.nextText()
                            "getcontentlength" -> if (inResponse) size = parser.nextText().toLongOrNull() ?: 0L
                            "getetag" -> if (inResponse) etag = parser.nextText().trim('"')
                            "getlastmodified" -> if (inResponse) lastMod = parser.nextText()
                            "collection" -> if (inResponse) isCollection = true
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.name.equals("response", ignoreCase = true) && inResponse) {
                            val rawHref = href
                            if (!isCollection && !rawHref.isNullOrBlank()) {
                                val decodedPath = URLDecoder.decode(URI(rawHref).path, "UTF-8")
                                val relative = decodedPath.removePrefix(basePath).trimStart('/')
                                if (!relative.endsWith("/") && relative != folderPrefix.trim('/')) {
                                    entries.add(
                                        RemoteCatalogEntry(
                                            provider = "webdav",
                                            locator = relative,
                                            name = relative.substringAfterLast('/'),
                                            sizeBytes = size,
                                            etag = etag,
                                            modifiedAt = lastMod,
                                        ),
                                    )
                                }
                            }
                            inResponse = false
                        }
                    }
                }
                event = parser.next()
            }
            return entries
        }
    }
}
