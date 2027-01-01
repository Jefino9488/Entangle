package dev.entangle.app.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IngestionOutcomePolicyTest {
    @Test
    fun recognisesTransientMarkersCaseInsensitively() {
        assertTrue(IngestionOutcomePolicy.isTransient("database is LOCKED"))
        assertTrue(IngestionOutcomePolicy.isTransient("Index busy, try again"))
        assertTrue(IngestionOutcomePolicy.isTransient("connection reset by peer"))
        assertTrue(IngestionOutcomePolicy.isTransient("I/O error while reading"))
    }

    @Test
    fun permanentAndUnknownFailuresAreNotRetried() {
        assertFalse(IngestionOutcomePolicy.isTransient(null))
        assertFalse(IngestionOutcomePolicy.isTransient(""))
        assertFalse(IngestionOutcomePolicy.isTransient("Password required for this PDF"))
        assertFalse(IngestionOutcomePolicy.isTransient("No text could be extracted"))
    }

    @Test
    fun retriesAreCapped() {
        assertTrue(IngestionOutcomePolicy.shouldRetry(0, "database is locked"))
        assertTrue(IngestionOutcomePolicy.shouldRetry(IngestionOutcomePolicy.MAX_RETRIES - 1, "timeout"))
        assertFalse(IngestionOutcomePolicy.shouldRetry(IngestionOutcomePolicy.MAX_RETRIES, "timeout"))
        assertFalse(IngestionOutcomePolicy.shouldRetry(0, "unsupported document"))
    }
}
