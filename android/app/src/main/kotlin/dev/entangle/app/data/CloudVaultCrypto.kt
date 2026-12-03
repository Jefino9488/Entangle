package dev.entangle.app.data

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.security.SecureRandom
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Portable client-side encryption for User Knowledge Vaults and extraction artifacts.
 * Format: "ETGV1" (5B) | salt (16B) | iv (12B) | AES-256-GCM(gzip(utf8Json))
 */
internal object CloudVaultCrypto {
    private val MAGIC = "ETGV1".toByteArray(Charsets.US_ASCII)
    private const val SALT_BYTES = 16
    private const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val PBKDF2_ITERATIONS = 120_000
    private const val KEY_BITS = 256

    fun encryptJson(
        json: String,
        passphrase: String,
    ): ByteArray {
        require(passphrase.length >= 6) { "Enter a vault passphrase of at least 6 characters." }
        val compressed = gzip(json.toByteArray(Charsets.UTF_8))
        val random = SecureRandom()
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val iv = ByteArray(IV_BYTES).also(random::nextBytes)
        val key = deriveKey(passphrase, salt)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(MAGIC)
        val ciphertext = cipher.doFinal(compressed)

        return ByteBuffer
            .allocate(MAGIC.size + SALT_BYTES + IV_BYTES + ciphertext.size)
            .put(MAGIC)
            .put(salt)
            .put(iv)
            .put(ciphertext)
            .array()
    }

    fun decryptJson(
        payload: ByteArray,
        passphrase: String,
    ): String {
        require(passphrase.isNotEmpty()) { "Enter your vault recovery passphrase." }
        val headerSize = MAGIC.size + SALT_BYTES + IV_BYTES
        require(payload.size > headerSize) { "Encrypted vault payload is invalid or truncated." }
        for (i in MAGIC.indices) {
            require(payload[i] == MAGIC[i]) { "Unrecognized vault file format." }
        }
        val salt = payload.copyOfRange(MAGIC.size, MAGIC.size + SALT_BYTES)
        val iv = payload.copyOfRange(MAGIC.size + SALT_BYTES, headerSize)
        val ciphertext = payload.copyOfRange(headerSize, payload.size)

        val key = deriveKey(passphrase, salt)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(MAGIC)
        val plainGzip =
            try {
                cipher.doFinal(ciphertext)
            } catch (e: Exception) {
                throw IllegalArgumentException("Could not decrypt vault: check your recovery passphrase.", e)
            }
        return String(gunzip(plainGzip), Charsets.UTF_8)
    }

    private fun deriveKey(
        passphrase: String,
        salt: ByteArray,
    ): SecretKeySpec {
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(passphrase.toCharArray(), salt, PBKDF2_ITERATIONS, KEY_BITS)
        val bytes = factory.generateSecret(spec).encoded
        return SecretKeySpec(bytes, "AES")
    }

    private fun gzip(input: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(input) }
        return out.toByteArray()
    }

    private fun gunzip(input: ByteArray): ByteArray = GZIPInputStream(ByteArrayInputStream(input)).use { it.readBytes() }
}
