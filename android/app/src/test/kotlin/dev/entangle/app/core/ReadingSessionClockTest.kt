package dev.entangle.app.core

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ReadingSessionClockTest {
    private val scope = CoroutineScope(Job())
    private var now = 1_000L
    private var document: Pair<String?, String?> = "book-a" to "Book A"
    private val elapsed = mutableListOf<Triple<String?, String?, Long>>()
    private lateinit var clock: ReadingSessionClock

    @Before
    fun setUp() {
        clock =
            ReadingSessionClock(
                scope = scope,
                now = { now },
                currentDocument = { document },
                onElapsed = { id, title, ms -> elapsed += Triple(id, title, ms) },
                heartbeatIntervalMs = 60_000L,
            )
    }

    @After
    fun tearDown() {
        scope.cancel()
    }

    @Test
    fun recordsOnlyWhileForegroundAndSessionActive() {
        clock.setSessionActive(true)
        clock.setForeground(true)
        now += 5_000
        clock.setForeground(false)

        assertEquals(listOf(Triple("book-a", "Book A", 5_000L)), elapsed)
    }

    @Test
    fun noTimeIsRecordedWithoutAnActiveSession() {
        clock.setForeground(true)
        now += 5_000
        clock.flush()

        assertTrue(elapsed.isEmpty())
    }

    @Test
    fun subSecondIntervalsAreNotRecorded() {
        clock.setSessionActive(true)
        clock.setForeground(true)
        now += 400
        clock.flush()
        now += 800
        clock.flush()
        assertTrue(elapsed.isEmpty())

        now += 1_000
        clock.flush()
        assertEquals(1_000L, elapsed.single().third)
    }

    @Test
    fun documentSwitchAttributesTimeToThePreviousDocument() {
        clock.setSessionActive(true)
        clock.setForeground(true)
        now += 2_000
        document = "book-b" to "Book B"
        clock.sync()
        now += 3_000
        clock.flush()

        assertEquals(
            listOf(Triple("book-a", "Book A", 2_000L), Triple("book-b", "Book B", 3_000L)),
            elapsed,
        )
    }

    @Test
    fun shutdownRecordsTheFinalInterval() {
        clock.setSessionActive(true)
        clock.setForeground(true)
        now += 1_500
        clock.shutdown()

        assertEquals(1_500L, elapsed.single().third)
    }
}
