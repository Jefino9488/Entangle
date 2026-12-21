package dev.entangle.app.core

import dev.entangle.app.domain.LibraryDocument
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryMetadataPolicyTest {
    @Test
    fun localDocumentsAreLocal() {
        assertEquals("local", LibraryMetadataPolicy.sourceType(document()))
    }

    @Test
    fun driveProviderIsADriveSource() {
        assertEquals("google_drive", LibraryMetadataPolicy.sourceType(document(provider = "google_drive")))
    }

    @Test
    fun remotelyAvailableDocumentsAreDriveSources() {
        assertEquals(
            "google_drive",
            LibraryMetadataPolicy.sourceType(document(provider = "google_drive", locator = "drive-id")),
        )
    }

    @Test
    fun legacyCloudProvidersAreLocal() {
        assertEquals("local", LibraryMetadataPolicy.sourceType(document(provider = "s3", locator = "key")))
    }

    private fun document(
        provider: String = "local",
        locator: String? = null,
    ) = LibraryDocument(
        id = "d1",
        title = "Book",
        localPath = "/tmp/d1",
        mediaType = "text/plain",
        sourceProvider = provider,
        sourceLocator = locator,
    )
}
