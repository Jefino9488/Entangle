package dev.entangle.app.data

import dev.entangle.app.domain.AppUpdateRelease
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Locale

data class EntangleSemVer(
    val major: Int,
    val minor: Int,
    val patch: Int,
    val preKindRank: Int,
    val preNum: Int,
) : Comparable<EntangleSemVer> {
    override fun compareTo(other: EntangleSemVer): Int {
        if (major != other.major) return major.compareTo(other.major)
        if (minor != other.minor) return minor.compareTo(other.minor)
        if (patch != other.patch) return patch.compareTo(other.patch)
        if (preKindRank != other.preKindRank) return preKindRank.compareTo(other.preKindRank)
        return preNum.compareTo(other.preNum)
    }

    companion object {
        private val regex =
            Regex("^([0-9]+)\\.([0-9]+)\\.([0-9]+)(?:-((test|alpha|beta|rc)\\.?([0-9]*)))?$")

        fun parse(rawVersion: String): EntangleSemVer? {
            val cleaned =
                rawVersion
                    .trim()
                    .removePrefix("v")
                    .removePrefix("V")
                    .substringBefore('+')
                    .removeSuffix("-debug")
            val match = regex.matchEntire(cleaned) ?: return null
            val major = match.groupValues[1].toIntOrNull() ?: return null
            val minor = match.groupValues[2].toIntOrNull() ?: return null
            val patch = match.groupValues[3].toIntOrNull() ?: return null
            val preKind = match.groupValues[5].lowercase(Locale.ROOT)
            val preNumRaw = match.groupValues[6]
            val preKindRank =
                when (preKind) {
                    "test" -> 1
                    "alpha" -> 2
                    "beta" -> 3
                    "rc" -> 4
                    "" -> Int.MAX_VALUE
                    else -> 0
                }
            val preNum =
                if (preKind.isEmpty()) {
                    Int.MAX_VALUE
                } else {
                    preNumRaw.toIntOrNull() ?: 1
                }
            return EntangleSemVer(major, minor, patch, preKindRank, preNum)
        }
    }
}

object AppUpdateProtocol {
    const val REPO_OWNER = "Jefino9488"
    const val REPO_NAME = "Entangle"
    const val RELEASES_API_URL =
        "https://api.github.com/repos/$REPO_OWNER/$REPO_NAME/releases?per_page=15"
    const val RELEASES_PAGE_URL =
        "https://github.com/$REPO_OWNER/$REPO_NAME/releases"

    private val allowedHosts =
        setOf(
            "api.github.com",
            "github.com",
            "release-assets.githubusercontent.com",
            "objects.githubusercontent.com",
        )
    private val checksumLineRegex = Regex("^([0-9a-fA-F]{64})\\s+\\*?(.+)$")

    fun isSafeHttpsUrl(rawUrl: String): Boolean {
        val uri = runCatching { URI(rawUrl.trim()) }.getOrNull() ?: return false
        if (!uri.scheme.equals("https", ignoreCase = true)) return false
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        return host in allowedHosts || host.endsWith(".githubusercontent.com")
    }

    fun normalizedVersionLabel(rawVersion: String): String =
        rawVersion
            .trim()
            .removePrefix("v")
            .removePrefix("V")
            .removeSuffix("-debug")

    fun isRemoteNewer(
        currentVersionName: String,
        remoteTagName: String,
    ): Boolean {
        val current = EntangleSemVer.parse(currentVersionName) ?: return false
        val remote = EntangleSemVer.parse(remoteTagName) ?: return false
        return remote > current
    }

    fun selectLatestUpdate(
        releasesJson: String,
        currentVersionName: String,
        currentIsDebug: Boolean,
        includePreReleases: Boolean,
        preferredAbis: List<String> = emptyList(),
    ): AppUpdateRelease? {
        val array = runCatching { JSONArray(releasesJson) }.getOrNull() ?: return null
        val parsed =
            (0 until array.length()).mapNotNull { i ->
                array.optJSONObject(i)?.let { parseRelease(it, currentIsDebug, preferredAbis) }
            }
        return selectLatestUpdate(
            releases = parsed,
            currentVersionName = currentVersionName,
            includePreReleases = includePreReleases,
        )
    }

    fun selectLatestUpdate(
        releases: List<AppUpdateRelease>,
        currentVersionName: String,
        includePreReleases: Boolean,
    ): AppUpdateRelease? {
        var bestVer: EntangleSemVer? = null
        var bestRelease: AppUpdateRelease? = null
        for (release in releases) {
            if (release.prerelease && !includePreReleases) continue
            if (!isRemoteNewer(currentVersionName, release.tagName)) continue
            val candidateVer = EntangleSemVer.parse(release.tagName) ?: continue
            if (bestVer == null || candidateVer > bestVer) {
                bestVer = candidateVer
                bestRelease = release
            }
        }
        return bestRelease
    }

    fun parseRelease(
        json: JSONObject,
        currentIsDebug: Boolean,
        preferredAbis: List<String> = emptyList(),
    ): AppUpdateRelease? {
        if (json.optBoolean("draft", false)) return null
        val tagName = json.optString("tag_name", "").trim()
        if (tagName.isEmpty() || EntangleSemVer.parse(tagName) == null) return null
        val assets = json.optJSONArray("assets") ?: return null
        val apkAssets = mutableListOf<Triple<String, String, Long>>()
        var sha256Url: String? = null
        for (i in 0 until assets.length()) {
            val asset = assets.optJSONObject(i) ?: continue
            val name = asset.optString("name", "").trim()
            val url = asset.optString("browser_download_url", "").trim()
            val size = asset.optLong("size", 0L)
            if (name.isEmpty() || !isSafeHttpsUrl(url)) continue
            if (name.equals("SHA256SUMS.txt", ignoreCase = true)) {
                sha256Url = url
            } else if (
                name.endsWith(".apk", ignoreCase = true) &&
                !name.endsWith("-unsigned.apk", ignoreCase = true) &&
                size > 0L
            ) {
                apkAssets += Triple(name, url, size)
            }
        }
        if (apkAssets.isEmpty()) return null
        val chosenApk = selectApkAsset(apkAssets, currentIsDebug, preferredAbis) ?: return null
        val title = json.optString("name", "").trim().ifBlank { "Entangle $tagName" }
        val notes = json.optString("body", "").trim()
        val publishedAt = json.optString("published_at", "").trim()
        val prerelease = json.optBoolean("prerelease", false)
        val htmlUrl = json.optString("html_url", "").trim().takeIf { isSafeHttpsUrl(it) } ?: RELEASES_PAGE_URL
        return AppUpdateRelease(
            tagName = tagName,
            versionName = normalizedVersionLabel(tagName),
            title = title,
            notes = notes,
            publishedAtIso = publishedAt,
            prerelease = prerelease,
            apkName = chosenApk.first,
            apkUrl = chosenApk.second,
            apkSizeBytes = chosenApk.third,
            sha256Url = sha256Url,
            htmlUrl = htmlUrl,
        )
    }

    fun parseExpectedSha256(
        checksumsText: String,
        assetName: String,
    ): String? {
        val targetBase = assetName.substringAfterLast('/').lowercase(Locale.ROOT)
        for (rawLine in checksumsText.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val match = checksumLineRegex.matchEntire(line) ?: continue
            val digest = match.groupValues[1].lowercase(Locale.ROOT)
            val fileToken =
                match.groupValues[2]
                    .trim()
                    .removePrefix("./")
                    .substringAfterLast('/')
            if (fileToken.lowercase(Locale.ROOT) == targetBase) {
                return digest
            }
        }
        return null
    }

    private fun selectApkAsset(
        apkAssets: List<Triple<String, String, Long>>,
        currentIsDebug: Boolean,
        preferredAbis: List<String>,
    ): Triple<String, String, Long>? {
        val releaseApks = apkAssets.filterNot { it.first.endsWith("-debug.apk", ignoreCase = true) }
        val abiMatch =
            preferredAbis.firstNotNullOfOrNull { abi ->
                releaseApks.firstOrNull { it.first.contains("-$abi.apk", ignoreCase = true) }
            }
        val universal = releaseApks.firstOrNull { it.first.endsWith("-universal.apk", ignoreCase = true) }
        return if (currentIsDebug) {
            apkAssets.firstOrNull { it.first.endsWith("-debug.apk", ignoreCase = true) }
                ?: abiMatch
                ?: universal
                ?: apkAssets.firstOrNull()
        } else {
            abiMatch
                ?: universal
                ?: releaseApks.firstOrNull()
                ?: apkAssets.firstOrNull()
        }
    }
}
