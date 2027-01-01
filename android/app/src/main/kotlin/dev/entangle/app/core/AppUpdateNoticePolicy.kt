package dev.entangle.app.core

import dev.entangle.app.R
import dev.entangle.app.domain.AppUpdateRelease
import dev.entangle.app.domain.NoticeText

/**
 * Maps app-update outcomes to user notices.
 *
 * Kept out of the ViewModel so each branch has a direct unit test and the coordinator only deals
 * with I/O and state transitions.
 */
internal object AppUpdateNoticePolicy {
    fun checking(
        manual: Boolean,
        previous: NoticeText?,
    ): NoticeText? = if (manual) NoticeText(R.string.update_checking) else previous

    fun afterCheck(
        release: AppUpdateRelease?,
        readyExisting: Boolean,
        manual: Boolean,
        currentVersionName: String,
    ): NoticeText? =
        when {
            readyExisting ->
                NoticeText(R.string.update_verified_ready, listOf(release?.versionName.orEmpty()))
            release != null -> NoticeText(R.string.update_available, listOf(release.versionName))
            manual -> NoticeText(R.string.update_latest, listOf(currentVersionName))
            else -> null
        }

    fun afterDownload(installPermitted: Boolean): NoticeText =
        if (installPermitted) {
            NoticeText(R.string.update_verified_opening)
        } else {
            NoticeText(R.string.update_verified_allow_installs)
        }
}
