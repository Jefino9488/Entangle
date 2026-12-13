package dev.entangle.app.data

import dev.entangle.app.domain.AppUpdateRelease
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdateProtocolTest {
    @Test
    fun semVerOrdersPreReleasesAndStripsDebugSuffixCleanly() {
        assertTrue(AppUpdateProtocol.isRemoteNewer("0.1.0-debug", "v0.2.0"))
        assertTrue(AppUpdateProtocol.isRemoteNewer("0.2.0-test.1-debug", "v0.2.0"))
        assertTrue(AppUpdateProtocol.isRemoteNewer("0.2.0-test.1", "v0.2.0-rc.1"))
        assertTrue(AppUpdateProtocol.isRemoteNewer("0.2.0-rc.1", "v0.2.0"))
        assertFalse(AppUpdateProtocol.isRemoteNewer("0.2.0", "v0.2.0"))
        assertFalse(AppUpdateProtocol.isRemoteNewer("0.2.0-debug", "v0.2.0"))
        assertFalse(AppUpdateProtocol.isRemoteNewer("0.2.1", "v0.2.0"))
    }

    @Test
    fun selectLatestUpdateHonorsChannelPreferenceAndOrdering() {
        val candidates =
            listOf(
                AppUpdateRelease(
                    tagName = "v0.2.1",
                    versionName = "0.2.1",
                    title = "Entangle v0.2.1",
                    notes = "Preview",
                    publishedAtIso = "",
                    prerelease = true,
                    apkName = "entangle-0.2.1.apk",
                    apkUrl = "https://github.com/Jefino9488/Entangle/releases/download/v0.2.1/entangle-0.2.1.apk",
                    apkSizeBytes = 54_000_000L,
                ),
                AppUpdateRelease(
                    tagName = "v0.2.0",
                    versionName = "0.2.0",
                    title = "Entangle v0.2.0",
                    notes = "Stable",
                    publishedAtIso = "",
                    prerelease = false,
                    apkName = "entangle-0.2.0.apk",
                    apkUrl = "https://github.com/Jefino9488/Entangle/releases/download/v0.2.0/entangle-0.2.0.apk",
                    apkSizeBytes = 53_000_000L,
                ),
            )

        val preReleaseChoice = AppUpdateProtocol.selectLatestUpdate(candidates, "0.1.0", includePreReleases = true)
        assertNotNull(preReleaseChoice)
        assertEquals("v0.2.1", preReleaseChoice!!.tagName)

        val stableOnly = AppUpdateProtocol.selectLatestUpdate(candidates, "0.1.0", includePreReleases = false)
        assertNotNull(stableOnly)
        assertEquals("v0.2.0", stableOnly!!.tagName)

        val upToDate = AppUpdateProtocol.selectLatestUpdate(candidates, "0.2.1", includePreReleases = true)
        assertNull(upToDate)
    }

    @Test
    fun parsesSha256ChecksumsAndValidatesTrustedGitHubUrls() {
        val sums =
            """
            abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789  ./entangle-0.2.0.apk
            0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef *entangle-0.2.0-debug.apk
            """.trimIndent()
        assertEquals(
            "abcdef0123456789abcdef0123456789abcdef0123456789abcdef0123456789",
            AppUpdateProtocol.parseExpectedSha256(sums, "entangle-0.2.0.apk"),
        )
        assertEquals(
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef",
            AppUpdateProtocol.parseExpectedSha256(sums, "entangle-0.2.0-debug.apk"),
        )
        assertNull(AppUpdateProtocol.parseExpectedSha256(sums, "missing.apk"))

        assertTrue(AppUpdateProtocol.isSafeHttpsUrl("https://api.github.com/repos/Jefino9488/Entangle/releases"))
        assertTrue(AppUpdateProtocol.isSafeHttpsUrl("https://objects.githubusercontent.com/github-production-release-asset/foo.apk"))
        assertFalse(AppUpdateProtocol.isSafeHttpsUrl("http://github.com/Jefino9488/Entangle"))
        assertFalse(AppUpdateProtocol.isSafeHttpsUrl("https://example.com/entangle.apk"))
    }
}
