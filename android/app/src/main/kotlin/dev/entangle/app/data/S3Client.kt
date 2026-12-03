package dev.entangle.app.data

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
import java.net.URLEncoder
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Pure Kotlin S3-compatible client using AWS Signature V4 (works with AWS S3, Cloudflare R2,
 * Backblaze B2, and MinIO). Supports streaming uploads, HTTP Range reads, and Vault objects.
 */
internal class S3Client(
    private val configProvider: () -> S3Config,
) : RemoteSourceClient,
    VaultObjectStorageClient {
    override val providerId: String = "s3"

    override suspend fun uploadFile(
        remoteName: String,
        file: File,
        mimeType: String,
    ): RemoteCatalogEntry =
        withContext(Dispatchers.IO) {
            require(file.isFile) { "Local file missing for S3 upload." }
            val cfg = requireConfig()
            val key = joinPrefix(cfg.prefix, "books/$remoteName")
            val payloadSha = "UNSIGNED-PAYLOAD"
            val url = buildObjectUrl(cfg, key)
            val headers = signRequest(cfg, "PUT", url, emptyMap(), payloadSha, mapOf("content-type" to mimeType))
            val conn =
                (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "PUT"
                    doOutput = true
                    connectTimeout = 15_000
                    readTimeout = 60_000
                    setFixedLengthStreamingMode(file.length())
                    headers.forEach { (k, v) -> setRequestProperty(k, v) }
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
                    val err =
                        conn.errorStream
                            ?.bufferedReader()
                            ?.readText()
                            .orEmpty()
                    throw IOException("S3 upload failed (${conn.responseCode}): $err")
                }
                val etag = conn.getHeaderField("ETag")?.trim('"')
                RemoteCatalogEntry(
                    provider = providerId,
                    locator = key,
                    name = remoteName,
                    sizeBytes = file.length(),
                    etag = etag,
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
            val url = buildObjectUrl(cfg, locator)
            val headers = signRequest(cfg, "GET", url, emptyMap(), "UNSIGNED-PAYLOAD")
            val conn =
                (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15_000
                    readTimeout = 60_000
                    headers.forEach { (k, v) -> setRequestProperty(k, v) }
                }
            try {
                if (conn.responseCode !in 200..299) {
                    throw IOException("S3 download failed (${conn.responseCode})")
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
                    check(part.renameTo(destination)) { "Could not save S3 file locally." }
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
                val url = buildObjectUrl(cfg, locator)
                val headers =
                    signRequest(
                        cfg,
                        "GET",
                        url,
                        emptyMap(),
                        "UNSIGNED-PAYLOAD",
                        mapOf("range" to "bytes=$startInclusive-$endInclusive"),
                    )
                val conn =
                    (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 15_000
                        readTimeout = 30_000
                        headers.forEach { (k, v) -> setRequestProperty(k, v) }
                    }
                try {
                    if (conn.responseCode == 200) throw RangeUnsupportedException("S3 server ignored Range header")
                    if (conn.responseCode != 206 && conn.responseCode !in 200..299) {
                        throw IOException("S3 range read failed (${conn.responseCode})")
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
            val url = buildObjectUrl(cfg, locator)
            val headers = signRequest(cfg, "DELETE", url, emptyMap(), "UNSIGNED-PAYLOAD")
            val conn =
                (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "DELETE"
                    connectTimeout = 15_000
                    readTimeout = 20_000
                    headers.forEach { (k, v) -> setRequestProperty(k, v) }
                }
            try {
                if (conn.responseCode !in 200..299 && conn.responseCode != 404) {
                    throw IOException("S3 delete failed (${conn.responseCode})")
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    override suspend fun listFiles(): List<RemoteCatalogEntry> =
        withContext(Dispatchers.IO) {
            val cfg = requireConfig()
            val prefix = joinPrefix(cfg.prefix, "books/")
            val query = mapOf("list-type" to "2", "prefix" to prefix, "max-keys" to "200")
            val url = buildBucketListUrl(cfg, query)
            val headers = signRequest(cfg, "GET", url, query, "UNSIGNED-PAYLOAD")
            val conn =
                (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15_000
                    readTimeout = 20_000
                    headers.forEach { (k, v) -> setRequestProperty(k, v) }
                }
            try {
                if (conn.responseCode !in 200..299) {
                    throw IOException("S3 listing failed (${conn.responseCode})")
                }
                val xml = conn.inputStream.bufferedReader().readText()
                parseListObjectsXml(xml, providerId)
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
            val key = joinPrefix(cfg.prefix, objectPath)
            val url = buildObjectUrl(cfg, key)
            val payloadSha = sha256Hex(bytes)
            val headers = signRequest(cfg, "PUT", url, emptyMap(), payloadSha, mapOf("content-type" to contentType))
            val conn =
                (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "PUT"
                    doOutput = true
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    setFixedLengthStreamingMode(bytes.size)
                    headers.forEach { (k, v) -> setRequestProperty(k, v) }
                }
            try {
                conn.outputStream.use { it.write(bytes) }
                if (conn.responseCode !in 200..299) {
                    val err =
                        conn.errorStream
                            ?.bufferedReader()
                            ?.readText()
                            .orEmpty()
                    throw IOException("S3 vault upload failed (${conn.responseCode}): $err")
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    override suspend fun getBytes(objectPath: String): ByteArray =
        withContext(Dispatchers.IO) {
            val cfg = requireConfig()
            val key = joinPrefix(cfg.prefix, objectPath)
            val url = buildObjectUrl(cfg, key)
            val headers = signRequest(cfg, "GET", url, emptyMap(), "UNSIGNED-PAYLOAD")
            val conn =
                (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    headers.forEach { (k, v) -> setRequestProperty(k, v) }
                }
            try {
                if (conn.responseCode !in 200..299) {
                    throw IOException("S3 object download failed (${conn.responseCode})")
                }
                conn.inputStream.use { it.readBytes() }
            } finally {
                conn.disconnect()
            }
        }

    override suspend fun exists(objectPath: String): Boolean =
        withContext(Dispatchers.IO) {
            val cfg = requireConfig()
            headBlocking(joinPrefix(cfg.prefix, objectPath)) != null
        }

    private fun headBlocking(key: String): RemoteCatalogEntry? {
        val cfg = requireConfig()
        val url = buildObjectUrl(cfg, key)
        val headers = signRequest(cfg, "HEAD", url, emptyMap(), "UNSIGNED-PAYLOAD")
        val conn =
            (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "HEAD"
                connectTimeout = 15_000
                readTimeout = 20_000
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
            }
        return try {
            if (conn.responseCode == 404) return null
            if (conn.responseCode !in 200..299) throw IOException("S3 HEAD failed (${conn.responseCode})")
            RemoteCatalogEntry(
                provider = providerId,
                locator = key,
                name = key.substringAfterLast('/'),
                sizeBytes = conn.getHeaderField("Content-Length")?.toLongOrNull() ?: 0L,
                etag = conn.getHeaderField("ETag")?.trim('"'),
                modifiedAt = conn.getHeaderField("Last-Modified"),
            )
        } finally {
            conn.disconnect()
        }
    }

    private fun requireConfig(): S3Config {
        val cfg = configProvider()
        require(cfg.isConfigured) { "Configure S3 endpoint, bucket, and access keys in Settings first." }
        return cfg
    }

    companion object {
        internal fun joinPrefix(
            prefix: String,
            path: String,
        ): String {
            val cleanPrefix = prefix.trim().trim('/')
            val cleanPath = path.trim().trimStart('/')
            return if (cleanPrefix.isEmpty()) cleanPath else "$cleanPrefix/$cleanPath"
        }

        internal fun buildObjectUrl(
            cfg: S3Config,
            key: String,
        ): URL {
            val base = URI(cfg.endpointUrl.trim().trimEnd('/'))
            val encodedKey = key.split('/').joinToString("/") { encodeUriComponent(it) }
            val raw =
                if (cfg.pathStyle) {
                    "${base.scheme}://${base.authority}/${encodeUriComponent(cfg.bucket)}/$encodedKey"
                } else {
                    "${base.scheme}://${cfg.bucket}.${base.authority}/$encodedKey"
                }
            return URL(raw)
        }

        internal fun buildBucketListUrl(
            cfg: S3Config,
            query: Map<String, String>,
        ): URL {
            val base = URI(cfg.endpointUrl.trim().trimEnd('/'))
            val qs =
                query.entries
                    .sortedBy { it.key }
                    .joinToString("&") { (k, v) -> "${encodeUriComponent(k)}=${encodeUriComponent(v)}" }
            val raw =
                if (cfg.pathStyle) {
                    "${base.scheme}://${base.authority}/${encodeUriComponent(cfg.bucket)}?$qs"
                } else {
                    "${base.scheme}://${cfg.bucket}.${base.authority}/?$qs"
                }
            return URL(raw)
        }

        internal fun signRequest(
            cfg: S3Config,
            method: String,
            url: URL,
            queryParams: Map<String, String>,
            payloadSha256: String,
            extraHeaders: Map<String, String> = emptyMap(),
            nowMillis: Long = System.currentTimeMillis(),
        ): Map<String, String> {
            val amzDate = formatAmzDate(nowMillis)
            val dateStamp = amzDate.substring(0, 8)
            val host = if (url.port != -1 && url.port != url.defaultPort) "${url.host}:${url.port}" else url.host

            val headers = linkedMapOf<String, String>()
            headers["host"] = host
            headers["x-amz-content-sha256"] = payloadSha256
            headers["x-amz-date"] = amzDate
            extraHeaders.forEach { (k, v) -> headers[k.lowercase(Locale.US)] = v.trim() }

            val sortedHeaderKeys = headers.keys.sorted()
            val canonicalHeaders = sortedHeaderKeys.joinToString("\n") { "$it:${headers[it]}" } + "\n"
            val signedHeaders = sortedHeaderKeys.joinToString(";")
            val canonicalUri = url.path.ifEmpty { "/" }
            val canonicalQuery =
                queryParams.entries
                    .sortedBy { it.key }
                    .joinToString("&") { (k, v) -> "${encodeUriComponent(k)}=${encodeUriComponent(v)}" }

            val canonicalRequest =
                listOf(
                    method.uppercase(Locale.US),
                    canonicalUri,
                    canonicalQuery,
                    canonicalHeaders,
                    signedHeaders,
                    payloadSha256,
                ).joinToString("\n")

            val credentialScope = "$dateStamp/${cfg.region}/s3/aws4_request"
            val stringToSign =
                listOf(
                    "AWS4-HMAC-SHA256",
                    amzDate,
                    credentialScope,
                    sha256Hex(canonicalRequest.toByteArray(Charsets.UTF_8)),
                ).joinToString("\n")

            val kDate = hmacSha256("AWS4${cfg.secretAccessKey}".toByteArray(Charsets.UTF_8), dateStamp)
            val kRegion = hmacSha256(kDate, cfg.region)
            val kService = hmacSha256(kRegion, "s3")
            val kSigning = hmacSha256(kService, "aws4_request")
            val signature = hmacSha256(kSigning, stringToSign).joinToString("") { "%02x".format(it) }

            val authorization =
                "AWS4-HMAC-SHA256 Credential=${cfg.accessKeyId}/$credentialScope, SignedHeaders=$signedHeaders, Signature=$signature"
            return headers + ("authorization" to authorization)
        }

        internal fun parseListObjectsXml(
            xml: String,
            providerId: String = "s3",
        ): List<RemoteCatalogEntry> {
            val parser = XmlPullParserFactory.newInstance().newPullParser()
            parser.setInput(StringReader(xml))
            val entries = mutableListOf<RemoteCatalogEntry>()
            var insideContents = false
            var key: String? = null
            var size = 0L
            var etag: String? = null
            var lastMod: String? = null
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        when (parser.name) {
                            "Contents" -> {
                                insideContents = true
                                key = null
                                size = 0L
                                etag = null
                                lastMod = null
                            }
                            "Key" -> if (insideContents) key = parser.nextText()
                            "Size" -> if (insideContents) size = parser.nextText().toLongOrNull() ?: 0L
                            "ETag" -> if (insideContents) etag = parser.nextText().trim('"')
                            "LastModified" -> if (insideContents) lastMod = parser.nextText()
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        if (parser.name == "Contents" && insideContents) {
                            val k = key
                            if (!k.isNullOrBlank() && !k.endsWith("/")) {
                                entries.add(
                                    RemoteCatalogEntry(
                                        provider = providerId,
                                        locator = k,
                                        name = k.substringAfterLast('/'),
                                        sizeBytes = size,
                                        etag = etag,
                                        modifiedAt = lastMod,
                                    ),
                                )
                            }
                            insideContents = false
                        }
                    }
                }
                event = parser.next()
            }
            return entries
        }

        private fun formatAmzDate(millis: Long): String {
            val fmt = SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'", Locale.US)
            fmt.timeZone = TimeZone.getTimeZone("UTC")
            return fmt.format(Date(millis))
        }

        private fun hmacSha256(
            key: ByteArray,
            data: String,
        ): ByteArray =
            Mac.getInstance("HmacSHA256").run {
                init(SecretKeySpec(key, "HmacSHA256"))
                doFinal(data.toByteArray(Charsets.UTF_8))
            }

        private fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        private fun encodeUriComponent(value: String): String =
            URLEncoder
                .encode(value, "UTF-8")
                .replace("+", "%20")
                .replace("*", "%2A")
                .replace("%7E", "~")
    }
}
