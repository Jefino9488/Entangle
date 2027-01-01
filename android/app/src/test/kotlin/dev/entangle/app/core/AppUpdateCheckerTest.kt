package dev.entangle.app.core

import dev.entangle.app.R
import dev.entangle.app.data.VerifiedUpdateApk
import dev.entangle.app.domain.AppUpdateRelease
import dev.entangle.app.domain.AppUpdateState
import dev.entangle.app.domain.NoticeText
import kotlinx.coroutines.CompletableDeferred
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
    private val history = mutableListOf<AppUpdateState>()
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
                update = { transform ->
                    state = transform(state)
                    history += state
                },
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

        assertEquals(NoticeText.of("network down"), state.error)
        assertNull(state.statusNotice)
        assertFalse(state.checking)
    }

    @Test
    fun backgroundFailureKeepsPreviousErrorAndNotice() {
        state = AppUpdateState(error = NoticeText.of("old"), statusNotice = NoticeText(R.string.update_checking))
        gateway.failure = IllegalStateException("network down")

        checker.check(manual = false)

        assertEquals(NoticeText.of("old"), state.error)
        assertEquals(NoticeText(R.string.update_checking), state.statusNotice)
    }

    @Test
    fun downloadPublishesProgressAndTheVerifiedPackage() {
        gateway.release = release
        checker.check(manual = true)
        history.clear()

        checker.download()

        assertTrue(history.any { it.downloadProgress == 0.5f && it.downloadedBytes == 50L })
        assertFalse(state.downloading)
        assertEquals(1f, state.downloadProgress)
        assertEquals("/tmp/app.apk", state.readyApkPath)
        assertEquals("1.2.3", state.readyApkVersion)
        assertEquals("sha-d", state.verifiedSha256)
        assertFalse(state.needsInstallPermission)
        assertEquals(NoticeText(R.string.update_verified_opening), state.statusNotice)
        assertEquals(listOf(gateway.downloadResult.file), gateway.installedFiles)
    }

    @Test
    fun downloadWithoutInstallPermissionFlagsIt() {
        gateway.release = release
        gateway.canInstall = false
        checker.check(manual = true)

        checker.download()

        assertTrue(state.needsInstallPermission)
        assertEquals(NoticeText(R.string.update_enable_install_source), state.statusNotice)
        assertEquals(1, gateway.settingsOpened)
        assertTrue(gateway.installedFiles.isEmpty())
    }

    @Test
    fun downloadFailureIsReported() {
        gateway.release = release
        checker.check(manual = true)
        gateway.downloadFailure = IllegalStateException("disk full")

        checker.download()

        assertEquals(NoticeText.of("disk full"), state.error)
        assertFalse(state.downloading)
        assertNull(state.downloadProgress)
        assertTrue(gateway.installedFiles.isEmpty())
    }

    @Test
    fun cancellingADownloadKeepsTheCancelledNotice() {
        gateway.release = release
        checker.check(manual = true)
        gateway.downloadGate = CompletableDeferred()

        checker.download()
        checker.cancelDownload()
        gateway.downloadGate?.complete(Unit)

        assertEquals(NoticeText(R.string.update_download_cancelled), state.statusNotice)
        assertFalse(state.downloading)
        assertTrue(gateway.installedFiles.isEmpty())
    }

    @Test
    fun requestInstallWithAMissingFileClearsIt() {
        state =
            AppUpdateState(
                readyApkPath = "/does/not/exist.apk",
                readyApkVersion = "1",
                verifiedSha256 = "s",
                needsInstallPermission = true,
            )

        checker.requestInstallReadyUpdate()

        assertNull(state.readyApkPath)
        assertNull(state.readyApkVersion)
        assertNull(state.verifiedSha256)
        assertFalse(state.needsInstallPermission)
        assertEquals(NoticeText(R.string.update_apk_removed), state.error)
    }

    @Test
    fun requestInstallOpensSettingsWithoutPermission() {
        val apk = tempApk()
        state = AppUpdateState(readyApkPath = apk.absolutePath)
        gateway.canInstall = false

        checker.requestInstallReadyUpdate()

        assertTrue(state.needsInstallPermission)
        assertEquals(NoticeText(R.string.update_enable_install_source), state.statusNotice)
        assertEquals(1, gateway.settingsOpened)
        assertTrue(gateway.installedFiles.isEmpty())
    }

    @Test
    fun requestInstallLaunchesTheInstallerWhenPermitted() {
        val apk = tempApk()
        state = AppUpdateState(readyApkPath = apk.absolutePath, needsInstallPermission = true)

        checker.requestInstallReadyUpdate()

        assertFalse(state.needsInstallPermission)
        assertNull(state.error)
        assertEquals(listOf(apk), gateway.installedFiles)
    }

    @Test
    fun resumeInstallsOnlyAfterThePermissionIsGranted() {
        val apk = tempApk()
        state = AppUpdateState(readyApkPath = apk.absolutePath, needsInstallPermission = true)
        gateway.canInstall = false
        assertFalse(checker.resumeInstallPermission())

        gateway.canInstall = true
        assertTrue(checker.resumeInstallPermission())

        assertEquals(NoticeText(R.string.update_permission_granted), state.statusNotice)
        assertEquals(listOf(apk), gateway.installedFiles)
    }

    @Test
    fun installerFailureIsReported() {
        val apk = tempApk()
        state = AppUpdateState(readyApkPath = apk.absolutePath)
        gateway.installFailure = IllegalStateException("no installer")

        checker.requestInstallReadyUpdate()

        assertEquals(NoticeText.of("no installer"), state.error)
    }

    private fun tempApk(): File = File.createTempFile("update", ".apk").also { it.deleteOnExit() }

    private class FakeGateway : AppUpdateCheckGateway {
        var includePre = false
        var canInstall = true
        var release: AppUpdateRelease? = null
        var ready: VerifiedUpdateApk? = null
        var failure: Exception? = null
        var downloadResult = VerifiedUpdateApk(File("/tmp/app.apk"), "sha-d")
        var downloadFailure: Exception? = null
        var downloadGate: CompletableDeferred<Unit>? = null
        val installedFiles = mutableListOf<File>()
        var installFailure: Exception? = null
        var settingsOpened = 0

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

        override suspend fun downloadAndVerify(
            release: AppUpdateRelease,
            onProgress: (downloaded: Long, total: Long) -> Unit,
        ): VerifiedUpdateApk {
            onProgress(50L, 100L)
            downloadGate?.await()
            downloadFailure?.let { throw it }
            return downloadResult
        }

        override fun launchInstaller(apkFile: File): Result<Unit> {
            installFailure?.let { return Result.failure(it) }
            installedFiles += apkFile
            return Result.success(Unit)
        }

        override fun openInstallSettings(): Result<Unit> {
            settingsOpened++
            return Result.success(Unit)
        }
    }
}
