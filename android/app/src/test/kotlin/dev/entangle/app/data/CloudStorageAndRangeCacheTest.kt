package dev.entangle.app.data

import com.google.android.gms.auth.api.identity.AuthorizationRequest.Prompt
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.RemoteCatalogEntry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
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
    fun driveConsentPromptIsReservedForPickerRequests() {
        assertEquals(Prompt.NOT_SET, driveAuthorizationPrompt(pickBooks = false, switchAccount = false, hasAccount = false))
        assertEquals(Prompt.NOT_SET, driveAuthorizationPrompt(pickBooks = false, switchAccount = false, hasAccount = true))
        assertEquals(Prompt.SELECT_ACCOUNT, driveAuthorizationPrompt(pickBooks = false, switchAccount = true, hasAccount = false))
        assertEquals(Prompt.CONSENT, driveAuthorizationPrompt(pickBooks = true, switchAccount = false, hasAccount = true))
        assertEquals(
            Prompt.CONSENT or Prompt.SELECT_ACCOUNT,
            driveAuthorizationPrompt(pickBooks = true, switchAccount = false, hasAccount = false),
        )
    }

    @Test
    fun pickerKeepsUniqueFileAndFolderIdsInSelectionOrder() {
        assertEquals(listOf("first", "folder", "third"), pickedDriveIds(" first,folder,first,,third "))
        assertTrue(pickedDriveIds(null).isEmpty())
    }

    @Test
    fun interruptedDownloadRetainsBytesAndCanResumeFromTheExactOffset() {
        val destination = ByteArrayOutputStream()
        assertThrows(IOException::class.java) { copyDriveBytes("abc".byteInputStream(), destination, 6) }
        assertEquals(3, destination.size())
        validateRange("bytes 3-5/6", destination.size().toLong(), 5, 6)
        copyDriveBytes("def".byteInputStream(), destination, 3)
        assertEquals("abcdef", destination.toString())
        assertThrows(RangeUnsupportedException::class.java) { validateRange("bytes 0-5/6", 3, 5, 6) }
        assertThrows(RangeUnsupportedException::class.java) { validateRange(null, 3, 5, 6) }
    }

    @Test
    fun uploadUsesTheBytesDriveAcknowledged() {
        assertEquals(256L, uploadedOffset("bytes=0-255"))
        assertEquals(0L, uploadedOffset(null))
        assertEquals(0L, uploadedOffset("bytes=1-255"))
    }

    @Test
    fun driveEditionAcceptsExistingChecksumsAndRejectsChangedRevisions() {
        val current = RemoteCatalogEntry("google_drive", "id", "Title", 6, "revision:r2:abcdef", checksum = "abcdef", revision = "r2")
        assertTrue(current.matchesDriveEdition("abcdef"))
        assertTrue(current.matchesDriveEdition("revision:r2:abcdef"))
        assertTrue(!current.matchesDriveEdition("revision:r1:abcdef"))
        assertTrue(!current.matchesDriveEdition(null))
    }

    @Test
    fun legacySourceKeepsOriginalMetadataAndIsIneligibleForRemoteReading() {
        for (provider in listOf("s3", "webdav")) {
            val book =
                LibraryDocument(
                    "legacy",
                    "Legacy book",
                    "/cached.pdf",
                    "application/pdf",
                    sourceProvider = provider,
                    sourceLocator = "original.pdf",
                )
            assertTrue(book.isLegacyCloudSource)
            assertTrue(!book.isAvailableRemotely)
            assertTrue(book.cachedLocally)
            assertEquals("original.pdf", book.sourceLocator)
        }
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
