package dev.entangle.app.core

import dev.entangle.app.R
import dev.entangle.app.data.VerifiedUpdateApk
import dev.entangle.app.domain.AppUpdateRelease
import dev.entangle.app.domain.AppUpdateState
import dev.entangle.app.domain.NoticeText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class AppUpdateCheckerTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val gateway = FakeGateway()
    private var state = AppUpdateState()
    private lateinit var checker: AppUpdateChecker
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

    @Before
    fun setUp() {
        checker =
            AppUpdateChecker(
                scope = scope,
                gateway = gateway,
                currentVersionName = "1.0.0",
                currentIsDebug = false,
                state = { state },
                update = { transform -> state = transform(state) },
            )
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun successfulCheckPublishesTheRelease() {
        gateway.release = release

        checker.check(manual = true)

        assertEquals(release, state.availableRelease)
        assertFalse(state.checking)
        assertNull(state.readyApkPath)
        assertFalse(state.needsInstallPermission)
        assertEquals(123L, state.lastCheckedAtMs)
        assertEquals(NoticeText(R.string.update_available, listOf("1.2.3")), state.statusNotice)
    }

    @Test
    fun verifiedExistingApkNeedsInstallPermission() {
        gateway.release = release
        gateway.ready = VerifiedUpdateApk(File("/tmp/app.apk"), "sha-1")
        gateway.canInstall = false

        checker.check(manual = true)

        assertEquals("/tmp/app.apk", state.readyApkPath)
        assertEquals("1.2.3", state.readyApkVersion)
        assertEquals("sha-1", state.verifiedSha256)
        assertTrue(state.needsInstallPermission)
        assertEquals(NoticeText(R.string.update_verified_ready, listOf("1.2.3")), state.statusNotice)
    }

    @Test
    fun manualFailureShowsTheError() {
        gateway.failure = IllegalStateException("network down")

        checker.check(manual = true)

        assertEquals("network down", state.error)
        assertNull(state.statusNotice)
        assertFalse(state.checking)
    }

    @Test
    fun backgroundFailureKeepsPreviousErrorAndNotice() {
        state = AppUpdateState(error = "old", statusNotice = NoticeText(R.string.update_checking))
        gateway.failure = IllegalStateException("network down")

        checker.check(manual = false)

        assertEquals("old", state.error)
        assertEquals(NoticeText(R.string.update_checking), state.statusNotice)
    }

    private class FakeGateway : AppUpdateCheckGateway {
        var includePre = false
        var canInstall = true
        var release: AppUpdateRelease? = null
        var ready: VerifiedUpdateApk? = null
        var failure: Exception? = null

        override fun includePreReleases(): Boolean = includePre

        override fun lastCheckedAtMs(): Long? = 123L

        override fun canInstallPackages(): Boolean = canInstall

        override suspend fun checkForUpdates(
            includePreReleases: Boolean,
            currentVersionName: String,
            currentIsDebug: Boolean,
        ): AppUpdateRelease? {
            failure?.let { throw it }
            return release
        }

        override fun existingVerifiedApk(release: AppUpdateRelease): VerifiedUpdateApk? = ready
    }
}
