package dev.entangle.app.data

import dev.entangle.app.domain.RemoteCatalogEntry
import java.io.File

internal interface RemoteSourceClient {
    val providerId: String

    suspend fun uploadFile(
        remoteName: String,
        file: File,
        mimeType: String,
    ): RemoteCatalogEntry

    suspend fun downloadFile(
        locator: String,
        destination: File,
    )

    fun rangeFetcher(
        locator: String,
        knownSize: Long?,
    ): RemoteByteRangeFetcher

    suspend fun head(locator: String): RemoteCatalogEntry?

    suspend fun delete(locator: String)

    suspend fun listFiles(): List<RemoteCatalogEntry>
}

internal interface VaultObjectStorageClient {
    val providerId: String

    suspend fun putBytes(
        objectPath: String,
        bytes: ByteArray,
        contentType: String,
    )

    suspend fun getBytes(objectPath: String): ByteArray

    suspend fun exists(objectPath: String): Boolean
}
