package dev.entangle.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import dev.entangle.app.domain.OpenRouterModel
import dev.entangle.app.domain.OpenRouterSettings
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** The API key stays out of Compose saved state, AppState, source files and logs. */
class OpenRouterPreferences(
    context: Context,
    private val namespace: String = "openrouter",
) {
    private val preferences = context.getSharedPreferences(namespace, Context.MODE_PRIVATE)
    private val alias = "dev.entangle.$namespace.secret"

    fun settings() =
        OpenRouterSettings(
            enabled = preferences.getBoolean("enabled", false),
            freeOnly = preferences.getBoolean("freeOnly", true),
            modelId = preferences.getString("modelId", "") ?: "",
            hasKey = preferences.contains("encryptedKey"),
        )

    fun save(settings: OpenRouterSettings) {
        preferences
            .edit()
            .putBoolean("enabled", settings.enabled)
            .putBoolean("freeOnly", settings.freeOnly)
            .putString("modelId", settings.modelId)
            .apply()
    }

    fun saveKey(key: String) {
        val value = key.trim()
        require(value.isNotEmpty() && value.length <= 512 && value.none(Char::isWhitespace)) { "Enter an API key without spaces." }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, encryptionKey())
        val encrypted = cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        preferences
            .edit()
            .putString("encryptedKey", Base64.encodeToString(encrypted, Base64.NO_WRAP))
            .putString("keyIv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .apply()
    }

    fun key(): String? {
        val encrypted = preferences.getString("encryptedKey", null) ?: return null
        val iv = preferences.getString("keyIv", null) ?: return null
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, encryptionKey(), GCMParameterSpec(128, Base64.decode(iv, Base64.NO_WRAP)))
        return String(cipher.doFinal(Base64.decode(encrypted, Base64.NO_WRAP)), Charsets.UTF_8)
    }

    fun removeKey() {
        preferences
            .edit()
            .remove("encryptedKey")
            .remove("keyIv")
            .putBoolean("enabled", false)
            .apply()
    }

    fun models(): List<OpenRouterModel> =
        runCatching {
            OpenRouterProtocol.parseModels(preferences.getString("models", "{\"data\":[]}")!!)
        }.getOrDefault(emptyList())

    fun modelsEtag(): String? = preferences.getString("modelsEtag", null)

    fun saveModels(
        json: String,
        etag: String? = null,
    ) {
        val editor = preferences.edit().putString("models", json)
        if (etag != null) editor.putString("modelsEtag", etag) else editor.remove("modelsEtag")
        editor.apply()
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
