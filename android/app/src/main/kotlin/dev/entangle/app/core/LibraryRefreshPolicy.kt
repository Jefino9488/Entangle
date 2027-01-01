package dev.entangle.app.core

import dev.entangle.app.domain.LibraryDocument

/** What a library refresh needs to update, derived from the previous and new document lists. */
internal data class LibraryRefreshDecision(
    val indexingChanged: Boolean,
    val readyCountChanged: Boolean,
    val cacheChanged: Boolean,
    val selectedMetadataChanged: Boolean,
    val selected: LibraryDocument?,
    val readerDataChanged: Boolean,
    val passageLinksChanged: Boolean,
)

/** Pure diffing rules for [LibraryRefreshPolicy], kept out of the ViewModel's I/O. */
internal object LibraryRefreshPolicy {
    fun decide(
        previous: List<LibraryDocument>,
        current: List<LibraryDocument>,
        selected: LibraryDocument?,
    ): LibraryRefreshDecision {
        val indexingChanged =
            current.map { it.id to it.indexedPassages } != previous.map { it.id to it.indexedPassages }
        val readyCountChanged =
            current.count { it.ingestionState == "ready" } != previous.count { it.ingestionState == "ready" }
        val cacheChanged =
            readyCountChanged ||
                current.size != previous.size ||
                current.map { it.id to it.cachedLocally } != previous.map { it.id to it.cachedLocally }
        val updated = current.find { it.id == selected?.id }
        val metadataChanged =
            updated == null ||
                selected == null ||
                updated.indexedPassages != selected.indexedPassages ||
                updated.ingestionState != selected.ingestionState ||
                updated.cachedLocally != selected.cachedLocally ||
                updated.sourceProvider != selected.sourceProvider ||
                updated.sourceLocator != selected.sourceLocator ||
                updated.remoteEtag != selected.remoteEtag ||
                updated.lastReadAt != selected.lastReadAt ||
                updated.title != selected.title ||
                updated.error != selected.error
        val readerDataChanged =
            updated != null &&
                (
                    updated.indexedPassages != selected?.indexedPassages ||
                        updated.ingestionState != selected?.ingestionState
                )
        return LibraryRefreshDecision(
            indexingChanged = indexingChanged,
            readyCountChanged = readyCountChanged,
            cacheChanged = cacheChanged,
            selectedMetadataChanged = metadataChanged,
            selected = updated,
            readerDataChanged = readerDataChanged,
            passageLinksChanged = updated != null && readyCountChanged,
        )
    }
}
