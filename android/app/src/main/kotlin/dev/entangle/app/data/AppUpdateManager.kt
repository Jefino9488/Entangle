package dev.entangle.app.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import dev.entangle.app.BuildConfig
import dev.entangle.app.domain.AppUpdateRelease
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.Locale

interface AppUpdateTransport {
    suspend fun fetchText(
        url: String,
        accept: String,
    ): String

    suspend fun downloadFile(
        url: String,
        destination: File,
        expectedTotalBytes: Long,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    )
}

class HttpAppUpdateTransport : AppUpdateTransport {
    override suspend fun fetchText(
        url: String,
        accept: String,
    ): String =
        withContext(Dispatchers.IO) {
            openFollowHttps(url, accept) { conn ->
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    val text = reader.readText()
                    require(text.length <= MAX_TEXT_BYTES) { "Update metadata response exceeded limit." }
                    text
                }
            }
        }

    override suspend fun downloadFile(
        url: String,
        destination: File,
        expectedTotalBytes: Long,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val partFile = File(destination.parentFile, "${destination.name}.part")
        partFile.delete()
        try {
            openFollowHttps(url, "application/vnd.android.package-archive") { conn ->
                val contentLength =
                    if (conn.contentLengthLong > 0L) conn.contentLengthLong else expectedTotalBytes
                require(contentLength <= MAX_APK_BYTES) { "Update APK exceeds maximum allowed size." }
                val buffer = ByteArray(32 * 1024)
                var downloaded = 0L
                var lastProgressAt = 0L
                conn.inputStream.use { input ->
                    FileOutputStream(partFile).use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            downloaded += read
                            require(downloaded <= MAX_APK_BYTES) { "Update APK exceeded maximum allowed size." }
                            output.write(buffer, 0, read)
                            val now = System.currentTimeMillis()
                            if (downloaded == contentLength || now - lastProgressAt >= 120L) {
                                lastProgressAt = now
                                onProgress(downloaded, contentLength.coerceAtLeast(downloaded))
                            }
                        }
                        output.fd.sync()
                    }
                }
                onProgress(downloaded, contentLength.coerceAtLeast(downloaded))
            }
            if (!partFile.renameTo(destination)) {
                partFile.copyTo(destination, overwrite = true)
                partFile.delete()
            }
        } catch (t: Throwable) {
            partFile.delete()
            throw t
        }
    }

    private fun <T> openFollowHttps(
        initialUrl: String,
        accept: String,
        reader: (HttpURLConnection) -> T,
    ): T {
        var currentUrl = initialUrl
        for (hop in 0 until MAX_REDIRECTS) {
            require(AppUpdateProtocol.isSafeHttpsUrl(currentUrl)) {
                "Blocked untrusted update URL."
            }
            val conn =
                (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 15_000
                    readTimeout = 30_000
                    requestMethod = "GET"
                    setRequestProperty("Accept", accept)
                    setRequestProperty("User-Agent", "Entangle-Android/${BuildConfig.VERSION_NAME}")
                }
            try {
                val status = conn.responseCode
                if (status in setOf(301, 302, 303, 307, 308)) {
                    val location = conn.getHeaderField("Location") ?: throw IOException("Missing redirect URL.")
                    currentUrl = URL(URL(currentUrl), location).toString()
                    continue
                }
                if (status != HttpURLConnection.HTTP_OK) {
                    val detail =
                        when (status) {
                            403, 429 -> "GitHub update API rate limit reached. Try again later."
                            404 -> "No published GitHub releases found yet."
                            else -> "Update server returned HTTP $status."
                        }
                    throw IOException(detail)
                }
                return reader(conn)
            } finally {
                conn.disconnect()
            }
        }
        throw IOException("Too many redirects while contacting update server.")
    }

    companion object {
        private const val MAX_REDIRECTS = 6
        private const val MAX_TEXT_BYTES = 2 * 1024 * 1024
        private const val MAX_APK_BYTES = 250L * 1024L * 1024L
    }
}

data class VerifiedUpdateApk(
    val file: File,
    val sha256Hex: String,
)

class AppUpdateManager(
    private val context: Context,
    private val transport: AppUpdateTransport = HttpAppUpdateTransport(),
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun defaultIncludePreReleases(): Boolean {
        val current = EntangleSemVer.parse(BuildConfig.VERSION_NAME)
        return BuildConfig.DEBUG || (current != null && current.major == 0)
    }

    fun includePreReleases(): Boolean =
        if (prefs.contains(KEY_INCLUDE_PRERELEASES)) {
            prefs.getBoolean(KEY_INCLUDE_PRERELEASES, defaultIncludePreReleases())
        } else {
            defaultIncludePreReleases()
        }

    fun setIncludePreReleases(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_INCLUDE_PRERELEASES, enabled).apply()
    }

    fun lastCheckedAtMs(): Long? = prefs.getLong(KEY_LAST_CHECKED_MS, 0L).takeIf { it > 0L }

    fun shouldAutoCheck(nowMs: Long = System.currentTimeMillis()): Boolean {
        val last = lastCheckedAtMs() ?: return true
        return nowMs - last >= AUTO_CHECK_INTERVAL_MS
    }

    fun updatesDir(): File = File(context.cacheDir, "updates").apply { mkdirs() }

    fun clearStaleApks(keepFile: File? = null) {
        val keepPath = keepFile?.absolutePath
        updatesDir().listFiles()?.forEach { child ->
            if (child.isFile && child.absolutePath != keepPath) {
                child.delete()
            }
        }
    }

    fun existingVerifiedApk(release: AppUpdateRelease): VerifiedUpdateApk? {
        val target = apkFileFor(release)
        if (!target.isFile || target.length() <= 0L) return null
        if (!hasZipMagic(target) || !matchesCurrentPackage(target)) return null
        val savedTag = prefs.getString(KEY_VERIFIED_TAG, null)
        val savedHash = prefs.getString(KEY_VERIFIED_SHA256, null)
        if (savedTag != release.tagName || savedHash.isNullOrBlank()) return null
        val actual = computeSha256(target)
        return if (actual == savedHash) VerifiedUpdateApk(target, actual) else null
    }

    suspend fun checkForUpdates(
        includePreReleases: Boolean = includePreReleases(),
        currentVersionName: String = BuildConfig.VERSION_NAME,
        currentIsDebug: Boolean = BuildConfig.DEBUG,
        preferredAbis: List<String> = Build.SUPPORTED_ABIS.toList(),
    ): AppUpdateRelease? {
        val json =
            transport.fetchText(
                url = AppUpdateProtocol.RELEASES_API_URL,
                accept = "application/vnd.github+json",
            )
        prefs.edit().putLong(KEY_LAST_CHECKED_MS, System.currentTimeMillis()).apply()
        return AppUpdateProtocol.selectLatestUpdate(
            releasesJson = json,
            currentVersionName = currentVersionName,
            currentIsDebug = currentIsDebug,
            includePreReleases = includePreReleases,
            preferredAbis = preferredAbis,
        )
    }

    suspend fun downloadAndVerify(
        release: AppUpdateRelease,
        onProgress: (downloadedBytes: Long, totalBytes: Long) -> Unit,
    ): VerifiedUpdateApk =
        withContext(Dispatchers.IO) {
            existingVerifiedApk(release)?.let { existing ->
                onProgress(existing.file.length(), existing.file.length())
                return@withContext existing
            }
            val dest = apkFileFor(release)
            clearStaleApks()
            transport.downloadFile(
                url = release.apkUrl,
                destination = dest,
                expectedTotalBytes = release.apkSizeBytes,
                onProgress = onProgress,
            )
            try {
                check(hasZipMagic(dest)) { "Downloaded file is not a valid Android APK package." }
                check(matchesCurrentPackage(dest)) {
                    "Downloaded APK package ID does not match ${context.packageName}."
                }
                val actualHash = computeSha256(dest)
                val shaUrl = release.sha256Url
                if (shaUrl != null) {
                    val sumsText = transport.fetchText(shaUrl, "text/plain")
                    val expectedHash = AppUpdateProtocol.parseExpectedSha256(sumsText, release.apkName)
                    check(!expectedHash.isNullOrBlank()) {
                        "SHA-256 entry for ${release.apkName} was missing from SHA256SUMS.txt."
                    }
                    check(actualHash.equals(expectedHash, ignoreCase = true)) {
                        "Downloaded APK failed SHA-256 integrity verification."
                    }
                }
                prefs
                    .edit()
                    .putString(KEY_VERIFIED_TAG, release.tagName)
                    .putString(KEY_VERIFIED_SHA256, actualHash)
                    .apply()
                VerifiedUpdateApk(dest, actualHash)
            } catch (t: Throwable) {
                dest.delete()
                throw t
            }
        }

    fun canInstallPackages(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }

    fun buildInstallIntent(apkFile: File): Intent {
        val uri =
            FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile,
            )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    fun buildUnknownSourcesSettingsIntent(): Intent =
        Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    private fun apkFileFor(release: AppUpdateRelease): File {
        val safeTag = release.tagName.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(updatesDir(), "entangle-$safeTag.apk")
    }

    private fun hasZipMagic(file: File): Boolean =
        runCatching {
            if (file.length() < 4L) return false
            RandomAccessFile(file, "r").use { raf ->
                val header = ByteArray(4)
                raf.readFully(header)
                header[0] == 0x50.toByte() && header[1] == 0x4B.toByte()
            }
        }.getOrDefault(false)

    private fun matchesCurrentPackage(file: File): Boolean {
        val info =
            @Suppress("DEPRECATION")
            context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
        return info?.packageName == context.packageName
    }

    private fun computeSha256(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(32 * 1024)
        file.inputStream().use { input ->
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                md.update(buffer, 0, read)
            }
        }
        return md.digest().joinToString("") { byte -> "%02x".format(Locale.ROOT, byte) }
    }

    companion object {
        private const val PREFS_NAME = "entangle_updates"
        private const val KEY_INCLUDE_PRERELEASES = "include_prereleases"
        private const val KEY_LAST_CHECKED_MS = "last_checked_ms"
        private const val KEY_VERIFIED_TAG = "verified_tag"
        private const val KEY_VERIFIED_SHA256 = "verified_sha256"
        private const val AUTO_CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L
    }
}
