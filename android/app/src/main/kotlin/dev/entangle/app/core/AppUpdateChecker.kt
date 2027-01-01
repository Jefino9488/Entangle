package dev.entangle.app.core

import dev.entangle.app.R
import dev.entangle.app.data.VerifiedUpdateApk
import dev.entangle.app.domain.AppUpdateRelease
import dev.entangle.app.domain.AppUpdateState
import dev.entangle.app.domain.NoticeText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File

/** Update operations needed by [AppUpdateChecker]. */
internal interface AppUpdateCheckGateway {
    fun includePreReleases(): Boolean

    fun lastCheckedAtMs(): Long?

    fun canInstallPackages(): Boolean

    suspend fun checkForUpdates(
        includePreReleases: Boolean,
        currentVersionName: String,
        currentIsDebug: Boolean,
    ): AppUpdateRelease?

    fun existingVerifiedApk(release: AppUpdateRelease): VerifiedUpdateApk?

    suspend fun downloadAndVerify(
        release: AppUpdateRelease,
        onProgress: (downloaded: Long, total: Long) -> Unit,
    ): VerifiedUpdateApk

    fun launchInstaller(apkFile: File): Result<Unit>

    fun openInstallSettings(): Result<Unit>
}

/**
 * Runs the update check and maps the result into [AppUpdateState].
 *
 * Owns its job so a newer check cancels the previous one, and keeps the notice mapping in
 * [AppUpdateNoticePolicy] so each branch is unit tested.
 */
internal class AppUpdateChecker(
    private val scope: CoroutineScope,
    private val gateway: AppUpdateCheckGateway,
    private val currentVersionName: String,
    private val currentIsDebug: Boolean,
    private val state: () -> AppUpdateState,
    private val update: ((AppUpdateState) -> AppUpdateState) -> Unit,
) {
    private var job: Job? = null
    private var downloadJob: Job? = null

    fun check(manual: Boolean) {
        val current = state()
        if (current.checking || current.downloading) return
        job?.cancel()
        job =
            scope.launch {
                update {
                    it.copy(
                        checking = true,
                        error = if (manual) null else it.error,
                        statusNotice = AppUpdateNoticePolicy.checking(manual, it.statusNotice),
                    )
                }
                try {
                    val includePre = gateway.includePreReleases()
                    val release =
                        gateway.checkForUpdates(
                            includePreReleases = includePre,
                            currentVersionName = currentVersionName,
                            currentIsDebug = currentIsDebug,
                        )
                    val readyExisting = release?.let(gateway::existingVerifiedApk)
                    update {
                        it.copy(
                            checking = false,
                            includePreReleases = includePre,
                            availableRelease = release,
                            readyApkPath = readyExisting?.file?.absolutePath,
                            readyApkVersion = if (readyExisting != null) release?.versionName else null,
                            verifiedSha256 = readyExisting?.sha256Hex,
                            needsInstallPermission = readyExisting != null && !gateway.canInstallPackages(),
                            lastCheckedAtMs = gateway.lastCheckedAtMs(),
                            error = null,
                            statusNotice =
                                AppUpdateNoticePolicy.afterCheck(
                                    release = release,
                                    readyExisting = readyExisting != null,
                                    manual = manual,
                                    currentVersionName = currentVersionName,
                                ),
                        )
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    update {
                        it.copy(
                            checking = false,
                            statusNotice = if (manual) null else it.statusNotice,
                            error =
                                if (manual) {
                                    error.message?.let(
                                        NoticeText::of,
                                    ) ?: NoticeText(R.string.update_check_failed)
                                } else {
                                    it.error
                                },
                        )
                    }
                }
            }
    }

    fun download() {
        val current = state()
        val release = current.availableRelease ?: return
        if (current.downloading) return
        downloadJob?.cancel()
        downloadJob =
            scope.launch {
                update {
                    it.copy(
                        downloading = true,
                        downloadProgress = 0f,
                        downloadedBytes = 0L,
                        totalBytes = release.apkSizeBytes,
                        error = null,
                        statusNotice = NoticeText(R.string.update_downloading, listOf(release.versionName)),
                    )
                }
                try {
                    val verified =
                        gateway.downloadAndVerify(release) { downloaded, total ->
                            val fraction =
                                if (total > 0L) {
                                    (downloaded.toFloat() / total.toFloat()).coerceIn(0f, 1f)
                                } else {
                                    null
                                }
                            update {
                                it.copy(
                                    downloadProgress = fraction,
                                    downloadedBytes = downloaded,
                                    totalBytes = total,
                                )
                            }
                        }
                    val permitted = gateway.canInstallPackages()
                    update {
                        it.copy(
                            downloading = false,
                            downloadProgress = 1f,
                            readyApkPath = verified.file.absolutePath,
                            readyApkVersion = release.versionName,
                            verifiedSha256 = verified.sha256Hex,
                            needsInstallPermission = !permitted,
                            error = null,
                            statusNotice = AppUpdateNoticePolicy.afterDownload(permitted),
                        )
                    }
                    launchInstall(verified.file)
                } catch (cancelled: CancellationException) {
                    update {
                        it.copy(
                            downloading = false,
                            downloadProgress = null,
                            statusNotice = NoticeText(R.string.update_download_cancelled),
                        )
                    }
                    throw cancelled
                } catch (error: Exception) {
                    update {
                        it.copy(
                            downloading = false,
                            downloadProgress = null,
                            statusNotice = null,
                            error = error.message?.let(NoticeText::of) ?: NoticeText(R.string.update_download_failed),
                        )
                    }
                }
            }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
        update {
            it.copy(
                downloading = false,
                downloadProgress = null,
                statusNotice = NoticeText(R.string.update_download_cancelled),
            )
        }
    }

    fun requestInstallReadyUpdate() {
        val path = state().readyApkPath ?: return
        val file = File(path)
        if (!file.isFile) {
            update {
                it.copy(
                    readyApkPath = null,
                    readyApkVersion = null,
                    verifiedSha256 = null,
                    needsInstallPermission = false,
                    error = NoticeText(R.string.update_apk_removed),
                )
            }
            return
        }
        launchInstall(file)
    }

    /** Returns true when an installer was launched after the permission was granted. */
    fun resumeInstallPermission(): Boolean {
        val current = state()
        if (!current.needsInstallPermission || current.readyApkPath == null || !gateway.canInstallPackages()) return false
        val file = File(current.readyApkPath)
        if (!file.isFile) return false
        update {
            it.copy(
                needsInstallPermission = false,
                statusNotice = NoticeText(R.string.update_permission_granted),
            )
        }
        launchInstall(file)
        return true
    }

    private fun launchInstall(apkFile: File) {
        if (!gateway.canInstallPackages()) {
            update {
                it.copy(
                    needsInstallPermission = true,
                    statusNotice = NoticeText(R.string.update_enable_install_source),
                )
            }
            gateway.openInstallSettings().onFailure { error ->
                update {
                    it.copy(
                        error =
                            error.message?.let(NoticeText::of)
                                ?: NoticeText(R.string.update_open_settings_failed),
                    )
                }
            }
            return
        }
        update { it.copy(needsInstallPermission = false, error = null) }
        gateway.launchInstaller(apkFile).onFailure { error ->
            update {
                it.copy(
                    error =
                        error.message?.let(NoticeText::of)
                            ?: NoticeText(R.string.update_launch_installer_failed),
                )
            }
        }
    }

    fun cancel() {
        job?.cancel()
        job = null
    }
}
