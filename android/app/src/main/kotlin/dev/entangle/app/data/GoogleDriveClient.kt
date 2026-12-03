package dev.entangle.app.data

import android.content.Context
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent
import dev.entangle.app.domain.RemoteCatalogEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.UnknownHostException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

internal object AppForegroundState {
    private val resumed = MutableStateFlow(true)

    fun setResumed(isResumed: Boolean) {
        resumed.value = isResumed
    }

    suspend fun awaitResumed(timeoutMs: Long = 15_000L) {
        if (resumed.value) return
        withTimeoutOrNull(timeoutMs) {
            resumed.first { it }
        }
    }
}

internal data class PkceSession(
    val codeVerifier: String,
    val codeChallenge: String,
    val state: String,
    val redirectUri: String,
)

/**
 * Google Drive REST v3 client scoped strictly to `drive.file` + `userinfo.email`
 * (non-sensitive scopes: no restricted-scope CASA audit, user-owned files only).
 */
internal class GoogleDriveClient(
    private val prefs: CloudPreferences,
) : RemoteSourceClient {
    override val providerId: String = "google_drive"

    fun createPkceSession(redirectUri: String): PkceSession {
        val random = SecureRandom()
        val verifierBytes = ByteArray(48).also(random::nextBytes)
        val verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(verifierBytes)
        val challengeBytes = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(challengeBytes)
        val stateBytes = ByteArray(16).also(random::nextBytes)
        val state = Base64.getUrlEncoder().withoutPadding().encodeToString(stateBytes)
        return PkceSession(verifier, challenge, state, redirectUri)
    }

    fun buildAuthorizationUrl(
        clientId: String,
        pkce: PkceSession,
    ): Uri =
        Uri
            .parse(AUTH_ENDPOINT)
            .buildUpon()
            .appendQueryParameter("client_id", clientId.trim())
            .appendQueryParameter("redirect_uri", pkce.redirectUri)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("scope", "$DRIVE_FILE_SCOPE $EMAIL_SCOPE")
            .appendQueryParameter("access_type", "offline")
            .appendQueryParameter("prompt", "consent select_account")
            .appendQueryParameter("code_challenge", pkce.codeChallenge)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("state", pkce.state)
            .build()

    /**
     * Runs OAuth 2.0 Authorization Code + PKCE in Chrome Custom Tabs using an RFC 8252
     * localhost loopback redirect listener so no embedded WebView or client secret is needed.
     */
    suspend fun signInInteractive(
        context: Context,
        clientId: String = "",
        clientSecret: String = "",
    ): String =
        withContext(Dispatchers.IO) {
            val existing = prefs.googleDriveConfig()
            val resolvedId = clientId.trim().ifBlank { existing.clientId }
            val resolvedSecret = clientSecret.trim().ifBlank { existing.clientSecret }
            require(resolvedId.isNotBlank()) { "Add GOOGLE_DRIVE_CLIENT_ID in local.properties or enter an OAuth Client ID first." }
            if (clientId.isNotBlank() || clientSecret.isNotBlank()) {
                prefs.saveGoogleClientId(resolvedId, resolvedSecret)
            }

            ServerSocket(0, 1, InetAddress.getByName("127.0.0.1")).use { server ->
                server.soTimeout = 180_000
                val redirectUri = "http://127.0.0.1:${server.localPort}/oauth2redirect"
                val pkce = createPkceSession(redirectUri)
                val authUrl = buildAuthorizationUrl(resolvedId, pkce)

                withContext(Dispatchers.Main) {
                    CustomTabsIntent.Builder().build().launchUrl(context, authUrl)
                }

                val code = awaitLoopbackAuthCode(server, pkce.state)
                // Wait for Entangle to return to foreground so MIUI/Android restores DNS/network.
                AppForegroundState.awaitResumed(timeoutMs = 15_000L)
                exchangeCodeForTokens(resolvedId, resolvedSecret, code, pkce)
            }
        }

    suspend fun exchangeCodeForTokens(
        clientId: String,
        clientSecret: String,
        authCode: String,
        pkce: PkceSession,
    ): String =
        withContext(Dispatchers.IO) {
            val fields =
                linkedMapOf(
                    "code" to authCode,
                    "client_id" to clientId,
                    "redirect_uri" to pkce.redirectUri,
                    "grant_type" to "authorization_code",
                    "code_verifier" to pkce.codeVerifier,
                )
            if (clientSecret.isNotBlank()) {
                fields["client_secret"] = clientSecret
            }
            val body = formEncode(fields)
            val json = postFormWithForegroundRetry(TOKEN_ENDPOINT, body)
            val accessToken = json.getString("access_token")
            val refreshToken = json.optString("refresh_token").takeIf { it.isNotBlank() }
            val expiresIn = json.optLong("expires_in", 3600L)
            val expiresAt = System.currentTimeMillis() + (expiresIn * 1000L)
            val email = fetchUserEmail(accessToken)
            prefs.saveGoogleTokens(accessToken, refreshToken, expiresAt, email)
            email ?: "Connected Google Account"
        }

    private suspend fun postFormWithForegroundRetry(
        endpoint: String,
        body: String,
    ): JSONObject {
        var lastError: UnknownHostException? = null
        repeat(8) { attempt ->
            try {
                return postForm(endpoint, body)
            } catch (dnsError: UnknownHostException) {
                lastError = dnsError
                AppForegroundState.awaitResumed(timeoutMs = 3_000L)
                delay(400L * (attempt + 1).coerceAtMost(4))
            }
        }
        throw lastError ?: IOException("Unable to reach Google OAuth server.")
    }

    override suspend fun uploadFile(
        remoteName: String,
        file: File,
        mimeType: String,
    ): RemoteCatalogEntry =
        withContext(Dispatchers.IO) {
            require(file.isFile) { "Local file does not exist for upload." }
            val token = ensureValidAccessToken()
            val folderId = ensureEntangleFolder(token)
            val totalBytes = file.length()
            val metadata =
                JSONObject()
                    .put("name", remoteName)
                    .put("mimeType", mimeType)
                    .put("parents", org.json.JSONArray().put(folderId))
                    .toString()

            val sessionUrl = startResumableUpload(token, metadata, totalBytes, mimeType)
            val uploadedJson = uploadFileInChunks(sessionUrl, file, totalBytes, mimeType)
            RemoteCatalogEntry(
                provider = providerId,
                locator = uploadedJson.getString("id"),
                name = uploadedJson.optString("name", remoteName),
                sizeBytes = uploadedJson.optString("size").toLongOrNull() ?: totalBytes,
                etag = uploadedJson.optString("md5Checksum").takeIf { it.isNotBlank() },
                modifiedAt = uploadedJson.optString("modifiedTime").takeIf { it.isNotBlank() },
                mimeType = mimeType,
            )
        }

    override suspend fun downloadFile(
        locator: String,
        destination: File,
    ) {
        withContext(Dispatchers.IO) {
            val token = ensureValidAccessToken()
            val url = URL("$DRIVE_API_BASE/files/${encodeSegment(locator)}?alt=media")
            val conn =
                (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "GET"
                    connectTimeout = 15_000
                    readTimeout = 60_000
                    setRequestProperty("Authorization", "Bearer $token")
                }
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    val err =
                        conn.errorStream
                            ?.bufferedReader()
                            ?.readText()
                            .orEmpty()
                    throw IOException("Google Drive download failed ($code): $err")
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
                    check(part.renameTo(destination)) { "Could not store downloaded PDF." }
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
                val token = ensureValidAccessTokenBlocking()
                val url = URL("$DRIVE_API_BASE/files/${encodeSegment(locator)}?alt=media")
                val conn =
                    (url.openConnection() as HttpURLConnection).apply {
                        requestMethod = "GET"
                        connectTimeout = 15_000
                        readTimeout = 30_000
                        setRequestProperty("Authorization", "Bearer $token")
                        setRequestProperty("Range", "bytes=$startInclusive-$endInclusive")
                    }
                try {
                    val code = conn.responseCode
                    if (code == 200) {
                        throw RangeUnsupportedException("Google Drive ignored Range header for $locator")
                    }
                    if (code != 206 && code !in 200..299) {
                        throw IOException("Drive range read failed ($code)")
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
            val token = ensureValidAccessToken()
            val url = URL("$DRIVE_API_BASE/files/${encodeSegment(locator)}")
            val conn =
                (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "DELETE"
                    connectTimeout = 15_000
                    readTimeout = 20_000
                    setRequestProperty("Authorization", "Bearer $token")
                }
            try {
                val code = conn.responseCode
                if (code !in 200..299 && code != 404) {
                    throw IOException("Could not delete remote Drive file ($code)")
                }
            } finally {
                conn.disconnect()
            }
        }
    }

    override suspend fun listFiles(): List<RemoteCatalogEntry> =
        withContext(Dispatchers.IO) {
            val token = ensureValidAccessToken()
            val query = URLEncoder.encode("trashed = false and mimeType != '$FOLDER_MIME'", "UTF-8")
            val fields = URLEncoder.encode("files(id,name,size,md5Checksum,mimeType,modifiedTime)", "UTF-8")
            val url = URL("$DRIVE_API_BASE/files?q=$query&fields=$fields&pageSize=200&orderBy=modifiedTime desc")
            val json = getJson(url, token)
            val files = json.optJSONArray("files") ?: return@withContext emptyList()
            buildList {
                for (i in 0 until files.length()) {
                    val item = files.getJSONObject(i)
                    add(
                        RemoteCatalogEntry(
                            provider = providerId,
                            locator = item.getString("id"),
                            name = item.getString("name"),
                            sizeBytes = item.optString("size").toLongOrNull() ?: 0L,
                            etag = item.optString("md5Checksum").takeIf { it.isNotBlank() },
                            modifiedAt = item.optString("modifiedTime").takeIf { it.isNotBlank() },
                            mimeType = item.optString("mimeType").takeIf { it.isNotBlank() },
                        ),
                    )
                }
            }
        }

    private fun headBlocking(locator: String): RemoteCatalogEntry? {
        val token = ensureValidAccessTokenBlocking()
        val fields = URLEncoder.encode("id,name,size,md5Checksum,mimeType,modifiedTime,trashed", "UTF-8")
        val url = URL("$DRIVE_API_BASE/files/${encodeSegment(locator)}?fields=$fields")
        val conn =
            (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 20_000
                setRequestProperty("Authorization", "Bearer $token")
            }
        return try {
            if (conn.responseCode == 404) return null
            if (conn.responseCode !in 200..299) throw IOException("Drive metadata failed (${conn.responseCode})")
            val item = JSONObject(conn.inputStream.bufferedReader().readText())
            if (item.optBoolean("trashed", false)) return null
            RemoteCatalogEntry(
                provider = providerId,
                locator = item.getString("id"),
                name = item.optString("name", locator),
                sizeBytes = item.optString("size").toLongOrNull() ?: 0L,
                etag = item.optString("md5Checksum").takeIf { it.isNotBlank() },
                modifiedAt = item.optString("modifiedTime").takeIf { it.isNotBlank() },
                mimeType = item.optString("mimeType").takeIf { it.isNotBlank() },
            )
        } finally {
            conn.disconnect()
        }
    }

    private suspend fun ensureValidAccessToken(): String = withContext(Dispatchers.IO) { ensureValidAccessTokenBlocking() }

    private fun ensureValidAccessTokenBlocking(): String {
        val cfg = prefs.googleDriveConfig()
        val now = System.currentTimeMillis()
        if (!cfg.accessToken.isNullOrBlank() && now + 60_000L < cfg.expiresAtMillis) {
            return cfg.accessToken
        }
        val refresh = cfg.refreshToken
        if (!refresh.isNullOrBlank() && cfg.clientId.isNotBlank()) {
            val fields =
                linkedMapOf(
                    "client_id" to cfg.clientId,
                    "refresh_token" to refresh,
                    "grant_type" to "refresh_token",
                )
            if (cfg.clientSecret.isNotBlank()) {
                fields["client_secret"] = cfg.clientSecret
            }
            val body = formEncode(fields)
            val json = postForm(TOKEN_ENDPOINT, body)
            val newToken = json.getString("access_token")
            val expiresIn = json.optLong("expires_in", 3600L)
            prefs.saveGoogleTokens(
                accessToken = newToken,
                refreshToken = json.optString("refresh_token").takeIf { it.isNotBlank() } ?: refresh,
                expiresAtMillis = now + expiresIn * 1000L,
                accountEmail = cfg.accountEmail,
            )
            return newToken
        }
        return cfg.accessToken ?: throw IOException("Sign in to Google Drive in Settings first.")
    }

    private fun ensureEntangleFolder(token: String): String {
        prefs.googleDriveConfig().folderId?.takeIf { it.isNotBlank() }?.let { cachedId ->
            if (headBlocking(cachedId) != null) return cachedId
        }
        val q = URLEncoder.encode("name = 'Entangle Library' and mimeType = '$FOLDER_MIME' and trashed = false", "UTF-8")
        val existing = getJson(URL("$DRIVE_API_BASE/files?q=$q&fields=files(id)"), token)
        val arr = existing.optJSONArray("files")
        if (arr != null && arr.length() > 0) {
            val foundId = arr.getJSONObject(0).getString("id")
            prefs.saveGoogleFolderId(foundId)
            return foundId
        }
        val createBody =
            JSONObject()
                .put("name", "Entangle Library")
                .put("mimeType", FOLDER_MIME)
                .toString()
        val conn =
            (URL("$DRIVE_API_BASE/files").openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 15_000
                readTimeout = 20_000
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            }
        try {
            conn.outputStream.use { it.write(createBody.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) {
                throw IOException("Could not create Entangle Library Drive folder (${conn.responseCode})")
            }
            val createdId = JSONObject(conn.inputStream.bufferedReader().readText()).getString("id")
            prefs.saveGoogleFolderId(createdId)
            return createdId
        } finally {
            conn.disconnect()
        }
    }

    private fun startResumableUpload(
        token: String,
        metadataJson: String,
        totalBytes: Long,
        mimeType: String,
    ): String {
        val url = URL("https://www.googleapis.com/upload/drive/v3/files?uploadType=resumable&fields=id,name,size,md5Checksum,modifiedTime")
        val conn =
            (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("Authorization", "Bearer $token")
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("X-Upload-Content-Type", mimeType)
                setRequestProperty("X-Upload-Content-Length", totalBytes.toString())
            }
        try {
            conn.outputStream.use { it.write(metadataJson.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) {
                val err =
                    conn.errorStream
                        ?.bufferedReader()
                        ?.readText()
                        .orEmpty()
                throw IOException("Could not start Google Drive upload (${conn.responseCode}): $err")
            }
            return conn.getHeaderField("Location")
                ?: throw IOException("Google Drive resumable upload did not return an upload Location header.")
        } finally {
            conn.disconnect()
        }
    }

    private fun uploadFileInChunks(
        sessionUrl: String,
        file: File,
        totalBytes: Long,
        mimeType: String,
    ): JSONObject {
        val chunkSize = 4 * 1024 * 1024 // 4 MiB multiple of 256 KiB required by Drive API
        val buffer = ByteArray(chunkSize)
        var offset = 0L
        FileInputStream(file).use { input ->
            while (offset < totalBytes) {
                var filled = 0
                while (filled < chunkSize) {
                    val read = input.read(buffer, filled, chunkSize - filled)
                    if (read < 0) break
                    filled += read
                }
                if (filled == 0) break
                val endInclusive = offset + filled - 1L
                val conn =
                    (URL(sessionUrl).openConnection() as HttpURLConnection).apply {
                        requestMethod = "PUT"
                        doOutput = true
                        connectTimeout = 15_000
                        readTimeout = 60_000
                        setFixedLengthStreamingMode(filled)
                        setRequestProperty("Content-Type", mimeType)
                        setRequestProperty("Content-Range", "bytes $offset-$endInclusive/$totalBytes")
                    }
                try {
                    conn.outputStream.use { it.write(buffer, 0, filled) }
                    val code = conn.responseCode
                    if (code == 308) {
                        offset += filled
                    } else if (code in 200..299) {
                        return JSONObject(conn.inputStream.bufferedReader().readText())
                    } else {
                        val err =
                            conn.errorStream
                                ?.bufferedReader()
                                ?.readText()
                                .orEmpty()
                        throw IOException("Google Drive chunk upload failed ($code): $err")
                    }
                } finally {
                    conn.disconnect()
                }
            }
        }
        throw IOException("Google Drive upload ended before receiving completion metadata.")
    }

    private fun awaitLoopbackAuthCode(
        server: ServerSocket,
        expectedState: String,
    ): String {
        repeat(10) {
            server.accept().use { socket ->
                val reader = socket.getInputStream().bufferedReader()
                val requestLine = reader.readLine()
                if (requestLine.isNullOrBlank()) {
                    return@use
                }
                val pathWithQuery = requestLine.split(" ").getOrNull(1) ?: "/"
                val pathOnly = pathWithQuery.substringBefore('?')
                if (pathOnly != "/oauth2redirect") {
                    val empty = "HTTP/1.1 204 No Content\r\nConnection: close\r\n\r\n"
                    socket.getOutputStream().write(empty.toByteArray(Charsets.UTF_8))
                    socket.getOutputStream().flush()
                    return@use
                }
                val parsed = parseOAuthRedirectQuery(pathWithQuery.substringAfter('?', ""))
                val html =
                    if (parsed.error != null) {
                        "<html><body><h3>Entangle sign-in cancelled</h3><p>${parsed.error}</p>" +
                            "<p><a href=\"entangle://oauth-return\">Return to Entangle</a></p>" +
                            "<script>window.location.replace('entangle://oauth-return');</script></body></html>"
                    } else {
                        "<html><body><h3>Signed in to Entangle</h3><p>Returning to Entangle…</p>" +
                            "<p><a href=\"entangle://oauth-return\">Return to Entangle</a></p>" +
                            "<script>window.location.replace('entangle://oauth-return');</script></body></html>"
                    }
                val htmlBytes = html.toByteArray(Charsets.UTF_8)
                val response =
                    "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${htmlBytes.size}\r\nConnection: close\r\n\r\n"
                socket.getOutputStream().write(response.toByteArray(Charsets.UTF_8))
                socket.getOutputStream().write(htmlBytes)
                socket.getOutputStream().flush()

                if (parsed.error != null) {
                    throw IOException("Google sign-in failed: ${parsed.error}")
                }
                if (parsed.state != expectedState) {
                    throw IOException("OAuth state mismatch during sign-in.")
                }
                return parsed.code ?: throw IOException("No authorization code received.")
            }
        }
        throw IOException("Timed out waiting for Google OAuth redirect.")
    }

    private fun fetchUserEmail(accessToken: String): String? =
        runCatching {
            val json = getJson(URL("https://www.googleapis.com/oauth2/v2/userinfo"), accessToken)
            json.optString("email").takeIf { it.isNotBlank() }
        }.getOrNull()

    private fun getJson(
        url: URL,
        token: String,
    ): JSONObject {
        val conn =
            (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 15_000
                readTimeout = 20_000
                setRequestProperty("Authorization", "Bearer $token")
            }
        try {
            if (conn.responseCode !in 200..299) {
                val err =
                    conn.errorStream
                        ?.bufferedReader()
                        ?.readText()
                        .orEmpty()
                throw IOException("Google Drive API error (${conn.responseCode}): $err")
            }
            return JSONObject(conn.inputStream.bufferedReader().readText())
        } finally {
            conn.disconnect()
        }
    }

    private fun postForm(
        endpoint: String,
        body: String,
    ): JSONObject {
        val conn =
            (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = 15_000
                readTimeout = 20_000
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            }
        try {
            conn.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) {
                val err =
                    conn.errorStream
                        ?.bufferedReader()
                        ?.readText()
                        .orEmpty()
                throw IOException("Google token error (${conn.responseCode}): $err")
            }
            return JSONObject(conn.inputStream.bufferedReader().readText())
        } finally {
            conn.disconnect()
        }
    }

    private fun formEncode(params: Map<String, String>): String =
        params.entries.joinToString("&") { (k, v) ->
            "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}"
        }

    private fun encodeSegment(segment: String): String = URLEncoder.encode(segment, "UTF-8").replace("+", "%20")

    internal data class OAuthQueryResult(
        val code: String?,
        val state: String?,
        val error: String?,
    )

    companion object {
        const val AUTH_ENDPOINT = "https://accounts.google.com/o/oauth2/v2/auth"
        const val TOKEN_ENDPOINT = "https://oauth2.googleapis.com/token"
        const val DRIVE_API_BASE = "https://www.googleapis.com/drive/v3"
        const val DRIVE_FILE_SCOPE = "https://www.googleapis.com/auth/drive.file"
        const val EMAIL_SCOPE = "https://www.googleapis.com/auth/userinfo.email"
        const val FOLDER_MIME = "application/vnd.google-apps.folder"

        internal fun parseOAuthRedirectQuery(query: String): OAuthQueryResult {
            val map =
                query
                    .split("&")
                    .filter { it.contains("=") }
                    .associate { pair ->
                        val idx = pair.indexOf('=')
                        URLDecoder.decode(pair.substring(0, idx), "UTF-8") to
                            URLDecoder.decode(pair.substring(idx + 1), "UTF-8")
                    }
            return OAuthQueryResult(
                code = map["code"],
                state = map["state"],
                error = map["error"],
            )
        }
    }
}
