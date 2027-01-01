package dev.entangle.app.core

/** De-duplication rules for importing files found by a folder scan. */
internal object FolderImportPolicy {
    /**
     * A scanned file is new when neither its URI nor its content key was imported before and no
     * library document already uses its display name.
     */
    fun isNew(
        uriKey: String,
        dedupKey: String,
        displayName: String,
        knownKeys: Set<String>,
        existingTitles: Set<String>,
    ): Boolean =
        uriKey !in knownKeys &&
            dedupKey !in knownKeys &&
            displayName.lowercase() !in existingTitles

    /** Keys recorded after a successful import. */
    fun keysAfterImport(
        uriKey: String,
        dedupKey: String,
    ): Set<String> = setOf(uriKey, dedupKey)
}
