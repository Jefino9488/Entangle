package dev.entangle.app.core

import dev.entangle.app.R
import dev.entangle.app.domain.AppUpdateRelease
import dev.entangle.app.domain.NoticeText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AppUpdateNoticePolicyTest {
    private val release =
        AppUpdateRelease(
            tagName = "v1.2.3",
            versionName = "1.2.3",
            title = "1.2.3",
            notes = "",
            publishedAtIso = "2026-12-21T00:00:00Z",
            prerelease = false,
            apkName = "app.apk",
            apkUrl = "https://example.test/app.apk",
            apkSizeBytes = 1,
        )

    @Test
    fun checkingOnlyReplacesTheNoticeForManualChecks() {
        val previous = NoticeText(R.string.update_available, listOf("1.0.0"))

        assertEquals(NoticeText(R.string.update_checking), AppUpdateNoticePolicy.checking(true, previous))
        assertEquals(previous, AppUpdateNoticePolicy.checking(false, previous))
    }

    @Test
    fun verifiedExistingPackageWins() {
        assertEquals(
            NoticeText(R.string.update_verified_ready, listOf("1.2.3")),
            AppUpdateNoticePolicy.afterCheck(release, readyExisting = true, manual = false, currentVersionName = "1.0.0"),
        )
    }

    @Test
    fun newReleaseIsAnnounced() {
        assertEquals(
            NoticeText(R.string.update_available, listOf("1.2.3")),
            AppUpdateNoticePolicy.afterCheck(release, readyExisting = false, manual = true, currentVersionName = "1.0.0"),
        )
    }

    @Test
    fun manualCheckWithNoReleaseReportsLatest() {
        assertEquals(
            NoticeText(R.string.update_latest, listOf("1.0.0")),
            AppUpdateNoticePolicy.afterCheck(null, readyExisting = false, manual = true, currentVersionName = "1.0.0"),
        )
        assertNull(AppUpdateNoticePolicy.afterCheck(null, readyExisting = false, manual = false, currentVersionName = "1.0.0"))
    }

    @Test
    fun downloadNoticeDependsOnInstallPermission() {
        assertEquals(
            NoticeText(R.string.update_verified_opening),
            AppUpdateNoticePolicy.afterDownload(installPermitted = true),
        )
        assertEquals(
            NoticeText(R.string.update_verified_allow_installs),
            AppUpdateNoticePolicy.afterDownload(installPermitted = false),
        )
    }
}
