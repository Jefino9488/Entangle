package dev.entangle.app.data

import android.content.Context
import dev.entangle.app.BuildConfig
import dev.entangle.app.domain.CacheBudgetOption
import dev.entangle.app.domain.CloudSettingsSummary

internal class CloudPreferences(
    context: Context,
    namespace: String = "entangle_cloud",
) {
    private val prefs = context.getSharedPreferences(namespace, Context.MODE_PRIVATE)

    val accountEmail: String? get() = prefs.getString("gis_email", null)

    val needsAuthorization: Boolean get() = prefs.getBoolean("gis_reconnect", false)
    val remoteStreamingEnabled: Boolean get() = prefs.getBoolean("remoteStreaming", true)

    fun summary() =
        CloudSettingsSummary(
            cacheBudget = cacheBudget(),
            autoEvictAfterUpload = prefs.getBoolean("autoEvict", false),
            remotePdfStreamingEnabled = remoteStreamingEnabled,
            googleDriveConfigured = BuildConfig.GOOGLE_DRIVE_ENABLED,
            googleAccountEmail = accountEmail,
            googleDriveConnected = BuildConfig.GOOGLE_DRIVE_ENABLED && accountEmail != null && !needsAuthorization,
            googleDriveNeedsAuthorization = needsAuthorization,
        )

    fun cacheBudget(): CacheBudgetOption {
        val raw = prefs.getString("cacheBudget", CacheBudgetOption.GB_1.name)
        return CacheBudgetOption.entries.firstOrNull { it.name == raw } ?: CacheBudgetOption.GB_1
    }

    fun saveLifecycleOptions(
        cacheBudget: CacheBudgetOption,
        autoEvict: Boolean,
        remoteStreaming: Boolean,
    ) {
        prefs
            .edit()
            .putString("cacheBudget", cacheBudget.name)
            .putBoolean("autoEvict", autoEvict)
            .putBoolean("remoteStreaming", remoteStreaming)
            .apply()
    }

    fun saveDriveAccount(email: String) {
        val editor = prefs.edit().putString("gis_email", email).remove("gis_reconnect")
        if (!email.equals(accountEmail, ignoreCase = true)) editor.remove("gis_folderId").remove("gis_changes")
        editor.apply()
    }

    fun requireAuthorization(email: String) {
        if (email == accountEmail) prefs.edit().putBoolean("gis_reconnect", true).apply()
    }

    fun clearDriveAccount() {
        prefs
            .edit()
            .remove("gis_email")
            .remove("gis_folderId")
            .remove("gis_changes")
            .remove("gis_reconnect")
            .apply()
    }

    fun removeObsoleteDriveCredentials() {
        val editor = prefs.edit()
        for (key in listOf("gd_clientId", "gd_clientSecret", "gd_accessToken", "gd_refreshToken")) {
            editor.remove("enc_$key").remove("iv_$key")
        }
        editor.remove("gd_expiresAt").remove("automaticDriveBackup").apply()
    }

    fun driveFolderId(): String? = prefs.getString("gis_folderId", null)

    fun saveDriveFolderId(
        email: String,
        folderId: String,
    ) {
        if (email == accountEmail) prefs.edit().putString("gis_folderId", folderId).apply()
    }

    fun driveChangeToken(): String? = prefs.getString("gis_changes", null)

    fun saveDriveChangeToken(
        email: String,
        token: String,
    ) {
        if (email == accountEmail) prefs.edit().putString("gis_changes", token).apply()
    }

    fun pinnedDocuments(): Set<String> = prefs.getStringSet("offlinePins", emptySet()).orEmpty().toSet()

    @Synchronized
    fun setPinned(
        documentId: String,
        pinned: Boolean,
    ) {
        val previous = pinnedDocuments()
        prefs.edit().putStringSet("offlinePins", if (pinned) previous + documentId else previous - documentId).apply()
    }
}
