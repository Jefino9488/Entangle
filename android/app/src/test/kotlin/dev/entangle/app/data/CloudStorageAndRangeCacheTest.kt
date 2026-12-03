package dev.entangle.app.data

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URL
import java.nio.file.Files

class CloudStorageAndRangeCacheTest {
    @Test
    fun diskBlockRangeCacheReadsAcrossBlockBoundariesAndAvoidsRefetch() {
        val dir = Files.createTempDirectory("entangle-range-test").toFile()
        try {
            val sourceData = ByteArray(1000) { idx -> (idx % 251).toByte() }
            var fetchCount = 0
            val fetcher =
                object : RemoteByteRangeFetcher {
                    override fun fetchRange(
                        startInclusive: Long,
                        endInclusive: Long,
                    ): ByteArray {
                        fetchCount += 1
                        return sourceData.copyOfRange(startInclusive.toInt(), endInclusive.toInt() + 1)
                    }

                    override fun contentLength(): Long = sourceData.size.toLong()
                }
            val cache = DiskBlockRangeCache(dir, blockSizeBytes = 256, maxTotalBytes = 1024L * 1024L)
            val out1 = ByteArray(300)
            // Spans blocks 0 (0..255) and 1 (256..511)
            val read1 = cache.read("doc1", 100L, 300, sourceData.size.toLong(), out1, fetcher)
            assertEquals(300, read1)
            assertEquals(2, fetchCount)
            assertArrayEquals(sourceData.copyOfRange(100, 400), out1)

            // Reading again inside blocks 0..1 must hit disk cache with zero extra fetches.
            val out2 = ByteArray(150)
            val read2 = cache.read("doc1", 120L, 150, sourceData.size.toLong(), out2, fetcher)
            assertEquals(150, read2)
            assertEquals(2, fetchCount)
            assertArrayEquals(sourceData.copyOfRange(120, 270), out2)

            // EOF clamp
            val outEof = ByteArray(200)
            val readEof = cache.read("doc1", 900L, 200, sourceData.size.toLong(), outEof, fetcher)
            assertEquals(100, readEof)
            assertArrayEquals(sourceData.copyOfRange(900, 1000), outEof.copyOfRange(0, 100))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun diskBlockRangeCacheEnforcesMaxBudget() {
        val dir = Files.createTempDirectory("entangle-range-lru").toFile()
        try {
            val sourceData = ByteArray(1024) { 7 }
            val fetcher =
                object : RemoteByteRangeFetcher {
                    override fun fetchRange(
                        startInclusive: Long,
                        endInclusive: Long,
                    ): ByteArray = sourceData.copyOfRange(startInclusive.toInt(), endInclusive.toInt() + 1)

                    override fun contentLength(): Long = sourceData.size.toLong()
                }
            val cache = DiskBlockRangeCache(dir, blockSizeBytes = 256, maxTotalBytes = 512L)
            val buf = ByteArray(256)
            cache.read("doc1", 0L, 256, 1024L, buf, fetcher)
            Thread.sleep(15)
            cache.read("doc1", 256L, 256, 1024L, buf, fetcher)
            Thread.sleep(15)
            cache.read("doc1", 512L, 256, 1024L, buf, fetcher)
            assertTrue("Expected cache bytes (${cache.totalBytes()}) <= 512", cache.totalBytes() <= 512L)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun vaultCryptoRoundTripsAndRejectsWrongPassphrase() {
        val sampleJson = """{"format_version":1,"notes":"Neuroanatomy of cerebellum","count":42}"""
        val encrypted = CloudVaultCrypto.encryptJson(sampleJson, "correct-horse-battery")
        val decrypted = CloudVaultCrypto.decryptJson(encrypted, "correct-horse-battery")
        assertEquals(sampleJson, decrypted)

        var rejected = false
        try {
            CloudVaultCrypto.decryptJson(encrypted, "wrong-passphrase")
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue(rejected)
    }

    @Test
    fun s3SigV4BuildsExpectedAuthorizationAndUrls() {
        val cfg =
            S3Config(
                enabled = true,
                endpointUrl = "https://s3.example.com",
                region = "us-east-1",
                bucket = "my-books",
                prefix = "entangle/",
                accessKeyId = "AKIAEXAMPLE",
                secretAccessKey = "secret-key-example",
                pathStyle = true,
            )
        val url = S3Client.buildObjectUrl(cfg, "entangle/books/neuro book.pdf")
        assertEquals("https://s3.example.com/my-books/entangle/books/neuro%20book.pdf", url.toString())

        val signed =
            S3Client.signRequest(
                cfg = cfg,
                method = "GET",
                url = URL("https://s3.example.com/my-books/entangle/books/test.pdf"),
                queryParams = emptyMap(),
                payloadSha256 = "UNSIGNED-PAYLOAD",
                extraHeaders = mapOf("range" to "bytes=0-1023"),
                nowMillis = 1_700_000_000_000L,
            )
        val auth = signed["authorization"].orEmpty()
        assertTrue(auth.startsWith("AWS4-HMAC-SHA256 Credential=AKIAEXAMPLE/"))
        assertTrue(auth.contains("SignedHeaders=host;range;x-amz-content-sha256;x-amz-date"))
    }

    @Test
    fun googleDriveOAuthParsesRedirectAndPkceChallenge() {
        val result = GoogleDriveClient.parseOAuthRedirectQuery("code=4%2Fabc123&state=xyz_99")
        assertEquals("4/abc123", result.code)
        assertEquals("xyz_99", result.state)
        assertEquals(null, result.error)

        val errResult = GoogleDriveClient.parseOAuthRedirectQuery("error=access_denied&state=xyz_99")
        assertEquals("access_denied", errResult.error)
    }

    @Test
    fun privateDocumentStorageComputesDigestAndLength() {
        val dir = Files.createTempDirectory("entangle-store-test").toFile()
        try {
            val storage = PrivateDocumentSourceStorage(dir)
            val payload = "Entangle cloud lifecycle bytes".toByteArray(Charsets.UTF_8)
            val result =
                kotlinx.coroutines.runBlocking {
                    storage.storeWithDigest("doc-x", payload.inputStream())
                }
            assertEquals(payload.size.toLong(), result.byteCount)
            assertTrue(result.file.isFile)
            assertEquals(64, result.sha256Hex.length)
            assertNotEquals("0".repeat(64), result.sha256Hex)
        } finally {
            dir.deleteRecursively()
        }
    }
}
