package dev.entangle.app.data

import dev.entangle.app.telemetry.InMemoryTelemetryStorage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class UserProfileStatsStoreTest {
    @Test
    fun profileIdIsUniquePerInstallStripsEmailAndHandlesBlanks() {
        val idA = UserProfileStatsStore.generateProfileId("Alex", "93303bc2-0446-4960-99f8-0122ca77a7f8")
        val idB = UserProfileStatsStore.generateProfileId("Alex", "ab12cd34-0000-4000-8000-000000000000")
        assertEquals("alex_9330", idA)
        assertEquals("alex_ab12", idB)
        assertNotEquals(idA, idB)

        val emailId = UserProfileStatsStore.generateProfileId("alex.smith@gmail.com", "93303bc2-0446")
        assertFalse(emailId.contains("gmail"))
        assertFalse(emailId.contains("@"))
        assertTrue(emailId.startsWith("alex_smith_9330"))

        val blankId = UserProfileStatsStore.generateProfileId("   !!!  ", "deadbeef-1111")
        assertEquals("reader_dead", blankId)
    }

    @Test
    fun tracksReadingDurationStreaksPerBookAndResetsCleanly() {
        var fakeEpoch = 1_700_000_000_000L
        var currentDate = LocalDate.of(2026, 12, 11)
        val storage = InMemoryTelemetryStorage()
        val store = UserProfileStatsStore(storage, nowMs = { fakeEpoch }, todayProvider = { currentDate })

        val profile = store.saveProfile("  Alex   Mercer  ", 45, "93303bc2-0446-4960-99f8-0122ca77a7f8")
        assertEquals("Alex Mercer", profile.displayName)
        assertEquals("alex_mercer_9330", profile.profileId)
        assertEquals(45, profile.dailyGoalMinutes)

        // Day 1: 30 minutes in Book A across 3 normal 10m chunks
        store.recordBookOpened("doc_a", "Gray's Anatomy")
        store.recordPageTurned("doc_a", "Gray's Anatomy")
        store.recordPageTurned("doc_a", "Gray's Anatomy")
        repeat(3) {
            store.recordReadingDuration("doc_a", "Gray's Anatomy", 10L * 60_000L)
        }

        // Day 2: 20 minutes (clamping runaway single-tick cap at 10m x 2 ticks)
        currentDate = LocalDate.of(2026, 12, 12)
        fakeEpoch += 86_400_000L
        store.recordReadingDuration("doc_b", "Neuroscience", 60L * 60_000L) // clamped to 10m
        store.recordReadingDuration("doc_a", "Gray's Anatomy", 10L * 60_000L)

        // Day 3 (today): 5 minutes + connections + lookups + feedback
        currentDate = LocalDate.of(2026, 12, 13)
        fakeEpoch += 86_400_000L
        store.recordReadingDuration("doc_a", "Gray's Anatomy", 5L * 60_000L)
        store.recordConnectionExplored("doc_a", "Gray's Anatomy")
        store.recordFeedbackSubmitted()
        store.recordDictionaryLookup("doc_a", "Gray's Anatomy")

        val summary = store.summary()
        assertEquals(55L * 60_000L, summary.totalReadingMs)
        assertEquals(5L * 60_000L, summary.todayReadingMs)
        assertEquals(55L * 60_000L, summary.thisWeekReadingMs)
        assertEquals(3, summary.currentStreakDays)
        assertEquals(3, summary.longestStreakDays)
        assertEquals(1, summary.sessionsCount)
        assertEquals(2, summary.pagesTurned)
        assertEquals(2, summary.booksOpenedCount)
        assertEquals(1, summary.connectionsExplored)
        assertEquals(1, summary.feedbackSubmitted)
        assertEquals(1, summary.dictionaryLookups)
        assertEquals("doc_a", summary.topBooks.first().documentId)
        assertEquals(45L * 60_000L, summary.topBooks.first().readingMs)

        // Reset stats preserves profile
        val cleared = store.resetStats()
        assertEquals(0L, cleared.totalReadingMs)
        assertEquals(0, cleared.currentStreakDays)
        val reloadedProfile = store.profile("93303bc2-0446-4960-99f8-0122ca77a7f8")
        assertEquals("Alex Mercer", reloadedProfile.displayName)
        assertEquals("alex_mercer_9330", reloadedProfile.profileId)
    }

    @Test
    fun formatsReadingDurationsReadably() {
        assertEquals("0m", UserProfileStatsStore.formatReadingDuration(0L))
        assertEquals("<1m", UserProfileStatsStore.formatReadingDuration(12_000L))
        assertEquals("25m", UserProfileStatsStore.formatReadingDuration(25L * 60_000L))
        assertEquals("1.5 hrs", UserProfileStatsStore.formatReadingDuration(90L * 60_000L))
        assertEquals("12 hrs", UserProfileStatsStore.formatReadingDuration(12L * 3_600_000L))
    }
}
