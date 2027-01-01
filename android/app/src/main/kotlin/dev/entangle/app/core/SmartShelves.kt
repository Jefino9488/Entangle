package dev.entangle.app.core

import androidx.annotation.StringRes
import dev.entangle.app.R
import dev.entangle.app.domain.DocumentFormats
import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.ReadingStatus

internal enum class SmartShelfKind(
    val key: String,
    @param:StringRes val titleRes: Int,
    @param:StringRes val subtitleRes: Int,
) {
    READING_NOW("smart:reading", R.string.smart_shelf_reading_now, R.string.smart_shelf_reading_now_subtitle),
    UP_NEXT("smart:want", R.string.smart_shelf_want_to_read, R.string.smart_shelf_want_to_read_subtitle),
    FINISHED("smart:finished", R.string.reading_status_finished, R.string.smart_shelf_finished_subtitle),
    COMICS("smart:comics", R.string.smart_shelf_comics, R.string.smart_shelf_comics_subtitle),
    QUICK_READS("smart:quick", R.string.smart_shelf_short_reads, R.string.smart_shelf_short_reads_subtitle),
    ;

    companion object {
        fun fromKey(key: String): SmartShelfKind? = entries.firstOrNull { it.key == key }
    }
}

internal data class SmartShelf(
    val kind: SmartShelfKind,
    val books: List<LibraryDocument>,
)

internal data class BookSeriesGroup(
    val seriesName: String,
    val books: List<LibraryDocument>,
)

internal object SmartShelves {
    fun build(documents: List<LibraryDocument>): List<SmartShelf> {
        val sortedByRecent = documents.sortedByDescending { it.lastReadAt ?: "" }
        val readingNow =
            sortedByRecent.filter {
                it.statusEnum == ReadingStatus.READING ||
                    (it.statusEnum == ReadingStatus.UNREAD && it.lastReadAt != null)
            }
        val upNext = sortedByRecent.filter { it.statusEnum == ReadingStatus.WANT_TO_READ }
        val finished = sortedByRecent.filter { it.statusEnum == ReadingStatus.FINISHED }
        val comics = sortedByRecent.filter { DocumentFormats.isComic(it.mediaType) }
        val quickReads =
            sortedByRecent.filter {
                !DocumentFormats.isComic(it.mediaType) &&
                    it.indexedPassages in 1..100 &&
                    it.statusEnum != ReadingStatus.FINISHED
            }
        return listOf(
            SmartShelf(SmartShelfKind.READING_NOW, readingNow),
            SmartShelf(SmartShelfKind.UP_NEXT, upNext),
            SmartShelf(SmartShelfKind.FINISHED, finished),
            SmartShelf(SmartShelfKind.COMICS, comics),
            SmartShelf(SmartShelfKind.QUICK_READS, quickReads),
        ).filter { it.books.isNotEmpty() }
    }

    fun booksForSmartShelf(
        documents: List<LibraryDocument>,
        kind: SmartShelfKind,
    ): List<LibraryDocument> = build(documents).firstOrNull { it.kind == kind }?.books.orEmpty()

    fun seriesGroups(documents: List<LibraryDocument>): List<BookSeriesGroup> =
        documents
            .filter { !it.seriesName.isNullOrBlank() }
            .groupBy { it.seriesName!!.trim() }
            .map { (name, books) ->
                BookSeriesGroup(
                    seriesName = name,
                    books =
                        books.sortedWith(
                            compareBy<LibraryDocument> { it.seriesIndex ?: Double.MAX_VALUE }
                                .thenBy { it.title.lowercase() },
                        ),
                )
            }.sortedBy { it.seriesName.lowercase() }
}
