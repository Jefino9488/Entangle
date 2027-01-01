package dev.entangle.app.core

import dev.entangle.app.R
import dev.entangle.app.data.BookCatalogEntry
import dev.entangle.app.data.CatalogLookupResult
import dev.entangle.app.data.DiscoverCatalogHint
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.NoticeText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Catalog and category operations needed to organize the library. */
internal interface LibraryOrganizer {
    suspend fun resolveCatalog(
        document: LibraryDocument,
        hint: DiscoverCatalogHint?,
        onlineLookupEnabled: Boolean,
    ): CatalogLookupResult?

    fun cachedEntry(documentId: String): BookCatalogEntry?

    fun cacheEntry(
        documentId: String,
        entry: BookCatalogEntry,
    )

    suspend fun persistCatalogAuthor(
        documentId: String,
        author: String,
    ): Boolean

    suspend fun resolveOrCreateCategory(name: String): String

    suspend fun assignCategory(
        documentId: String,
        categoryId: String?,
    ): Boolean
}

/**
 * Enriches documents with catalog metadata and assigns categories, one document at a time.
 *
 * The work is cancellable between documents and reports progress through callbacks, so the
 * ViewModel only wires state and the catalog implementation.
 */
internal class OrganizeCoordinator(
    private val scope: CoroutineScope,
    private val organizer: LibraryOrganizer,
    private val now: () -> Long,
    private val onOrganizing: (Boolean) -> Unit,
    private val onStatus: (NoticeText?) -> Unit,
    private val onLibraryChanged: suspend () -> Unit,
    private val onCatalogMetadataChanged: () -> Unit,
) {
    private var job: Job? = null

    fun organize(
        targets: List<Pair<LibraryDocument, DiscoverCatalogHint?>>,
        showBanner: Boolean,
        onlineLookupEnabled: Boolean,
    ) {
        if (targets.isEmpty()) return
        if (showBanner) job?.cancel()
        val started =
            scope.launch {
                if (showBanner) {
                    onOrganizing(true)
                    onStatus(NoticeText(R.string.organize_matching))
                }
                try {
                    var changed = false
                    targets.forEachIndexed { index, (document, hint) ->
                        currentCoroutineContext().ensureActive()
                        if (showBanner) {
                            onStatus(
                                NoticeText(
                                    R.string.organize_checking,
                                    listOf(index + 1, targets.size, document.title),
                                ),
                            )
                        }
                        val resolved =
                            runCatchingCancellable {
                                organizer.resolveCatalog(document, hint, onlineLookupEnabled)
                            }.getOrNull()
                        val cached = organizer.cachedEntry(document.id)
                        val author = resolved?.author ?: cached?.author
                        if (!author.isNullOrBlank() &&
                            organizer.persistCatalogAuthor(document.id, author.trim())
                        ) {
                            changed = true
                        }
                        val categoryName = resolved?.primaryCategory ?: cached?.primaryCategory
                        val subjects =
                            resolved?.subjects?.takeIf { it.isNotEmpty() } ?: cached?.subjects.orEmpty()
                        organizer.cacheEntry(
                            document.id,
                            BookCatalogEntry(
                                // Author is durable SQLite metadata. Legacy cached values are migrated
                                // once and removed so the database is the single source of truth.
                                author = null,
                                primaryCategory = categoryName,
                                subjects = subjects,
                                isbn = resolved?.isbn ?: cached?.isbn,
                                source = resolved?.source ?: cached?.source ?: "checked",
                                updatedAtMs = now(),
                            ),
                        )
                        if (!categoryName.isNullOrBlank()) {
                            runCatchingCancellable {
                                val categoryId = organizer.resolveOrCreateCategory(categoryName)
                                if (organizer.assignCategory(document.id, categoryId)) changed = true
                            }
                        } else {
                            runCatchingCancellable {
                                if (organizer.assignCategory(document.id, null)) changed = true
                            }
                        }
                    }
                    if (changed) onLibraryChanged() else onCatalogMetadataChanged()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } finally {
                    if (showBanner) {
                        onOrganizing(false)
                        onStatus(null)
                    }
                }
            }
        if (showBanner) job = started
    }
}

/**
 * `runCatching` also catches [CancellationException], which would let a cancelled organize run
 * process one more document. Cancellation must always propagate.
 */
private suspend fun <T> runCatchingCancellable(block: suspend () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Result.failure(error)
    }
