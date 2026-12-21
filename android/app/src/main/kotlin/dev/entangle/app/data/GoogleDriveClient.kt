package dev.entangle.app.data

import android.content.Context
import dev.entangle.app.domain.RemoteCatalogEntry
import dev.entangle.app.telemetry.EntangleTelemetry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import kotlin.random.Random

internal val driveBookMimeTypes = LocalLibraryRepository.supportedTypes + GoogleDriveClient.FOLDER_MIME

internal class GoogleDriveClient(
    context: Context,
    private val prefs: CloudPreferences,
    private val openConnection: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    private val tokenProvider: ((String, String?) -> String)? = null,
) {
    val authorization = GoogleDriveAuthorization(context, prefs)
    private val providerId = "google_drive"

    data class Changes(
        val entries: List<RemoteCatalogEntry>,
        val nextToken: String,
    )

    suspend fun accountEmail(token: String): String =
        runInterruptible(Dispatchers.IO) {
            request("$DRIVE_API_BASE/about?fields=user(emailAddress)", suppliedToken = token) {
                readJson(it).getJSONObject("user").getString("emailAddress")
            }.takeIf { it.isNotBlank() } ?: throw DriveAuthorizationException("Google did not identify the selected Drive account.")
        }

    suspend fun uploadFile(
        remoteName: String,
        file: File,
        mimeType: String,
    ): RemoteCatalogEntry =
        withContext(Dispatchers.IO) {
            require(file.isFile) { "Local file does not exist for upload." }
            val email = currentAccount()
            val folderId = ensureEntangleFolder(email)
            val totalBytes = file.length()
            val metadata =
                JSONObject()
                    .put("name", remoteName)
                    .put("mimeType", mimeType)
                    .put("parents", org.json.JSONArray().put(folderId))
                    .toString()

            require(totalBytes > 0) { "This original is empty." }
            val sessionUrl = startResumableUpload(email, metadata, totalBytes, mimeType)
            val uploadedJson = uploadFileInChunks(sessionUrl, file, totalBytes, mimeType, email)
            if (email != currentAccount()) throw DriveAuthorizationException("The Google Drive account changed during upload.")
            catalogEntry(uploadedJson)
        }

    // Keep one partial per destination and edition. Resume only against the same metadata fingerprint.
    suspend fun downloadFile(
        entry: RemoteCatalogEntry,
        destination: File,
        onProgress: (Long, Long) -> Unit = { _, _ -> },
    ) = runInterruptible(Dispatchers.IO) {
        val email = currentAccount()
        val locator = entry.locator
        val signature = entry.etag ?: throw IOException("Drive did not return a file revision.")
        require(entry.sizeBytes > 0) { "Drive did not return a file size." }
        val url = "$DRIVE_API_BASE/files/${encodeSegment(locator)}?alt=media&supportsAllDrives=true"
        destination.parentFile?.mkdirs()
        val part = File(destination.parentFile, "${destination.name}.drive-${signature.sha256()}.part")
        // Keep the current transfer and a bounded set of older checkpoints.
        var keptBytes = 0L
        destination.parentFile
            ?.listFiles()
            ?.asSequence()
            ?.filter { it != part && it.name.contains(".drive-") && it.extension == "part" }
            ?.sortedByDescending { it.lastModified() }
            ?.forEach { old ->
                if (old.name.startsWith("${destination.name}.") || keptBytes + old.length() > MAX_OTHER_PARTIAL_BYTES) {
                    old.delete()
                } else {
                    keptBytes += old.length()
                }
            }

        if (part.length() > entry.sizeBytes) part.delete()
        if (part.length() < entry.sizeBytes) {
            val offset = part.length()
            val headers =
                buildMap {
                    put("Accept-Encoding", "identity")
                    if (offset > 0L) put("Range", "bytes=$offset-")
                }
            request(url, headers = headers, expectedAccount = email) { connection ->
                val append = offset > 0L && connection.responseCode == 206
                if (append) {
                    validateRange(connection.getHeaderField("Content-Range"), offset, entry.sizeBytes - 1, entry.sizeBytes)
                } else if (connection.responseCode != 200) {
                    throw IOException("Drive did not return a complete original.")
                }
                val remaining = entry.sizeBytes - if (append) offset else 0L
                connection.inputStream.use { input ->
                    part.outputStream(append).use { output ->
                        val downloaded = if (append) offset else 0
                        copyDriveBytes(input, output, remaining) { copied -> onProgress(downloaded + copied, entry.sizeBytes) }
                    }
                }
            }
        }
        if (part.length() != entry.sizeBytes) throw IOException("Drive download was interrupted. It will resume on retry.")
        val latest = headBlocking(locator, email)
        val checksum = entry.checksum
        if (latest?.etag != signature || (checksum != null && digestFile(part, "MD5") != checksum)) {
            part.delete()
            throw DriveEditionChangedException()
        }
        if (email != currentAccount()) throw DriveAuthorizationException("The Google Drive account changed during download.")
        if (!part.renameTo(destination)) throw IOException("Could not store the verified Drive original.")
    }

    fun rangeFetcher(
        locator: String,
        knownSize: Long,
        recordedEdition: String,
    ): RemoteByteRangeFetcher {
        val email = currentAccount()
        val url = "$DRIVE_API_BASE/files/${encodeSegment(locator)}?alt=media&supportsAllDrives=true"
        return object : RemoteByteRangeFetcher {
            private var mediaEtag: String? = null

            override fun fetchRange(
                startInclusive: Long,
                endInclusive: Long,
            ): ByteArray {
                val previous = mediaEtag
                val startedNs = System.nanoTime()
                val requestedBytes = (endInclusive - startInclusive + 1).coerceAtLeast(0L)
                return try {
                    request(
                        url,
                        headers =
                            buildMap {
                                put("Range", "bytes=$startInclusive-$endInclusive")
                                put("Accept-Encoding", "identity")
                                if (previous != null) put("If-Match", previous)
                            },
                        readTimeout = 5_000,
                        attempts = 2,
                        expectedAccount = email,
                        operation = "range_download",
                        driveFileId = locator,
                    ) { connection ->
                        if (connection.responseCode != 206) throw RangeUnsupportedException("Google Drive ignored the byte range.")
                        val actual =
                            connection
                                .getHeaderField("ETag")
                                ?.takeIf { it.startsWith('"') && it.endsWith('"') }
                                ?: throw RangeUnsupportedException("Drive did not return a strong ETag for streaming this file.")
                        if (previous != null && previous != actual) throw DriveEditionChangedException()
                        validateRange(connection.getHeaderField("Content-Range"), startInclusive, endInclusive, knownSize)
                        val length = (endInclusive - startInclusive + 1).toInt()
                        val bytes = connection.inputStream.use { it.readUpTo(length + 1) }
                        if (bytes.size != length) throw IOException("Google Drive returned an incomplete byte range.")
                        if (previous == null) {
                            if (headBlocking(locator, email)?.matchesDriveEdition(recordedEdition) != true) {
                                throw DriveEditionChangedException()
                            }
                            mediaEtag = actual
                        }
                        val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000.0
                        EntangleTelemetry.clientOrNull()?.onDriveRangeDownloaded(
                            driveFileId = locator,
                            bytesRequested = requestedBytes,
                            bytesTransferred = bytes.size.toLong(),
                            httpStatusCategory = "206_partial",
                            durationMs = elapsedMs,
                            cacheHit = false,
                        )
                        bytes
                    }
                } catch (err: Exception) {
                    if (err is DriveHttpException) throw err
                    val elapsedMs = (System.nanoTime() - startedNs) / 1_000_000.0
                    EntangleTelemetry.clientOrNull()?.onDriveRequestFailed(
                        operation = "range_download",
                        driveFileId = locator,
                        httpStatusCode = null,
                        httpStatusCategory = "client_error",
                        failureCategory = classifyDriveFailure(err),
                        durationMs = elapsedMs,
                    )
                    throw err
                }
            }

            override fun contentLength(): Long? = knownSize.takeIf { it > 0 }
        }
    }

    suspend fun head(locator: String): RemoteCatalogEntry? = runInterruptible(Dispatchers.IO) { headBlocking(locator) }

    suspend fun listFiles(): List<RemoteCatalogEntry> {
        val startedNs = System.nanoTime()
        return runInterruptible(Dispatchers.IO) {
            listObjects("trashed=false and mimeType!='$FOLDER_MIME'", operation = "list_files").map(::catalogEntry)
        }.also { entries ->
            EntangleTelemetry.clientOrNull()?.onDriveMetadataFetched(
                operation = "list_files",
                driveFileId = null,
                httpStatusCategory = "2xx",
                itemCount = entries.size,
                durationMs = (System.nanoTime() - startedNs) / 1_000_000.0,
            )
        }
    }

    suspend fun folderChildren(folderId: String): List<RemoteCatalogEntry> {
        val startedNs = System.nanoTime()
        return runInterruptible(Dispatchers.IO) {
            require(folderId.all { it.isLetterOrDigit() || it == '_' || it == '-' }) { "Invalid Drive folder ID." }
            listObjects(
                "trashed=false and '$folderId' in parents",
                operation = "folder_children",
                driveFileId = folderId,
            ).map(::catalogEntry)
        }.also { entries ->
            EntangleTelemetry.clientOrNull()?.onDriveMetadataFetched(
                operation = "folder_children",
                driveFileId = folderId,
                httpStatusCategory = "2xx",
                itemCount = entries.size,
                durationMs = (System.nanoTime() - startedNs) / 1_000_000.0,
            )
        }
    }

    suspend fun initialChangeToken(): String =
        withContext(Dispatchers.IO) {
            driveJson("$DRIVE_API_BASE/changes/startPageToken", operation = "changes_start_token").getString("startPageToken")
        }

    suspend fun changesSince(start: String): Changes =
        withContext(Dispatchers.IO) {
            val startedNs = System.nanoTime()
            val items = linkedMapOf<String, RemoteCatalogEntry>()
            var page = start
            while (true) {
                val fields = "nextPageToken,newStartPageToken,changes(fileId,removed,file($FILE_FIELDS))"
                val json =
                    driveJson(
                        "$DRIVE_API_BASE/changes?spaces=drive&pageToken=${encodeSegment(page)}&fields=${encodeSegment(fields)}",
                        operation = "changes_poll",
                    )
                val rows = json.optJSONArray("changes")
                for (index in 0 until (rows?.length() ?: 0)) {
                    val change = requireNotNull(rows).getJSONObject(index)
                    val id = change.getString("fileId")
                    val file = change.optJSONObject("file")
                    if (change.optBoolean("removed") || file == null || file.optBoolean("trashed")) {
                        items.remove(id)
                    } else if (file.optString("mimeType") != FOLDER_MIME) {
                        items[id] = catalogEntry(file)
                    }
                }
                page =
                    json.optString("nextPageToken").ifBlank {
                        val out = Changes(items.values.toList(), json.getString("newStartPageToken"))
                        EntangleTelemetry.clientOrNull()?.onDriveMetadataFetched(
                            operation = "changes_poll",
                            driveFileId = null,
                            httpStatusCategory = "2xx",
                            itemCount = out.entries.size,
                            durationMs = (System.nanoTime() - startedNs) / 1_000_000.0,
                        )
                        return@withContext out
                    }
            }
            @Suppress("UNREACHABLE_CODE")
            error("Unreachable")
        }

    private fun listObjects(
        query: String,
        operation: String = "list_objects",
        driveFileId: String? = null,
    ): List<JSONObject> =
        buildList {
            var page: String? = null
            do {
                val token = page?.let { "&pageToken=${encodeSegment(it)}" }.orEmpty()
                val fields = encodeSegment("nextPageToken,incompleteSearch,files($FILE_FIELDS)")
                val json =
                    driveJson(
                        "$DRIVE_API_BASE/files?spaces=drive&q=${encodeSegment(query)}&fields=$fields" +
                            "&pageSize=200&supportsAllDrives=true&includeItemsFromAllDrives=true$token",
                        operation = operation,
                        driveFileId = driveFileId,
                    )
                if (json.optBoolean("incompleteSearch")) throw IOException("Google Drive did not return a complete catalog.")
                val files = json.getJSONArray("files")
                for (index in 0 until files.length()) add(files.getJSONObject(index))
                page = json.optString("nextPageToken").ifBlank { null }
            } while (page != null)
        }

    private fun catalogEntry(item: JSONObject): RemoteCatalogEntry {
        val checksum = item.optString("md5Checksum").ifBlank { null }
        val revision = item.optString("headRevisionId").ifBlank { null }
        return RemoteCatalogEntry(
            provider = providerId,
            locator = item.getString("id"),
            name = item.getString("name"),
            sizeBytes = item.optString("size").toLongOrNull() ?: 0L,
            etag = revision?.let { "revision:$it${checksum?.let { hash -> ":$hash" }.orEmpty()}" } ?: checksum,
            modifiedAt = item.optString("modifiedTime").ifBlank { null },
            mimeType = item.optString("mimeType").ifBlank { null },
            checksum = checksum,
            revision = revision,
        )
    }

    private fun headBlocking(
        locator: String,
        email: String = currentAccount(),
    ): RemoteCatalogEntry? {
        val startedNs = System.nanoTime()
        return request(
            "$DRIVE_API_BASE/files/${encodeSegment(locator)}?fields=${encodeSegment(FILE_FIELDS)}&supportsAllDrives=true",
            expectedAccount = email,
            acceptMissing = true,
            operation = "head_metadata",
            driveFileId = locator,
        ) { connection ->
            val durationMs = (System.nanoTime() - startedNs) / 1_000_000.0
            val found =
                if (connection.responseCode == 404) {
                    null
                } else {
                    val item = readJson(connection)
                    if (item.optBoolean("trashed")) null else catalogEntry(item)
                }
            EntangleTelemetry.clientOrNull()?.onDriveMetadataFetched(
                operation = "head_metadata",
                driveFileId = locator,
                httpStatusCategory = httpStatusCategory(connection.responseCode),
                itemCount = if (found != null) 1 else 0,
                durationMs = durationMs,
            )
            found
        }
    }

    private fun currentAccount(): String =
        prefs.accountEmail ?: throw DriveAuthorizationException("Connect Google Drive to open this original.")

    private fun <T> request(
        url: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        body: ByteArray? = null,
        readTimeout: Int = 20_000,
        attempts: Int = 4,
        acceptMissing: Boolean = false,
        expectedAccount: String? = null,
        suppliedToken: String? = null,
        operation: String = method.lowercase(),
        driveFileId: String? = null,
        read: (HttpURLConnection) -> T,
    ): T {
        val overallStartNs = System.nanoTime()
        val email = expectedAccount ?: if (suppliedToken == null) currentAccount() else null
        var token = suppliedToken ?: requestToken(requireNotNull(email))
        var renewed = false
        var retries = 0
        while (true) {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            if (email != null && email != currentAccount()) throw DriveAuthorizationException("The Google Drive account changed.")
            val conn =
                openConnection(URL(url)).apply {
                    requestMethod = method
                    instanceFollowRedirects = false
                    connectTimeout = minOf(10_000, readTimeout)
                    this.readTimeout = readTimeout
                    setRequestProperty("Authorization", "Bearer $token")
                    headers.forEach(::setRequestProperty)
                }
            var retryAfter = 0L
            var refresh = false
            try {
                if (body != null) {
                    conn.doOutput = true
                    conn.setFixedLengthStreamingMode(body.size)
                    conn.outputStream.use { it.write(body) }
                }
                val code = conn.responseCode
                if (code in 200..299 || (acceptMissing && code == 404)) return read(conn)
                val detail = conn.errorStream?.use { String(it.readUpTo(16_384), Charsets.UTF_8) }.orEmpty()
                refresh = code == 401 && !renewed && email != null
                if (code == 401 && !refresh) {
                    if (email != null) authorization.rejectAccount(email)
                    EntangleTelemetry.clientOrNull()?.onDriveRequestFailed(
                        operation = operation,
                        driveFileId = driveFileId,
                        httpStatusCode = code,
                        httpStatusCategory = httpStatusCategory(code),
                        failureCategory = "auth_expired",
                        durationMs = (System.nanoTime() - overallStartNs) / 1_000_000.0,
                    )
                    throw DriveAuthorizationException("Google Drive access expired. Reconnect and try again.")
                }
                if (code == 412) {
                    EntangleTelemetry.clientOrNull()?.onDriveRequestFailed(
                        operation = operation,
                        driveFileId = driveFileId,
                        httpStatusCode = code,
                        httpStatusCategory = httpStatusCategory(code),
                        failureCategory = "revision_conflict",
                        durationMs = (System.nanoTime() - overallStartNs) / 1_000_000.0,
                    )
                    throw DriveEditionChangedException()
                }
                val retryable =
                    code == 429 ||
                        code in 500..599 ||
                        (code == 403 && ("rateLimitExceeded" in detail || "userRateLimitExceeded" in detail))
                if (!refresh && (!retryable || retries + 1 >= attempts)) {
                    EntangleTelemetry.clientOrNull()?.onDriveRequestFailed(
                        operation = operation,
                        driveFileId = driveFileId,
                        httpStatusCode = code,
                        httpStatusCategory = httpStatusCategory(code),
                        failureCategory = if (code == 429) "rate_limited" else "http_error",
                        durationMs = (System.nanoTime() - overallStartNs) / 1_000_000.0,
                    )
                    throw DriveHttpException(code)
                }
                retryAfter = conn
                    .getHeaderField("Retry-After")
                    ?.toLongOrNull()
                    ?.coerceIn(0, 60)
                    ?.times(1_000L) ?: 0L
            } catch (io: IOException) {
                if (io is DriveHttpException || io is DriveEditionChangedException || io is DriveAuthorizationException) {
                    throw io
                }
                EntangleTelemetry.clientOrNull()?.onDriveRequestFailed(
                    operation = operation,
                    driveFileId = driveFileId,
                    httpStatusCode = null,
                    httpStatusCategory = "network_error",
                    failureCategory = classifyDriveFailure(io),
                    durationMs = (System.nanoTime() - overallStartNs) / 1_000_000.0,
                )
                throw io
            } finally {
                conn.disconnect()
            }
            if (refresh) {
                token = requestToken(requireNotNull(email), rejected = token)
                renewed = true
            } else {
                val wait = DriveRetryPolicy.delayMs(retries, retryAfter, Random.nextLong(DriveRetryPolicy.JITTER_MS))
                if (wait >= readTimeout) {
                    EntangleTelemetry.clientOrNull()?.onDriveRequestFailed(
                        operation = operation,
                        driveFileId = driveFileId,
                        httpStatusCode = 429,
                        httpStatusCategory = "429_rate_limit",
                        failureCategory = "backoff_budget_exceeded",
                        durationMs = (System.nanoTime() - overallStartNs) / 1_000_000.0,
                    )
                    throw IOException("Drive is throttling this request. Try again shortly.")
                }
                try {
                    Thread.sleep(wait)
                } catch (interrupted: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException("Drive request interrupted")
                }
                retries++
            }
        }
    }

    private fun httpStatusCategory(code: Int?): String =
        when {
            code == null -> "network_error"
            code in 200..299 -> "2xx"
            code == 401 -> "401_unauthorized"
            code == 403 -> "403_forbidden"
            code == 404 -> "404_not_found"
            code == 412 -> "412_precondition_failed"
            code == 429 -> "429_rate_limit"
            code in 400..499 -> "4xx_client"
            code in 500..599 -> "5xx_server"
            else -> "other_$code"
        }

    private fun classifyDriveFailure(error: Throwable): String =
        when (error) {
            is RangeUnsupportedException -> "range_unsupported"
            is DriveEditionChangedException -> "edition_changed"
            is DriveAuthorizationException -> "auth_error"
            is java.net.SocketTimeoutException -> "timeout"
            else -> "network_or_io"
        }

    private fun requestToken(
        email: String,
        rejected: String? = null,
    ): String = tokenProvider?.invoke(email, rejected) ?: authorization.token(email, rejected)

    private fun driveJson(
        url: String,
        operation: String = "drive_json",
        driveFileId: String? = null,
    ): JSONObject = request(url, operation = operation, driveFileId = driveFileId) { readJson(it) }

    private fun readJson(conn: HttpURLConnection): JSONObject = conn.inputStream.bufferedReader().use { JSONObject(it.readText()) }

    class DriveHttpException(
        val status: Int,
    ) : IOException(
            when (status) {
                403 -> "Google Drive denied access. Check that the file is shared with Entangle and allows downloads."
                404 -> "This file is no longer available in Google Drive."
                else -> "Google Drive request failed (HTTP $status)."
            },
        )

    private fun ensureEntangleFolder(email: String): String =
        synchronized(folderLock) {
            prefs.driveFolderId()?.let { id ->
                if (headBlocking(id, email)?.mimeType == FOLDER_MIME) return@synchronized id
            }
            val query = encodeSegment("name = 'Entangle Library' and mimeType = '$FOLDER_MIME' and trashed = false")
            val existing =
                request("$DRIVE_API_BASE/files?q=$query&fields=files(id)", expectedAccount = email, read = ::readJson)
                    .optJSONArray("files")
                    ?.optJSONObject(0)
                    ?.getString("id")
            val folderId =
                existing ?: request(
                    "$DRIVE_API_BASE/files",
                    method = "POST",
                    headers = mapOf("Content-Type" to "application/json; charset=UTF-8"),
                    body =
                        JSONObject()
                            .put("name", "Entangle Library")
                            .put("mimeType", FOLDER_MIME)
                            .toString()
                            .toByteArray(),
                    attempts = 1,
                    expectedAccount = email,
                    read = ::readJson,
                ).getString("id")
            prefs.saveDriveFolderId(email, folderId)
            folderId
        }

    private fun startResumableUpload(
        email: String,
        metadataJson: String,
        totalBytes: Long,
        mimeType: String,
    ): URL =
        request(
            "https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&fields=${encodeSegment(FILE_FIELDS)}",
            method = "POST",
            headers =
                mapOf(
                    "Content-Type" to "application/json; charset=UTF-8",
                    "X-Upload-Content-Type" to mimeType,
                    "X-Upload-Content-Length" to totalBytes.toString(),
                ),
            body = metadataJson.toByteArray(),
            attempts = 1,
            expectedAccount = email,
        ) { connection ->
            val location = connection.getHeaderField("Location") ?: throw IOException("Drive did not return an upload session.")
            URL(location).also {
                if (it.protocol != "https" ||
                    it.host != "www.googleapis.com"
                ) {
                    throw IOException("Drive returned an invalid upload session.")
                }
            }
        }

    private fun uploadFileInChunks(
        sessionUrl: URL,
        file: File,
        totalBytes: Long,
        mimeType: String,
        email: String,
    ): JSONObject {
        val buffer = ByteArray(4 * 1024 * 1024)
        var offset = 0L
        RandomAccessFile(file, "r").use { input ->
            while (offset < totalBytes) {
                if (email != currentAccount()) throw DriveAuthorizationException("The Google Drive account changed during upload.")
                val filled = minOf(buffer.size.toLong(), totalBytes - offset).toInt()
                input.seek(offset)
                input.readFully(buffer, 0, filled)
                val connection =
                    openConnection(sessionUrl).apply {
                        requestMethod = "PUT"
                        instanceFollowRedirects = false
                        doOutput = true
                        connectTimeout = 15_000
                        readTimeout = 60_000
                        setFixedLengthStreamingMode(filled)
                        setRequestProperty("Content-Type", mimeType)
                        setRequestProperty("Content-Range", "bytes $offset-${offset + filled - 1}/$totalBytes")
                    }
                try {
                    connection.outputStream.use { it.write(buffer, 0, filled) }
                    val status = connection.responseCode
                    if (status in 200..299) return readJson(connection)
                    if (status != 308) throw DriveHttpException(status)
                    val acknowledged = uploadedOffset(connection.getHeaderField("Range"))
                    if (acknowledged !in (offset + 1)..(offset + filled)) {
                        throw IOException("Google Drive did not acknowledge this upload chunk.")
                    }
                    offset = acknowledged
                } finally {
                    connection.disconnect()
                }
            }
        }
        throw IOException("Google Drive upload ended without confirming the new original.")
    }

    private fun encodeSegment(segment: String): String = URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

    companion object {
        const val DRIVE_API_BASE = "https://www.googleapis.com/drive/v3"
        const val FOLDER_MIME = "application/vnd.google-apps.folder"
        private const val FILE_FIELDS = "id,name,size,md5Checksum,headRevisionId,mimeType,modifiedTime,trashed"
        private val folderLock = Any()
        private const val MAX_OTHER_PARTIAL_BYTES = 128L * 1024 * 1024
    }
}

internal class DriveEditionChangedException : IOException("Drive has a different edition of this book. Sync Drive to index it.")

internal fun RemoteCatalogEntry.matchesDriveEdition(recorded: String?): Boolean =
    recorded != null && (recorded == etag || recorded == checksum || recorded == revision)

internal fun uploadedOffset(range: String?): Long =
    range
        ?.takeIf { it.startsWith("bytes=0-") }
        ?.substringAfterLast('-')
        ?.toLongOrNull()
        ?.let { it + 1 } ?: 0L

private val contentRange = Regex("bytes ([0-9]+)-([0-9]+)/([0-9]+)")

internal fun validateRange(
    header: String?,
    start: Long,
    end: Long,
    size: Long,
) {
    val groups = header?.let(contentRange::matchEntire)?.groupValues
    if (groups == null ||
        groups[1].toLongOrNull() != start ||
        groups[2].toLongOrNull() != end ||
        groups[3].toLongOrNull() != size
    ) {
        throw RangeUnsupportedException("Google Drive returned an invalid byte range.")
    }
}

internal fun copyDriveBytes(
    input: java.io.InputStream,
    output: java.io.OutputStream,
    limit: Long,
    onProgress: (Long) -> Unit = {},
) {
    val buffer = ByteArray(64 * 1024)
    var remaining = limit
    while (remaining > 0) {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
        val count = input.read(buffer, 0, minOf(buffer.size.toLong(), remaining).toInt())
        if (count < 0) throw IOException("Drive download was interrupted. It will resume on retry.")
        output.write(buffer, 0, count)
        remaining -= count
        onProgress(limit - remaining)
    }
}

private fun File.outputStream(append: Boolean) = java.io.FileOutputStream(this, append)

private fun String.sha256() = MessageDigest.getInstance("SHA-256").digest(toByteArray()).toHex()

internal fun digestFile(
    file: File,
    algorithm: String,
): String {
    val digest = MessageDigest.getInstance(algorithm)
    file.inputStream().use { input ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return digest.digest().toHex()
}

private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

private fun java.io.InputStream.readUpTo(limit: Int): ByteArray {
    val buffer = ByteArray(limit)
    var count = 0
    while (count < limit) {
        val read = read(buffer, count, limit - count)
        if (read < 0) break
        count += read
    }
    return if (count == limit) buffer else buffer.copyOf(count)
}
