package dev.entangle.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import uniffi.entangle_android.Engine
import uniffi.entangle_android.VaultRestoreReportRecord
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.time.Instant
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Reads and writes authenticated chunks of a portable SQLite snapshot. */
internal class LibraryRecoveryFile(
    private val engine: Engine,
    private val cacheDir: File,
) {
    suspend fun export(
        destination: OutputStream,
        code: String,
    ) = withContext(Dispatchers.IO) {
        transferLock.withLock {
            val crypto = RecoveryKey(code)
            withSnapshot { snapshot ->
                val out = DataOutputStream(destination)
                out.writeInt(FILE_MAGIC)
                snapshot.inputStream().use { source ->
                    val names =
                        buildList {
                            while (true) {
                                ensureActive()
                                val plain = source.readChunk()
                                if (plain.isEmpty()) break
                                val name = crypto.chunkName(plain)
                                out.writeUTF(name)
                                out.writeFrame(crypto.seal(name, compress(plain)))
                                add(name)
                            }
                        }
                    out.writeUTF("")
                    out.writeFrame(crypto.seal(LOCAL_MANIFEST, encodeManifest(snapshot.length(), names)))
                }
                out.flush()
            }
        }
    }

    suspend fun import(
        source: InputStream,
        code: String,
    ): VaultRestoreReportRecord =
        withContext(Dispatchers.IO) {
            transferLock.withLock {
                val crypto = RecoveryKey(code)
                val input = DataInputStream(source)
                if (input.readInt() != FILE_MAGIC) throw IOException("Unrecognized Entangle backup.")
                withTempSnapshot { snapshot ->
                    val observed = mutableListOf<String>()
                    snapshot.outputStream().buffered().use { out ->
                        while (true) {
                            ensureActive()
                            val name = input.readUTF()
                            if (name.isEmpty()) break
                            if (observed.size >= MAX_CHUNKS) throw IOException("Entangle backup is too large.")
                            out.write(decodeChunk(crypto, name, input.readFrame(MAX_CHUNK_BYTES)))
                            observed.add(name)
                        }
                    }
                    val manifest = decodeManifest(crypto.open(LOCAL_MANIFEST, input.readFrame(MAX_MANIFEST_BYTES)))
                    if (manifest.bytes != snapshot.length() || manifest.chunks != observed || input.read() != -1) {
                        throw IOException("Entangle backup is incomplete.")
                    }
                    engine.restoreLibrarySnapshot(snapshot.absolutePath)
                }
            }
        }

    private data class Manifest(
        val bytes: Long,
        val chunks: List<String>,
    )

    private suspend fun <T> withSnapshot(action: suspend (File) -> T): T =
        withTempSnapshot {
            engine.exportLibrarySnapshot(it.absolutePath)
            action(it)
        }

    private suspend fun <T> withTempSnapshot(action: suspend (File) -> T): T {
        val file = File.createTempFile("entangle-library-", ".sqlite", cacheDir)
        try {
            return action(file)
        } finally {
            file.delete()
            File(file.path + "-wal").delete()
            File(file.path + "-shm").delete()
            File(file.path + "-journal").delete()
        }
    }

    companion object {
        private const val CHUNK_BYTES = 1024 * 1024
        private const val MAX_CHUNK_BYTES = CHUNK_BYTES + 8_192
        private const val MAX_CHUNKS = 32_768
        private const val MAX_MANIFEST_BYTES = 4 * 1024 * 1024
        private const val FILE_MAGIC = 0x45544732
        private const val LOCAL_MANIFEST = "local-manifest-v2"
        private val CHUNK_NAME = Regex("chunk-[a-f0-9]{64}")
        private val transferLock = Mutex()

        fun recoveryCode(): String =
            Base64
                .getUrlEncoder()
                .withoutPadding()
                .encodeToString(ByteArray(32).also(SecureRandom()::nextBytes))

        fun isRecoveryCode(value: String): Boolean =
            runCatching { Base64.getUrlDecoder().decode(value.trim()).size == 32 }.getOrDefault(false)

        private fun encodeManifest(
            bytes: Long,
            chunks: List<String>,
        ): ByteArray =
            JSONObject()
                .put("version", 2)
                .put("bytes", bytes)
                .put("created", Instant.now().toString())
                .put("chunks", JSONArray(chunks))
                .toString()
                .toByteArray()

        private fun decodeManifest(bytes: ByteArray): Manifest =
            try {
                val json = JSONObject(String(bytes, Charsets.UTF_8))
                val chunks = json.getJSONArray("chunks")
                val size = json.getLong("bytes")
                if (json.getInt("version") != 2 ||
                    chunks.length() !in 1..MAX_CHUNKS ||
                    size !in 1..(MAX_CHUNKS.toLong() * CHUNK_BYTES) ||
                    chunks.length().toLong() != (size + CHUNK_BYTES - 1) / CHUNK_BYTES
                ) {
                    throw IOException("Unsupported or invalid backup manifest.")
                }
                Manifest(
                    size,
                    List(chunks.length()) { index ->
                        chunks.getString(index).also { if (!CHUNK_NAME.matches(it)) throw IOException("Invalid backup chunk name.") }
                    },
                )
            } catch (error: org.json.JSONException) {
                throw IOException("Invalid backup manifest.", error)
            }

        private fun decodeChunk(
            key: RecoveryKey,
            name: String,
            sealed: ByteArray,
        ): ByteArray {
            if (!CHUNK_NAME.matches(name)) throw IOException("Invalid backup chunk name.")
            val plain = GZIPInputStream(key.open(name, sealed).inputStream()).use { it.readChunk(CHUNK_BYTES + 1) }
            if (plain.size !in 1..CHUNK_BYTES || key.chunkName(plain) != name) throw IOException("Invalid backup chunk.")
            return plain
        }

        private fun compress(bytes: ByteArray): ByteArray =
            java.io
                .ByteArrayOutputStream()
                .apply { GZIPOutputStream(this).use { it.write(bytes) } }
                .toByteArray()

        private fun InputStream.readChunk(limit: Int = CHUNK_BYTES): ByteArray {
            val bytes = ByteArray(limit)
            var size = 0
            while (size < limit) {
                val count = read(bytes, size, limit - size)
                if (count < 0) break
                size += count
            }
            return if (size == limit) bytes else bytes.copyOf(size)
        }

        private fun DataOutputStream.writeFrame(bytes: ByteArray) {
            writeInt(bytes.size)
            write(bytes)
        }

        private fun DataInputStream.readFrame(max: Int): ByteArray {
            val size = readInt()
            if (size !in 1..max) throw IOException("Invalid backup record length.")
            return ByteArray(size).also(::readFully)
        }
    }

    private class RecoveryKey(
        code: String,
    ) {
        private val inputKey = Base64.getUrlDecoder().decode(code.trim()).also { require(it.size == 32) }
        private val encryptionKey = SecretKeySpec(derive("entangle-backup-v2/encryption"), "AES")
        private val identityKey = SecretKeySpec(derive("entangle-backup-v2/chunk-name"), "HmacSHA256")
        private val random = SecureRandom()

        private fun derive(purpose: String): ByteArray =
            Mac
                .getInstance("HmacSHA256")
                .apply { init(SecretKeySpec(inputKey, "HmacSHA256")) }
                .doFinal(purpose.toByteArray())

        fun chunkName(bytes: ByteArray): String =
            "chunk-" +
                Mac
                    .getInstance("HmacSHA256")
                    .apply { init(identityKey) }
                    .doFinal(bytes)
                    .toHex()

        fun seal(
            name: String,
            plain: ByteArray,
        ): ByteArray {
            val nonce = ByteArray(12).also(random::nextBytes)
            return nonce + cipher(Cipher.ENCRYPT_MODE, name, nonce).doFinal(plain)
        }

        fun open(
            name: String,
            sealed: ByteArray,
        ): ByteArray =
            try {
                if (sealed.size < 28) throw IOException("Backup record is truncated.")
                cipher(Cipher.DECRYPT_MODE, name, sealed.copyOfRange(0, 12)).doFinal(sealed, 12, sealed.size - 12)
            } catch (error: java.security.GeneralSecurityException) {
                throw IOException("Could not unlock the backup. Check your recovery code.", error)
            }

        private fun cipher(
            mode: Int,
            name: String,
            nonce: ByteArray,
        ): Cipher =
            Cipher.getInstance("AES/GCM/NoPadding").apply {
                init(mode, encryptionKey, GCMParameterSpec(128, nonce))
                updateAAD(name.toByteArray())
            }

        private fun ByteArray.toHex(): String =
            buildString(size * 2) {
                for (byte in this@toHex) {
                    val value = byte.toInt() and 0xff
                    append("0123456789abcdef"[value shr 4])
                    append("0123456789abcdef"[value and 15])
                }
            }
    }
}
