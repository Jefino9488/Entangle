package dev.entangle.app.data

import android.content.Context
import androidx.core.content.edit

data class BookCatalogEntry(
    val author: String? = null,
    val primaryCategory: String? = null,
    val subjects: List<String> = emptyList(),
    val isbn: String? = null,
    val source: String = "",
    val updatedAtMs: Long = 0L,
)

internal class BookCatalogCache(
    context: Context,
) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    init {
        migrateUnvalidatedCatalogEntries()
    }

    @Synchronized
    fun get(documentId: String): BookCatalogEntry? {
        val raw = prefs.getString(documentId, null) ?: return null
        return decodeEntry(raw)
    }

    @Synchronized
    fun put(
        documentId: String,
        entry: BookCatalogEntry,
    ) {
        prefs.edit {
            putString(documentId, encodeEntry(entry))
        }
    }

    @Synchronized
    fun all(): Map<String, BookCatalogEntry> =
        prefs.all
            .mapNotNull { (key, value) ->
                val raw = value as? String ?: return@mapNotNull null
                decodeEntry(raw)?.let { key to it }
            }.toMap()

    @Synchronized
    fun remove(documentId: String) {
        prefs.edit { remove(documentId) }
    }

    @Synchronized
    fun clearLegacyAuthor(documentId: String) {
        val entry = get(documentId) ?: return
        if (entry.author != null) put(documentId, entry.copy(author = null))
    }

    @Synchronized
    private fun migrateUnvalidatedCatalogEntries() {
        if (prefs.getInt(KEY_IDENTITY_VALIDATION_VERSION, 0) >= IDENTITY_VALIDATION_VERSION) return
        // Entries written before strict title/author matching cannot be trusted as shelves.
        // Keep author/ISBN values so startup can still move them into durable metadata.
        val cleared =
            prefs.all.mapNotNull { (key, value) ->
                val raw = value as? String ?: return@mapNotNull null
                val entry = decodeEntry(raw) ?: return@mapNotNull null
                key to
                    encodeEntry(
                        entry.copy(
                            primaryCategory = null,
                            subjects = emptyList(),
                            source = "",
                            updatedAtMs = 0L,
                        ),
                    )
            }
        prefs.edit {
            cleared.forEach { (key, value) -> putString(key, value) }
            putInt(KEY_IDENTITY_VALIDATION_VERSION, IDENTITY_VALIDATION_VERSION)
        }
    }

    internal companion object {
        private const val PREFS_NAME = "entangle_catalog_cache_v2"
        private const val KEY_IDENTITY_VALIDATION_VERSION = "catalog_identity_validation_version"
        private const val IDENTITY_VALIDATION_VERSION = 2

        internal fun encodeEntry(entry: BookCatalogEntry): String =
            listOf(
                escapeField(entry.author.orEmpty()),
                escapeField(entry.primaryCategory.orEmpty()),
                escapeField(entry.subjects.joinToString("\n") { escapeSub(it) }),
                escapeField(entry.isbn.orEmpty()),
                escapeField(entry.source),
                entry.updatedAtMs.toString(),
            ).joinToString("\t")

        internal fun decodeEntry(raw: String): BookCatalogEntry? {
            val parts = raw.split('\t')
            if (parts.size < 6) return null
            val subjectsRaw = unescapeField(parts[2])
            val subjects =
                if (subjectsRaw.isEmpty()) {
                    emptyList()
                } else {
                    subjectsRaw.split('\n').map(::unescapeSub).filter { it.isNotBlank() }
                }
            return BookCatalogEntry(
                author = unescapeField(parts[0]).ifBlank { null },
                primaryCategory = unescapeField(parts[1]).ifBlank { null },
                subjects = subjects,
                isbn = unescapeField(parts[3]).ifBlank { null },
                source = unescapeField(parts[4]),
                updatedAtMs = parts[5].toLongOrNull() ?: 0L,
            )
        }

        private fun escapeField(value: String): String =
            value
                .replace("\\", "\\\\")
                .replace("\t", "\\t")
                .replace("\r", "\\r")

        private fun unescapeField(value: String): String =
            buildString(value.length) {
                var i = 0
                while (i < value.length) {
                    val c = value[i]
                    if (c == '\\' && i + 1 < value.length) {
                        when (value[i + 1]) {
                            '\\' -> append('\\')
                            't' -> append('\t')
                            'r' -> append('\r')
                            else -> append(value[i + 1])
                        }
                        i += 2
                    } else {
                        append(c)
                        i += 1
                    }
                }
            }

        private fun escapeSub(value: String): String = value.replace("\n", " ").trim()

        private fun unescapeSub(value: String): String = value.trim()
    }
}
