package dev.entangle.app.core

import dev.entangle.app.domain.LibraryDocument
import dev.entangle.app.domain.ReadingStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartShelvesTest {
    @Test
    fun buildsSmartShelvesAndOrdersSeriesVolumes() {
        val docs =
            listOf(
                LibraryDocument(
                    id = "1",
                    title = "Dune Messiah",
                    localPath = "/1",
                    mediaType = "application/epub+zip",
                    readingStatus = ReadingStatus.WANT_TO_READ.key,
                    seriesName = "Dune",
                    seriesIndex = 2.0,
                    totalPages = 250,
                ),
                LibraryDocument(
                    id = "2",
                    title = "Dune",
                    localPath = "/2",
                    mediaType = "application/epub+zip",
                    readingStatus = ReadingStatus.FINISHED.key,
                    seriesName = "Dune",
                    seriesIndex = 1.0,
                    totalPages = 412,
                ),
                LibraryDocument(
                    id = "3",
                    title = "Short Essay",
                    localPath = "/3",
                    mediaType = "application/pdf",
                    readingStatus = ReadingStatus.READING.key,
                    pageIndex = 9,
                    totalPages = 20,
                    indexedPassages = 20,
                    lastReadAt = "2026-12-27T10:00:00Z",
                ),
                LibraryDocument(
                    id = "4",
                    title = "One Piece Vol 1",
                    localPath = "/4",
                    mediaType = "application/vnd.comicbook+zip",
                    readingStatus = ReadingStatus.UNREAD.key,
                    totalPages = 190,
                ),
            )

        val shelves = SmartShelves.build(docs)
        assertEquals(listOf("3"), shelves.first { it.kind == SmartShelfKind.READING_NOW }.books.map { it.id })
        assertEquals(listOf("1"), shelves.first { it.kind == SmartShelfKind.UP_NEXT }.books.map { it.id })
        assertEquals(listOf("2"), shelves.first { it.kind == SmartShelfKind.FINISHED }.books.map { it.id })
        assertEquals(listOf("4"), shelves.first { it.kind == SmartShelfKind.COMICS }.books.map { it.id })
        assertEquals(listOf("3"), shelves.first { it.kind == SmartShelfKind.QUICK_READS }.books.map { it.id })

        val series = SmartShelves.seriesGroups(docs)
        assertEquals(1, series.size)
        assertEquals("Dune", series.first().seriesName)
        assertEquals(listOf("2", "1"), series.first().books.map { it.id })

        assertEquals(1.0f, docs[1].progressFraction)
        assertEquals(0.5f, docs[2].progressFraction)
        assertNull(docs[3].progressFraction)
        assertTrue(docs[0].statusEnum == ReadingStatus.WANT_TO_READ)
        assertTrue(docs[1].copy(finishedAt = "2026-12-27T12:00:00Z").finishedInYear(2026))
        assertTrue(!docs[1].copy(finishedAt = "2025-12-27T12:00:00Z").finishedInYear(2026))
    }
}
