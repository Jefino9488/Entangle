package dev.entangle.app.core

import dev.entangle.app.data.BookCatalogEntry
import dev.entangle.app.data.CatalogLookupResult
import dev.entangle.app.data.DiscoverCatalogHint
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.NoticeText
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class OrganizeCoordinatorTest {
    private val scope = CoroutineScope(Dispatchers.Unconfined + Job())
    private val organizer = FakeOrganizer()
    private val statuses = mutableListOf<NoticeText?>()
    private val organizing = mutableListOf<Boolean>()
    private var libraryChanged = 0
    private var metadataChanged = 0
    private lateinit var coordinator: OrganizeCoordinator

    @Before
    fun setUp() {
        coordinator =
            OrganizeCoordinator(
                scope = scope,
                organizer = organizer,
                now = { 42L },
                onOrganizing = { organizing.add(it) },
                onStatus = { statuses.add(it) },
                onLibraryChanged = { libraryChanged++ },
                onCatalogMetadataChanged = { metadataChanged++ },
            )
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun emptyTargetsDoNothing() {
        coordinator.organize(emptyList(), showBanner = true, onlineLookupEnabled = true)

        assertTrue(statuses.isEmpty())
        assertTrue(organizer.resolvedTitles.isEmpty())
    }

    @Test
    fun assignsResolvedCategoriesAndRefreshesTheLibrary() {
        coordinator.organize(listOf(document("d1") to null, document("d2") to null), showBanner = true, onlineLookupEnabled = true)

        assertEquals(listOf("d1" to "cat-Medicine", "d2" to "cat-Medicine"), organizer.assignments)
        assertEquals(1, libraryChanged)
        assertEquals(0, metadataChanged)
        assertEquals(listOf(true, false), organizing)
        assertEquals(NoticeText(dev.entangle.app.R.string.organize_matching), statuses.first())
        assertTrue(
            statuses.contains(
                NoticeText(
                    dev.entangle.app.R.string.organize_checking,
                    listOf(1, 2, "Book d1"),
                ),
            ),
        )
        assertNull(statuses.last())
    }

    @Test
    fun withoutACategoryPersistsTheCachedAuthorAndClearsTheLegacyCopy() {
        organizer.resolution = null
        organizer.cached["d1"] = BookCatalogEntry(author = "Cached Author", isbn = "isbn-1")

        coordinator.organize(listOf(document("d1") to null), showBanner = false, onlineLookupEnabled = true)

        assertEquals(1, libraryChanged)
        assertEquals(0, metadataChanged)
        assertEquals(listOf("d1" to null), organizer.assignments)
        assertEquals(mapOf("d1" to "Cached Author"), organizer.persistedAuthors)
        assertNull(organizer.cached["d1"]?.author)
        assertEquals("isbn-1", organizer.cached["d1"]?.isbn)
        assertEquals(42L, organizer.cached["d1"]?.updatedAtMs)
        assertTrue(statuses.isEmpty())
        assertTrue(organizing.isEmpty())
    }

    @Test
    fun retryPreservesCachedRealCategoryAndAssignsIt() {
        organizer.resolution = null
        organizer.cached["d1"] =
            BookCatalogEntry(
                primaryCategory = "Pathology",
                subjects = listOf("Pathology", "Medical / Pathology"),
                isbn = "9780443264528",
                source = "open_library",
            )

        coordinator.organize(listOf(document("d1") to null), showBanner = false, onlineLookupEnabled = true)

        assertEquals(listOf("d1" to "cat-Pathology"), organizer.assignments)
        assertEquals("Pathology", organizer.cached["d1"]?.primaryCategory)
        assertEquals(listOf("Pathology", "Medical / Pathology"), organizer.cached["d1"]?.subjects)
        assertEquals("9780443264528", organizer.cached["d1"]?.isbn)
        assertEquals("open_library", organizer.cached["d1"]?.source)
        assertEquals(1, libraryChanged)
    }

    @Test
    fun aFailedAssignmentDoesNotCountAsAChange() {
        organizer.resolution = organizer.resolution?.copy(author = null)
        organizer.assignResult = false

        coordinator.organize(listOf(document("d1") to null), showBanner = false, onlineLookupEnabled = true)

        assertEquals(0, libraryChanged)
        assertEquals(1, metadataChanged)
    }

    @Test
    fun aFailingResolutionFallsBackToCachedMetadata() {
        organizer.cached["d1"] = BookCatalogEntry(author = "Cached")
        organizer.failure = IllegalStateException("catalog offline")

        coordinator.organize(listOf(document("d1") to null), showBanner = false, onlineLookupEnabled = true)

        assertEquals("Cached", organizer.persistedAuthors["d1"])
        assertNull(organizer.cached["d1"]?.author)
        assertEquals(1, libraryChanged)
    }

    @Test
    fun startingANewBannerRunCancelsThePreviousOne() {
        organizer.gate = CompletableDeferred()
        coordinator.organize(listOf(document("d1") to null, document("d2") to null), showBanner = true, onlineLookupEnabled = true)
        coordinator.organize(listOf(document("d3") to null), showBanner = true, onlineLookupEnabled = true)
        organizer.gate?.complete(Unit)

        assertEquals(listOf("d1", "d3"), organizer.resolvedTitles)
        assertFalse(organizer.resolvedTitles.contains("d2"))
    }

    private class FakeOrganizer : LibraryOrganizer {
        val cached = mutableMapOf<String, BookCatalogEntry>()
        val persistedAuthors = mutableMapOf<String, String>()
        val resolvedTitles = mutableListOf<String>()
        val assignments = mutableListOf<Pair<String, String?>>()
        var resolution: CatalogLookupResult? =
            CatalogLookupResult(author = "Author", primaryCategory = "Medicine", source = "google_books")
        var assignResult = true
        var failure: Exception? = null
        var gate: CompletableDeferred<Unit>? = null

        override suspend fun resolveCatalog(
            document: LibraryDocument,
            hint: DiscoverCatalogHint?,
            onlineLookupEnabled: Boolean,
        ): CatalogLookupResult? {
            resolvedTitles += document.id
            gate?.await()
            failure?.let { throw it }
            return resolution
        }

        override fun cachedEntry(documentId: String): BookCatalogEntry? = cached[documentId]

        override fun cacheEntry(
            documentId: String,
            entry: BookCatalogEntry,
        ) {
            cached[documentId] = entry
        }

        override suspend fun persistCatalogAuthor(
            documentId: String,
            author: String,
        ): Boolean {
            if (persistedAuthors.containsKey(documentId)) return false
            persistedAuthors[documentId] = author
            return true
        }

        override suspend fun resolveOrCreateCategory(name: String): String = "cat-$name"

        override suspend fun assignCategory(
            documentId: String,
            categoryId: String?,
        ): Boolean {
            assignments += documentId to categoryId
            return assignResult
        }
    }

    private companion object {
        fun document(id: String) = LibraryDocument(id = id, title = "Book $id", localPath = "/tmp/$id.txt", mediaType = "text/plain")
    }
}
