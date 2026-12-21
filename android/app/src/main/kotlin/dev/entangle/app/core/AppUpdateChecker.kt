package dev.entangle.app.core

import dev.entangle.app.data.VerifiedUpdateApk
import dev.entangle.app.domain.AppUpdateRelease
import dev.entangle.app.domain.AppUpdateState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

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
                            error = if (manual) error.message ?: "Could not check for updates." else it.error,
                        )
                    }
                }
            }
    }

    fun cancel() {
        job?.cancel()
        job = null
    }
}
