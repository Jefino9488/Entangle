package dev.entangle.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dev.entangle.app.BuildConfig
import dev.entangle.app.domain.CacheBudgetOption
import dev.entangle.app.domain.CloudSettingsSummary
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal data class GoogleDriveConfig(
    val clientId: String,
    val clientSecret: String,
    val accessToken: String?,
    val refreshToken: String?,
    val expiresAtMillis: Long,
    val accountEmail: String?,
    val folderId: String?,
) {
    val isConnected: Boolean get() = !refreshToken.isNullOrBlank() || !accessToken.isNullOrBlank()
}

internal data class S3Config(
    val enabled: Boolean,
    val endpointUrl: String,
    val region: String,
    val bucket: String,
    val prefix: String,
    val accessKeyId: String,
    val secretAccessKey: String,
    val pathStyle: Boolean,
) {
    val isConfigured: Boolean
        get() = enabled && endpointUrl.isNotBlank() && bucket.isNotBlank() && accessKeyId.isNotBlank() && secretAccessKey.isNotBlank()
}

internal data class WebDavConfig(
    val enabled: Boolean,
    val baseUrl: String,
    val username: String,
    val password: String,
    val remoteFolder: String,
) {
    val isConfigured: Boolean
        get() = enabled && baseUrl.isNotBlank() && username.isNotBlank() && password.isNotBlank()
}

/** Encrypts cloud tokens, S3 secrets, WebDAV credentials, and vault passphrases in Android Keystore. */
internal class CloudPreferences(
    context: Context,
    namespace: String = "entangle_cloud",
) {
    private val prefs = context.getSharedPreferences(namespace, Context.MODE_PRIVATE)
    private val alias = "dev.entangle.$namespace.secret"

    fun summary(): CloudSettingsSummary {
        val drive = googleDriveConfig()
        val s3 = s3Config()
        val dav = webDavConfig()
        return CloudSettingsSummary(
            cacheBudget = cacheBudget(),
            autoUploadToSourceProvider = prefs.getBoolean("autoUpload", false),
            autoEvictAfterUpload = prefs.getBoolean("autoEvict", false),
            remotePdfStreamingEnabled = prefs.getBoolean("remoteStreaming", true),
            preferredSourceProvider = prefs.getString("preferredSource", "google_drive") ?: "google_drive",
            googleBuiltInClient = BuildConfig.GOOGLE_DRIVE_CLIENT_ID.isNotBlank(),
            googleClientIdConfigured = drive.clientId.isNotBlank(),
            googleAccountEmail = drive.accountEmail,
            googleDriveConnected = drive.isConnected,
            s3Enabled = s3.isConfigured,
            s3BucketSummary = if (s3.bucket.isBlank()) "" else "${s3.bucket} (${s3.region})",
            webDavEnabled = dav.isConfigured,
            webDavSummary = dav.baseUrl,
            vaultBackupTarget = prefs.getString("vaultTarget", "none") ?: "none",
            lastVaultBackupAt = prefs.getString("lastVaultBackupAt", null),
        )
    }

    fun cacheBudget(): CacheBudgetOption {
        val raw = prefs.getString("cacheBudget", CacheBudgetOption.GB_1.name)
        return CacheBudgetOption.entries.firstOrNull { it.name == raw } ?: CacheBudgetOption.GB_1
    }

    fun saveLifecycleOptions(
        cacheBudget: CacheBudgetOption,
        autoUpload: Boolean,
        autoEvict: Boolean,
        remoteStreaming: Boolean,
        preferredSource: String,
    ) {
        prefs
            .edit()
            .putString("cacheBudget", cacheBudget.name)
            .putBoolean("autoUpload", autoUpload)
            .putBoolean("autoEvict", autoEvict)
            .putBoolean("remoteStreaming", remoteStreaming)
            .putString("preferredSource", preferredSource)
            .apply()
    }

    fun googleDriveConfig(): GoogleDriveConfig =
        GoogleDriveConfig(
            clientId = decrypt("gd_clientId")?.takeIf { it.isNotBlank() } ?: BuildConfig.GOOGLE_DRIVE_CLIENT_ID,
            clientSecret = decrypt("gd_clientSecret")?.takeIf { it.isNotBlank() } ?: BuildConfig.GOOGLE_DRIVE_CLIENT_SECRET,
            accessToken = decrypt("gd_accessToken"),
            refreshToken = decrypt("gd_refreshToken"),
            expiresAtMillis = prefs.getLong("gd_expiresAt", 0L),
            accountEmail = prefs.getString("gd_email", null),
            folderId = prefs.getString("gd_folderId", null),
        )

    fun saveGoogleClientId(
        clientId: String,
        clientSecret: String = "",
    ) {
        val trimmed = clientId.trim()
        if (trimmed.isEmpty()) {
            removeSecret("gd_clientId")
        } else {
            encrypt("gd_clientId", trimmed)
        }
        val trimmedSecret = clientSecret.trim()
        if (trimmedSecret.isEmpty()) {
            removeSecret("gd_clientSecret")
        } else {
            encrypt("gd_clientSecret", trimmedSecret)
        }
    }

    fun saveGoogleTokens(
        accessToken: String,
        refreshToken: String?,
        expiresAtMillis: Long,
        accountEmail: String?,
        folderId: String? = null,
    ) {
        encrypt("gd_accessToken", accessToken)
        if (!refreshToken.isNullOrBlank()) encrypt("gd_refreshToken", refreshToken)
        prefs
            .edit()
            .putLong("gd_expiresAt", expiresAtMillis)
            .apply {
                if (accountEmail != null) putString("gd_email", accountEmail)
                if (folderId != null) putString("gd_folderId", folderId)
            }.apply()
    }

    fun saveGoogleFolderId(folderId: String) {
        prefs.edit().putString("gd_folderId", folderId).apply()
    }

    fun clearGoogleDriveSession() {
        removeSecret("gd_accessToken")
        removeSecret("gd_refreshToken")
        prefs
            .edit()
            .remove("gd_expiresAt")
            .remove("gd_email")
            .remove("gd_folderId")
            .apply()
    }

    fun s3Config(): S3Config =
        S3Config(
            enabled = prefs.getBoolean("s3_enabled", false),
            endpointUrl = prefs.getString("s3_endpoint", "") ?: "",
            region = prefs.getString("s3_region", "auto") ?: "auto",
            bucket = prefs.getString("s3_bucket", "") ?: "",
            prefix = prefs.getString("s3_prefix", "entangle/") ?: "entangle/",
            accessKeyId = decrypt("s3_keyId").orEmpty(),
            secretAccessKey = decrypt("s3_secret").orEmpty(),
            pathStyle = prefs.getBoolean("s3_pathStyle", true),
        )

    fun saveS3Config(config: S3Config) {
        prefs
            .edit()
            .putBoolean("s3_enabled", config.enabled)
            .putString("s3_endpoint", config.endpointUrl.trim().trimEnd('/'))
            .putString("s3_region", config.region.trim().ifBlank { "auto" })
            .putString("s3_bucket", config.bucket.trim())
            .putString("s3_prefix", config.prefix.trim().trimStart('/'))
            .putBoolean("s3_pathStyle", config.pathStyle)
            .apply()
        if (config.accessKeyId.isNotBlank()) encrypt("s3_keyId", config.accessKeyId.trim()) else removeSecret("s3_keyId")
        if (config.secretAccessKey.isNotBlank()) {
            encrypt("s3_secret", config.secretAccessKey.trim())
        } else {
            removeSecret("s3_secret")
        }
    }

    fun webDavConfig(): WebDavConfig =
        WebDavConfig(
            enabled = prefs.getBoolean("dav_enabled", false),
            baseUrl = prefs.getString("dav_url", "") ?: "",
            username = prefs.getString("dav_user", "") ?: "",
            password = decrypt("dav_pass").orEmpty(),
            remoteFolder = prefs.getString("dav_folder", "Entangle") ?: "Entangle",
        )

    fun saveWebDavConfig(config: WebDavConfig) {
        prefs
            .edit()
            .putBoolean("dav_enabled", config.enabled)
            .putString("dav_url", config.baseUrl.trim().trimEnd('/'))
            .putString("dav_user", config.username.trim())
            .putString("dav_folder", config.remoteFolder.trim().trim('/'))
            .apply()
        if (config.password.isNotBlank()) encrypt("dav_pass", config.password) else removeSecret("dav_pass")
    }

    fun vaultBackupTarget(): String = prefs.getString("vaultTarget", "none") ?: "none"

    fun saveVaultOptions(
        target: String,
        passphrase: String?,
    ) {
        prefs.edit().putString("vaultTarget", target).apply()
        if (!passphrase.isNullOrBlank()) {
            encrypt("vault_passphrase", passphrase)
        }
    }

    fun vaultPassphrase(): String? = decrypt("vault_passphrase")

    fun markVaultBackedUp(timestamp: String) {
        prefs.edit().putString("lastVaultBackupAt", timestamp).apply()
    }

    private fun encrypt(
        key: String,
        plaintext: String,
    ) {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey())
        val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        prefs
            .edit()
            .putString("enc_$key", Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString("iv_$key", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .apply()
    }

    private fun decrypt(key: String): String? {
        val encrypted = prefs.getString("enc_$key", null) ?: return null
        val iv = prefs.getString("iv_$key", null) ?: return null
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                encryptionKey(),
                GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)),
            )
            String(cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP)), Charsets.UTF_8)
        }.getOrNull()
    }

    private fun removeSecret(key: String) {
        prefs
            .edit()
            .remove("enc_$key")
            .remove("iv_$key")
            .apply()
    }

    private fun encryptionKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator
            .getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
            .apply {
                init(
                    KeyGenParameterSpec
                        .Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .build(),
                )
            }.generateKey()
    }
}
