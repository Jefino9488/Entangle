package dev.entangle.app.data

import org.junit.Assert.assertEquals
import org.junit.Test

class DriveRetryPolicyTest {
    @Test
    fun backoffGrowsExponentiallyWithJitter() {
        assertEquals(250L, DriveRetryPolicy.delayMs(0, retryAfterMs = 0, jitterMs = 0))
        assertEquals(500L, DriveRetryPolicy.delayMs(1, retryAfterMs = 0, jitterMs = 0))
        assertEquals(1000L, DriveRetryPolicy.delayMs(2, retryAfterMs = 0, jitterMs = 0))
        assertEquals(1060L, DriveRetryPolicy.delayMs(2, retryAfterMs = 0, jitterMs = 60))
    }

    @Test
    fun serverRetryAfterWinsWhenLonger() {
        assertEquals(5_000L, DriveRetryPolicy.delayMs(0, retryAfterMs = 5_000, jitterMs = 100))
    }

    @Test
    fun negativeInputsAreIgnored() {
        assertEquals(250L, DriveRetryPolicy.delayMs(0, retryAfterMs = -1, jitterMs = -100))
        assertEquals(250L, DriveRetryPolicy.delayMs(-3, retryAfterMs = 0, jitterMs = 0))
    }

    @Test
    fun exponentIsCapped() {
        assertEquals(
            DriveRetryPolicy.delayMs(6, 0, 0),
            DriveRetryPolicy.delayMs(60, 0, 0),
        )
    }
}
