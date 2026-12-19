package dev.entangle.app.features.reader

import android.net.Uri
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import dev.entangle.app.data.EpubHtml
import java.io.ByteArrayInputStream
import java.io.File
import java.io.SequenceInputStream
import java.util.Collections
import java.util.UUID
import java.util.zip.ZipFile

/**
 * Serves sanitized local book HTML and on-demand EPUB ZIP assets from a
 * synthetic HTTPS origin (`https://entangle.local/book/<token>/...`) via
 * `shouldInterceptRequest`. Avoids Chromium's ~2 MB `loadDataWithBaseURL` limit
 * and keeps `allowFileAccess = false` while blocking all external requests.
 */
internal class ReaderWebSession(
    private val epubZipPath: String? = null,
) {
    val token: String = UUID.randomUUID().toString()
    val indexUrl: String = "https://$HOST/book/$token/index.html"

    private val zipLock = Any()
    private var zipFile: ZipFile? = null
    private var closed = false

    @Volatile
    private var htmlHeadPrefixBytes: ByteArray = ByteArray(0)

    @Volatile
    private var htmlBodyFile: File? = null

    @Volatile
    private var htmlStartOffset: Long = 0L

    @Volatile
    private var htmlBodyEndOffset: Long = 0L

    @Volatile
    private var htmlTailBytes: ByteArray = ByteArray(0)

    @Volatile
    private var inMemoryHtmlBytes: ByteArray? = null

    /** Configures the HTML payload streamed for [indexUrl]. */
    fun setHtmlSource(
        file: File,
        styleTag: String,
        bodyScriptTag: String = "",
    ) {
        val rawLength = file.length()
        if (rawLength <= 512 * 1024) {
            val text = file.readText(Charsets.UTF_8)
            inMemoryHtmlBytes = injectStyleAndScript(text, styleTag, bodyScriptTag).toByteArray(Charsets.UTF_8)
            htmlBodyFile = null
            return
        }
        // Large book fast path: inspect only the first 4 KiB and last 256 B without copying megabytes in Kotlin.
        val headBuf = ByteArray(minOf(4096L, rawLength).toInt())
        file.inputStream().use { it.read(headBuf) }
        val headStr = String(headBuf, Charsets.UTF_8)
        val headCloseMatch = Regex("</head\\s*>", RegexOption.IGNORE_CASE).find(headStr)

        val tailSize = minOf(256L, rawLength).toInt()
        val tailOffset = (rawLength - tailSize).coerceAtLeast(0L)
        val tailBuf = ByteArray(tailSize)
        java.io.RandomAccessFile(file, "r").use { raf ->
            raf.seek(tailOffset)
            raf.readFully(tailBuf)
        }
        val tailStr = String(tailBuf, Charsets.UTF_8)
        val bodyCloseIdx = tailStr.lastIndexOf("</body>", ignoreCase = true)

        if (headCloseMatch != null && bodyCloseIdx >= 0) {
            val headCloseByteEnd =
                headStr.substring(0, headCloseMatch.range.first).toByteArray(Charsets.UTF_8).size
            val bodyCloseByteOffset =
                tailOffset + tailStr.substring(0, bodyCloseIdx).toByteArray(Charsets.UTF_8).size
            if (headCloseByteEnd <= bodyCloseByteOffset) {
                val headPrefix = headStr.substring(0, headCloseMatch.range.first) + styleTag
                htmlHeadPrefixBytes = headPrefix.toByteArray(Charsets.UTF_8)
                htmlStartOffset = headCloseByteEnd.toLong()
                htmlBodyEndOffset = bodyCloseByteOffset
                val tailRest = bodyScriptTag + tailStr.substring(bodyCloseIdx)
                htmlTailBytes = tailRest.toByteArray(Charsets.UTF_8)
                htmlBodyFile = file
                inMemoryHtmlBytes = null
                return
            }
        }
        val text = file.readText(Charsets.UTF_8)
        inMemoryHtmlBytes = injectStyleAndScript(text, styleTag, bodyScriptTag).toByteArray(Charsets.UTF_8)
        htmlBodyFile = null
    }

    fun setInMemoryHtml(
        rawHtml: String,
        styleTag: String,
        bodyScriptTag: String = "",
    ) {
        inMemoryHtmlBytes = injectStyleAndScript(rawHtml, styleTag, bodyScriptTag).toByteArray(Charsets.UTF_8)
        htmlBodyFile = null
    }

    fun intercept(request: WebResourceRequest?): WebResourceResponse? {
        val url = request?.url ?: return blockedResponse()
        if (url.scheme == "data" || url.scheme == "about") return null
        if (!url.scheme.equals("https", ignoreCase = true) || !url.host.equals(HOST, ignoreCase = true)) {
            return blockedResponse()
        }
        val segments = url.pathSegments
        if (segments.size < 3 || segments[0] != "book" || segments[1] != token) {
            return notFoundResponse()
        }
        return when (segments[2]) {
            "index.html" -> serveIndexHtml()
            "epub-asset" -> serveEpubAsset(url)
            else -> notFoundResponse()
        }
    }

    fun isInternalUrl(uri: Uri): Boolean = uri.scheme.equals("https", ignoreCase = true) && uri.host.equals(HOST, ignoreCase = true)

    fun close() {
        synchronized(zipLock) {
            closed = true
            runCatching { zipFile?.close() }
            zipFile = null
        }
    }

    private fun serveIndexHtml(): WebResourceResponse {
        val mem = inMemoryHtmlBytes
        val stream =
            if (mem != null) {
                ByteArrayInputStream(mem)
            } else {
                val file = htmlBodyFile
                if (file == null || !file.isFile) {
                    return notFoundResponse()
                }
                val start = htmlStartOffset
                val len = (htmlBodyEndOffset - start).coerceAtLeast(0L)
                val middleStream = BoundedFileInputStream(file, start, len)
                SequenceInputStream(
                    Collections.enumeration(
                        listOf(
                            ByteArrayInputStream(htmlHeadPrefixBytes),
                            middleStream,
                            ByteArrayInputStream(htmlTailBytes),
                        ),
                    ),
                )
            }
        return WebResourceResponse(
            "text/html",
            "utf-8",
            200,
            "OK",
            mapOf("Cache-Control" to "no-store"),
            stream,
        )
    }

    private fun serveEpubAsset(uri: Uri): WebResourceResponse {
        val path = uri.getQueryParameter("path")?.takeIf { it.isNotBlank() } ?: return notFoundResponse()
        val zipPath = epubZipPath ?: return notFoundResponse()
        val bytes =
            synchronized(zipLock) {
                if (closed) return notFoundResponse()
                val zip =
                    zipFile ?: runCatching { ZipFile(File(zipPath)) }.getOrNull()?.also { zipFile = it }
                        ?: return notFoundResponse()
                val entry = EpubHtml.findZipEntry(zip, path) ?: return notFoundResponse()
                if (entry.size > MAX_ZIP_ASSET_BYTES) return notFoundResponse()
                runCatching {
                    zip.getInputStream(entry).use { it.readBytes() }
                }.getOrNull()
            } ?: return notFoundResponse()
        return WebResourceResponse(
            EpubHtml.mimeTypeForAsset(path),
            null,
            200,
            "OK",
            mapOf("Cache-Control" to "max-age=3600"),
            ByteArrayInputStream(bytes),
        )
    }

    companion object {
        private const val HOST = "entangle.local"
        private const val MAX_ZIP_ASSET_BYTES = 12L * 1024 * 1024

        internal fun injectStyleAndScript(
            raw: String,
            styleTag: String,
            bodyScriptTag: String,
        ): String {
            val withHead =
                if (raw.contains("</head>", ignoreCase = true)) {
                    raw.replaceFirst(Regex("</head\\s*>", RegexOption.IGNORE_CASE), "$styleTag</head>")
                } else {
                    "<html><head><meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\"/>$styleTag</head><body>$raw</body></html>"
                }
            if (bodyScriptTag.isEmpty()) return withHead
            val bodyClose = withHead.lastIndexOf("</body>", ignoreCase = true)
            return if (bodyClose >= 0) {
                withHead.substring(0, bodyClose) + bodyScriptTag + withHead.substring(bodyClose)
            } else {
                "$withHead$bodyScriptTag"
            }
        }

        private fun blockedResponse(): WebResourceResponse =
            WebResourceResponse("text/plain", "utf-8", 403, "Forbidden", emptyMap(), ByteArrayInputStream(ByteArray(0)))

        private fun notFoundResponse(): WebResourceResponse =
            WebResourceResponse("text/plain", "utf-8", 404, "Not Found", emptyMap(), ByteArrayInputStream(ByteArray(0)))
    }
}

private class BoundedFileInputStream(
    file: File,
    startOffset: Long,
    private var remaining: Long,
) : java.io.InputStream() {
    private val raf = java.io.RandomAccessFile(file, "r").apply { seek(startOffset) }

    override fun read(): Int {
        if (remaining <= 0) return -1
        val b = raf.read()
        if (b >= 0) remaining--
        return b
    }

    override fun read(
        b: ByteArray,
        off: Int,
        len: Int,
    ): Int {
        if (remaining <= 0) return -1
        val toRead = minOf(len.toLong(), remaining).toInt()
        val count = raf.read(b, off, toRead)
        if (count > 0) remaining -= count
        return count
    }

    override fun close() {
        runCatching { raf.close() }
    }
}
