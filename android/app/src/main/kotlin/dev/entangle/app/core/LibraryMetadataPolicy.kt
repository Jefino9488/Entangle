package dev.entangle.app.core

import dev.entangle.app.domain.LibraryDocument

/** Derived library labels used by telemetry and reader state. */
internal object LibraryMetadataPolicy {
    /** A document counts as a Drive source when it came from Drive or is still available remotely. */
    fun sourceType(document: LibraryDocument): String =
        if (document.sourceProvider == "google_drive" || document.isAvailableRemotely) "google_drive" else "local"
}
