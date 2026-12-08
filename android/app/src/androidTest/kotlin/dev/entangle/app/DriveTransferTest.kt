package dev.entangle.app

import androidx.test.platform.app.InstrumentationRegistry
import dev.entangle.app.data.CloudLifecycleCoordinator
import dev.entangle.app.data.CloudPreferences
import dev.entangle.app.data.DiskBlockRangeCache
import dev.entangle.app.data.DocumentCoverCache
import dev.entangle.app.data.DriveEditionChangedException
import dev.entangle.app.data.GoogleDriveClient
import dev.entangle.app.data.PrivateDocumentSourceStorage
import dev.entangle.app.data.digestFile
import dev.entangle.app.data.toDomain
import dev.entangle.app.domain.RemoteCatalogEntry
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.entangle_android.Engine
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.util.UUID

class DriveTransferTest {
    @Test
    fun interruptedDownloadResumesAndVerifiesTheEditionBeforePublishing() =
        withDrive { drive, replies, scratch ->
            val destination = File(scratch, "book.pdf")
            val entry = RemoteCatalogEntry("google_drive", "book", "Book.pdf", 6, "revision:r1:$CHECKSUM", checksum = CHECKSUM)
            replies.add(Reply(200, "abc"))
            assertTrue(runCatching { drive.downloadFile(entry, destination) }.exceptionOrNull() is IOException)
            assertTrue(!destination.exists())

            replies.add(
                Reply(206, "def", mapOf("Content-Range" to "bytes 3-5/6")) { connection ->
                    assertEquals("bytes=3-", connection.getRequestProperty("Range"))
                },
            )
            replies.add(Reply(200, FILE_JSON))
            drive.downloadFile(entry, destination)
            assertEquals("abcdef", destination.readText())
            assertEquals(CHECKSUM, digestFile(destination, "MD5"))

            replies.add(Reply(404))
            assertNull(drive.head("deleted"))
            replies.add(Reply(200, """{"id":"deleted","name":"Book.pdf","trashed":true}"""))
            assertNull(drive.head("trashed"))
        }

    @Test
    fun rangeCacheReusesAValidatedBlockAndRejectsChangedMedia() =
        withDrive { drive, replies, scratch ->
            val cache = DiskBlockRangeCache(File(scratch, "ranges"), blockSizeBytes = 2)
            val range = drive.rangeFetcher("book", 6, "revision:r1:$CHECKSUM")
            replies.add(Reply(206, "ab", mapOf("Content-Range" to "bytes 0-1/6", "ETag" to "\"media-r1\"")))
            replies.add(Reply(200, FILE_JSON))
            val buffer = ByteArray(2)
            assertEquals(2, cache.read("book", 0, 2, 6, buffer, range))
            assertEquals("ab", buffer.decodeToString())
            assertEquals(2, cache.read("book", 0, 2, 6, buffer, range))
            replies.add(
                Reply(412) { connection ->
                    assertEquals("\"media-r1\"", connection.getRequestProperty("If-Match"))
                },
            )
            val changed = runCatching { cache.read("book", 2, 2, 6, buffer, range) }.exceptionOrNull()
            assertTrue(changed is DriveEditionChangedException)
            assertEquals(2L, cache.totalBytes())
        }

    @Test
    fun uploadCreatesTheLibraryFolderAndStoresDriveRevisionAndChecksum() =
        withDrive { drive, replies, scratch ->
            val source = File(scratch, "book.pdf").apply { writeText("abcdef") }
            replies.add(Reply(200, """{"files":[]}"""))
            replies.add(
                Reply(200, """{"id":"folder"}""") { connection ->
                    assertEquals("POST", connection.requestMethod)
                    assertTrue(connection.body.toString().contains("Entangle Library"))
                },
            )
            replies.add(
                Reply(200, headers = mapOf("Location" to "https://www.googleapis.com/upload/session")) { connection ->
                    assertEquals("POST", connection.requestMethod)
                    assertTrue(connection.body.toString().contains(""" "parents":["folder"]""".trimStart()))
                },
            )
            replies.add(
                Reply(200, FILE_JSON) { connection ->
                    assertEquals("PUT", connection.requestMethod)
                    assertEquals("bytes 0-5/6", connection.getRequestProperty("Content-Range"))
                    assertEquals("abcdef", connection.body.toString())
                },
            )
            val uploaded = drive.uploadFile("Book.pdf", source, "application/pdf")
            assertEquals("book", uploaded.locator)
            assertEquals(6L, uploaded.sizeBytes)
            assertEquals("revision:r1:$CHECKSUM", uploaded.etag)
            assertEquals(CHECKSUM, uploaded.checksum)
        }

    @Test
    fun expiredAccessIsRenewedOnceAndOnlySharedFolderChildrenAreReturned() =
        withDrive { drive, replies, _ ->
            replies.add(
                Reply(401) { connection ->
                    assertEquals("Bearer initial-token", connection.getRequestProperty("Authorization"))
                },
            )
            replies.add(
                Reply(200, """{"files":[$FILE_JSON]}""") { connection ->
                    assertEquals("Bearer renewed-token", connection.getRequestProperty("Authorization"))
                    assertTrue(connection.url.toString().contains("in%20parents"))
                },
            )
            assertEquals(listOf("book"), drive.folderChildren("folder").map { it.locator })
        }

    @Test
    fun offloadAndRehydrateKeepIndexedKnowledgeAndReadingPosition() =
        withDrive { drive, replies, scratch ->
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val files = PrivateDocumentSourceStorage(File(scratch, "books"))
            val text = "The radial nerve supplies the triceps brachii and extends into the forearm."
            val stored = files.storeWithDigest("book", text.byteInputStream())
            val digest = digestFile(stored.file, "MD5")
            val metadata =
                """{"id":"book","name":"Book.txt","size":"${stored.byteCount}","headRevisionId":"r1",""" +
                    """"md5Checksum":"$digest","mimeType":"text/plain"}"""
            Engine.open(File(scratch, "library.sqlite").absolutePath).use { engine ->
                engine.registerRemoteDocument(
                    "book",
                    "Book.txt",
                    stored.file.absolutePath,
                    "text/plain",
                    "google_drive",
                    "book",
                    "revision:r1:$digest",
                    stored.sha256Hex,
                    stored.byteCount.toULong(),
                    true,
                    false,
                )
                assertEquals("ready", engine.processDocument("book", 16u).state)
                engine.savePosition("book", 0u, 31u)
                val id = engine.passages("book", null).single().id
                val coordinator =
                    CloudLifecycleCoordinator(
                        context,
                        engine,
                        files,
                        DocumentCoverCache(File(scratch, "covers")),
                        DiskBlockRangeCache(File(scratch, "blocks")),
                        CloudPreferences(context, "drive-transfer-test-cache"),
                        googleDrive = drive,
                    )
                replies.add(Reply(200, metadata))
                val offloaded = coordinator.offloadLocalCopy(engine.documents().single().toDomain())
                assertTrue(!offloaded.cachedLocally && !stored.file.exists())
                assertEquals(id, engine.search("radial", null, 5u).single().id)
                assertEquals(31, offloaded.scrollOffset)

                replies.add(Reply(200, metadata))
                replies.add(Reply(200, text))
                replies.add(Reply(200, metadata))
                val restored = coordinator.hydrateToLocalCache(offloaded)
                assertTrue(restored.cachedLocally)
                assertEquals(text, File(restored.localPath).readText())
                assertEquals(id, engine.passages("book", null).single().id)
                assertEquals(31, restored.scrollOffset)
            }
        }

    private fun withDrive(run: suspend (GoogleDriveClient, ArrayDeque<Reply>, File) -> Unit) =
        runBlocking {
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val preferences = CloudPreferences(context, "drive-transfer-${UUID.randomUUID()}")
            preferences.saveDriveAccount("reader@example.com")
            val replies = ArrayDeque<Reply>()
            val sandbox = Files.createTempDirectory(context.cacheDir.toPath(), "drive-transfer-").toFile()
            try {
                val drive =
                    GoogleDriveClient(
                        context,
                        preferences,
                        openConnection = { url -> TestConnection(url, replies.removeFirst()) },
                        tokenProvider = { _, rejected -> if (rejected == null) "initial-token" else "renewed-token" },
                    )
                run(drive, replies, sandbox)
                assertTrue("Unused replies: ${replies.size}", replies.isEmpty())
            } finally {
                preferences.clearDriveAccount()
                sandbox.deleteRecursively()
            }
        }

    private class Reply(
        val status: Int,
        val content: String = "",
        val headers: Map<String, String> = emptyMap(),
        val verify: (TestConnection) -> Unit = {},
    )

    private class TestConnection(
        url: URL,
        private val reply: Reply,
    ) : HttpURLConnection(url) {
        val body = ByteArrayOutputStream()

        override fun getResponseCode(): Int {
            reply.verify(this)
            return reply.status
        }

        override fun getHeaderField(name: String) = reply.headers[name]

        override fun getInputStream() = reply.content.byteInputStream()

        override fun getOutputStream() = body

        override fun connect() = Unit

        override fun disconnect() = Unit

        override fun usingProxy() = false
    }

    companion object {
        private const val CHECKSUM = "e80b5017098950fc58aad83c8c14978e"
        private const val FILE_JSON =
            """{"id":"book","name":"Book.pdf","size":"6","headRevisionId":"r1",""" +
                """"md5Checksum":"$CHECKSUM","mimeType":"application/pdf"}"""
    }
}
